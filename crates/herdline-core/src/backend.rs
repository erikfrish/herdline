//! What every backend (classic Herdr, herdr-core, Tern) answers for the UI,
//! and the mechanisms they share, written once: the [`Outbox`] the UI takes
//! events, frames and views from, the command [`Queue`] with its input
//! [`Latch`], the transcript [`Source`] that both a read and its watch go
//! through, the attachment lifecycle and the integration installers. A
//! backend implements the [`Backend`] calls that differ; the rest are the
//! trait's own, so a rule changed there holds for every backend at once.

pub(crate) mod outbox;
pub(crate) mod queue;

#[cfg(test)]
pub(crate) mod contract;

pub(crate) use outbox::Outbox;
pub(crate) use queue::{Latch, Queue};

use crate::{
    Error, Result, attach,
    chat::{self, ChatHost},
    composer::{self, Refusal, Registry},
    herdr_core::{claude_hook, gemini_launcher, omp_discovery},
    hex, hold, host_backends,
    input::{self, Modifiers, Touch},
    render::RenderFrame,
    session::UiEvent,
    ssh::Exec,
    steer,
    theme::Theme,
    transcript::{self, BackendSource, Identity},
    visible,
};
use crossbeam_channel::Receiver;
use herdr_client::{ConnectOptions, protocol::ClientPaneInputEvent};
use serde_json::{Value, json};
use std::{
    sync::{
        Arc,
        atomic::{AtomicU64, Ordering},
    },
    time::Duration,
};

/// Rare events waiting for the UI; frames and views never queue here.
pub(crate) const EVENT_CAPACITY: usize = 64;
/// Commands from the UI waiting for a pump; past it they are refused.
pub(crate) const COMMAND_CAPACITY: usize = 64;

/// Numbers each link, so a receipt answered on one never releases a
/// delivery queued on another that reused its request ID.
static LINKS: AtomicU64 = AtomicU64::new(1);

/// The number of a new link.
pub(crate) fn next_link() -> u64 {
    LINKS.fetch_add(1, Ordering::Relaxed)
}

/// Where a pane's agent is read from and reached, owned: what
/// [`BackendSource`] borrows.
#[derive(Debug, Clone)]
pub(crate) enum Source {
    /// Classic Herdr's session, which names the pane itself.
    Herdr(String),
    /// A herdr-core terminal's confirmed claim.
    Core(transcript::Core),
    /// A Tern pane's confirmed omp.
    Tern(transcript::Core),
    /// A hookless OMP in a herdr-core terminal, read only.
    Probe(transcript::Probe),
}

impl Source {
    pub(crate) fn get(&self) -> BackendSource<'_> {
        match self {
            Self::Herdr(session) => BackendSource::Herdr(session),
            Self::Core(core) => BackendSource::Core(core),
            Self::Tern(core) => BackendSource::Tern(core),
            Self::Probe(probe) => BackendSource::Probe(probe),
        }
    }
}

/// One connection's calls, as the UI makes them, whichever daemon answers.
pub(crate) trait Backend: ChatHost + std::fmt::Debug + Send + Sync {
    // ---- what each backend provides --------------------------------------

    /// Where the backend publishes for the UI.
    fn outbox(&self) -> &Outbox;
    /// The UI's end of the outbox's event queue.
    fn events(&self) -> &Receiver<UiEvent>;
    /// The boot of the daemon run whose panes the phone holds now; `None`
    /// before the first and after a disconnect. A staged attachment is bound
    /// to it.
    fn shown_boot(&self) -> Option<String>;
    /// Typed input to `pane` (the focused one when `None`), in order, behind
    /// a [`Latch`]: refused from a full queue until it drained.
    fn input(&self, pane: Option<&str>, events: Vec<ClientPaneInputEvent>) -> Result<()>;
    /// The agent instance in `pane` as the host proves it now; `None` when
    /// it proves none. Blocks on the host.
    fn instance_now(&self, pane: &str) -> Result<Option<Identity>>;
    /// Where `pane`'s transcript is read from, for a read that expects
    /// `expect` (none for a first read); `Ok(None)`: its agent has written
    /// no session yet. A read and its watch both resolve through here, so
    /// they never follow two different files.
    fn transcript_source(&self, pane: &str, expect: Option<&Identity>) -> Result<Option<Source>>;
    /// The composer's checks for `pane`, as JSON, against what the phone
    /// drew (`viewport`, JSON or `None`).
    fn composer_check(&self, pane: &str, viewport: Option<&str>) -> Result<String>;
    /// Deliver composer text to exactly the pane it names.
    fn composer_deliver(&self, request: &str) -> Result<String>;
    /// The first step of a steer: its paste alone.
    fn composer_steer(&self, request: &str) -> Result<String>;
    /// The second step of a steer: its Enter, a wait, or its end.
    fn composer_steer_enter(
        &self,
        target: &str,
        receipt: &str,
        viewport: Option<&str>,
    ) -> Result<String>;
    /// A tap or one finger-scroll step at a cell of `pane`.
    fn touch(&self, pane: &str, kind: Touch, column: u16, row: u16, lines: u16) -> Result<()>;
    /// The phone's new grid.
    fn resize(&self, options: ConnectOptions) -> Result<()>;
    /// Queue one of the app's methods by wire name; its answer arrives as a
    /// `Response` carrying the returned ID.
    fn request(&self, method: &str, params: Value) -> Result<String>;
    /// The programs a new pane can start, as JSON. Blocks on the host.
    fn agent_launchers(&self) -> Result<String>;
    /// Start a program in the fresh pane the UI just made. Blocks.
    fn start_agent(&self, request: &str) -> Result<String>;
    /// Restart the agent in `pane` so it loads the current hook; see
    /// [`crate::herdr_core::restart::drive`]. Blocks.
    fn restart_agent(&self, pane: &str) -> Result<String>;
    fn set_theme(&self, theme: Theme);
    /// Have the host prove the link alive within a few seconds.
    fn check_liveness(&self);
    /// End the link; see [`Self::disconnect`].
    fn close(&self);

    // ---- one backend's own; the others have none -------------------------

    /// Tern reads screens from the host only while a terminal view is on screen.
    fn set_visible(&self, _visible: bool) {}
    /// See [`crate::herdr_core::tsp`]; only herdr-core has omp-native hosts.
    fn tsp_poll(&self, _pane: &str, _since: u64, _wait_ms: u64) -> Result<String> {
        Ok(r#"{"rev":0,"available":false,"error":null}"#.to_owned())
    }
    fn tsp_send(&self, _pane: &str, _message: &str) -> bool {
        false
    }
    fn tsp_close(&self, _pane: &str) {}
    /// Put back the Herdr config Herdline wrote; see [`crate::herdr_config::undo`].
    /// Only classic Herdr's config is ever written.
    fn undo_herdr_config(&self, _before: &str, _after: &str) -> Result<String> {
        Err(Error::UnknownMethod("undo_herdr_config".to_owned()))
    }
    /// A transcript read through `pane`'s source failed with `error`.
    fn transcript_failed(&self, _pane: &str, _error: &Error) {}

    // ---- the same for every backend ---------------------------------------

    fn next_event(&self, timeout: Duration) -> Option<UiEvent> {
        self.events().recv_timeout(timeout).ok()
    }

    fn take_frame(&self) -> Option<Arc<RenderFrame>> {
        self.outbox().take_frame()
    }

    fn take_view(&self) -> Option<String> {
        self.outbox().take_view()
    }

    /// Text of the last frame between two cells, for copying a selection.
    fn text(&self, start: (u16, u16), end: (u16, u16)) -> String {
        self.outbox().text(start, end)
    }

    fn key(
        &self,
        pane: Option<&str>,
        code: i32,
        meta: i32,
        unicode: Option<char>,
        repeat: bool,
    ) -> Result<bool> {
        let Some(event) = input::key(code, Modifiers::from_meta_state(meta), unicode, repeat)
        else {
            return Ok(false);
        };
        self.input(pane, vec![event])?;
        Ok(true)
    }

    fn chord(&self, pane: Option<&str>, ch: char, meta: i32) -> Result<()> {
        let events = input::chord(ch, Modifiers::from_meta_state(meta))
            .into_iter()
            .collect();
        self.input(pane, events)
    }

    fn text_input(&self, pane: Option<&str>, text: &str) -> Result<()> {
        self.input(pane, input::text(text))
    }

    fn paste(&self, pane: Option<&str>, text: &str) -> Result<()> {
        self.input(pane, vec![ClientPaneInputEvent::Paste(text.to_owned())])
    }

    /// Cancel this link's uploads, whose owners may never get to, then end it.
    fn disconnect(&self) {
        if let Some(exec) = self.exec() {
            attach::cancel_link(&exec);
        }
        self.close();
    }

    /// The link [`crate::watch`] watches this connection's session files over.
    fn watch_exec(&self) -> Result<Exec> {
        self.exec().ok_or(Error::NotReady)
    }

    /// A chat view of a pane's transcript, as JSON; see [`transcript`].
    /// Blocks on the host.
    fn transcript(&self, request: &str) -> Result<String> {
        let exec = self.watch_exec()?;
        let request: transcript::Request = serde_json::from_str(request)?;
        let answer = match self.transcript_source(&request.pane, request.expect.as_ref())? {
            None => transcript::Answer::from(transcript::Stop::Pending),
            Some(source) => transcript::fetch(&exec, source.get(), &request)
                .inspect_err(|error| self.transcript_failed(&request.pane, error))?,
        };
        Ok(serde_json::to_string(&answer)?)
    }

    /// The session file a read of `expect` in `pane` comes from, through the
    /// same source [`Self::transcript`] reads it by; see
    /// [`transcript::watch_path`]. Blocks on the host.
    fn watch_path(&self, pane: &str, expect: &Identity) -> Result<Option<crate::watch::Target>> {
        let source = self
            .transcript_source(pane, Some(expect))?
            .ok_or(Error::NoTranscript)?;
        transcript::watch_path(&self.watch_exec()?, source.get(), pane, expect)
    }

    /// The agent instance in `pane` now, as JSON `{"instance": …}`.
    fn composer_instance(&self, pane: &str) -> Result<String> {
        Ok(json!({"instance": self.instance_now(pane)?}).to_string())
    }

    /// One call to the pane's agent endpoint, as JSON; see [`chat::ingress`].
    fn ingress(&self, request: &str) -> Result<String> {
        chat::ingress(self, serde_json::from_str(request)?)
    }

    /// One control call to the pane's agent; see [`chat::omp_control`].
    fn omp_control(&self, request: &str) -> Result<String> {
        chat::omp_control(self, serde_json::from_str(request)?)
    }

    /// The files under a host folder for the composer's `@` completion.
    fn host_files(&self, request: &str) -> Result<String> {
        chat::host_files(self, request)
    }

    /// See [`omp_discovery`]. Blocks on the host.
    fn omp_chat_integration(&self, action: &str) -> Result<String> {
        omp_discovery::run(&self.watch_exec()?, omp_discovery::Action::parse(action)?)
    }

    /// See [`claude_hook`]. Blocks on the host.
    fn claude_chat_integration(&self, action: &str) -> Result<String> {
        claude_hook::run(&self.watch_exec()?, claude_hook::Action::parse(action)?)
    }

    /// See [`gemini_launcher`]. Blocks on the host.
    fn gemini_chat_integration(&self, action: &str) -> Result<String> {
        gemini_launcher::run(&self.watch_exec()?, gemini_launcher::Action::parse(action)?)
    }

    /// Probes which Herdline-supported backends are installed or running on the
    /// connected host. Blocks on the host.
    fn probe_backends(&self) -> Result<String> {
        host_backends::probe(&self.watch_exec()?)
    }

    /// See [`crate::run`]. Blocks until the host took the command.
    fn run_start(&self, request: &str) -> Result<i64> {
        crate::run::start(&self.watch_exec()?, request)
    }

    /// See [`hex`]. Blocks on the host.
    fn hex_status(&self) -> Result<String> {
        hex::status(&self.watch_exec()?)
    }

    fn hex_use_model(&self, model: &str) -> Result<String> {
        hex::use_model(&self.watch_exec()?, model)
    }

    fn hex_install_model(&self, model: &str) -> Result<String> {
        hex::install_model(&self.watch_exec()?, model)
    }

    fn hex_install(&self) -> Result<String> {
        hex::install(&self.watch_exec()?)
    }

    fn hex_transcribe(&self, wav: &[u8]) -> Result<String> {
        hex::transcribe(&self.watch_exec()?, wav)
    }

    /// Start staging one attachment for the target `request` names, on this
    /// link's host. Answers `open` with an upload id, or a refusal.
    fn attachment_begin(&self, request: &str) -> Result<String> {
        let begin: attach::Begin = serde_json::from_str(request)?;
        let refused = |reason| json!({"outcome": "refused", "reason": reason}).to_string();
        if begin.session != self.session()
            || self.shown_boot().as_deref() != Some(begin.boot.as_str())
        {
            return Ok(refused(attach::Refusal::TargetChanged));
        }
        let Some(exec) = self.exec() else {
            return Ok(refused(attach::Refusal::NoExec));
        };
        attach::start(exec, begin)
    }

    /// Remove a staged attachment from this link's host. Blocks.
    fn attachment_discard(&self, attachment: &str) -> Result<()> {
        let attachment: attach::Attachment = serde_json::from_str(attachment)?;
        if attachment.session != self.session() {
            return Err(Error::BadReply);
        }
        attach::discard(&self.watch_exec()?, &attachment)
    }
}

/// Every file staged for a delivery is still on the host: OMP drops an image
/// path it cannot read and still takes the Enter, so the text would go
/// without it.
pub(crate) fn attachments_present(
    exec: Option<&Exec>,
    files: &[attach::Attachment],
) -> std::result::Result<(), Refusal> {
    if files.is_empty() {
        return Ok(());
    }
    let exec = exec.ok_or(Refusal::AttachmentMissing)?;
    match attach::present(exec, files) {
        Ok(true) => Ok(()),
        Ok(false) => Err(Refusal::AttachmentMissing),
        Err(error) => {
            tracing::warn!(%error, "staged attachments not checked");
            Err(Refusal::AttachmentMissing)
        }
    }
}

/// The composer's checks for `pane` of `session` on the drawn surface. A
/// check binds no node or agent instance: it has neither to read; the
/// deliveries do.
pub(crate) fn check(
    registry: &Registry,
    surface: &composer::Surface<'_>,
    session: &str,
    pane: &str,
    viewport: Option<&visible::Viewport>,
) -> composer::Check {
    let phone = composer::Phone {
        viewport,
        bind: visible::Bind {
            node: None,
            session,
            boot: viewport
                .and_then(|viewport| viewport.boot.as_ref())
                .and(registry.boot.as_deref()),
            pane,
            instance: None,
        },
    };
    composer::check(registry, surface, pane, &phone)
}

/// Whether the Enter of the steer `staged` on `target` may go now, on the
/// drawn surface and what the phone drew at the tap (`viewport`); a steer
/// Chat staged has no box on the phone to bind.
pub(crate) fn steer_enter_gate(
    registry: &Registry,
    surface: &composer::Surface<'_>,
    target: &hold::Target,
    staged: &steer::Staged,
    viewport: Option<&visible::Viewport>,
) -> std::result::Result<(), Refusal> {
    let phone = composer::Phone {
        viewport,
        bind: visible::Bind {
            node: Some(&target.node),
            session: &target.session,
            boot: Some(&staged.boot),
            pane: &target.pane,
            instance: Some(Some(&staged.instance)),
        },
    };
    composer::admit_steer_enter(
        registry,
        surface,
        &staged.boot,
        &target.pane,
        staged.agent.as_deref(),
        &staged.text,
        (!staged.chat).then_some(&phone),
    )
}

/// What the phone drew, as a composer call names it.
pub(crate) fn viewport(json: Option<&str>) -> Result<Option<visible::Viewport>> {
    Ok(match json {
        Some(json) => serde_json::from_str(json)?,
        None => None,
    })
}

/// A start request's fields, checked against the boot the phone holds: the
/// pane made for it was made in that run.
pub(crate) struct Start {
    value: Value,
}

impl Start {
    pub(crate) fn parse(request: &str, boot: Option<&str>) -> Result<Self> {
        let value: Value = serde_json::from_str(request)?;
        if boot.is_none() || value["boot"].as_str() != boot {
            return Err(Error::BadReply);
        }
        Ok(Self { value })
    }

    /// A field that must be there and not empty.
    pub(crate) fn text(&self, key: &str) -> Result<&str> {
        self.value[key]
            .as_str()
            .filter(|text| !text.is_empty())
            .ok_or(Error::BadReply)
    }

    /// A field that may be missing.
    pub(crate) fn optional(&self, key: &str) -> &str {
        self.value[key].as_str().unwrap_or_default()
    }
}

/// Stage and verify the bundled omp runtime with Chat's extensions on the
/// host, as the managed launch and a restart load it: the installer's last
/// line, `{exe, entry, ingress, runtime?}`.
pub(crate) fn provision_omp(exec: &Exec, wait: Duration) -> Result<Value> {
    use base64::{Engine, engine::general_purpose::STANDARD};
    use herdr_client::shell_quote;
    let script = crate::host_assets::HERDR_INSTALL_OMP_RUNTIME;
    // One payload per line on stdin: together they outgrow one argument.
    let payloads: String = crate::host_assets::OMP_RUNTIME
        .iter()
        .map(|(_, bytes)| format!("{}\n", STANDARD.encode(bytes)))
        .collect();
    let output = exec.run_stdin(
        format!("python3 -c {} -", shell_quote(script)),
        payloads.into_bytes(),
        wait,
        8192,
    )?;
    let text = String::from_utf8_lossy(&output.tail);
    if output.exit_status != Some(0) {
        let message = if text.trim().is_empty() {
            "The host did not confirm hook installation.".to_owned()
        } else {
            text.trim().to_owned()
        };
        return Err(std::io::Error::other(message).into());
    }
    serde_json::from_str(text.lines().last().ok_or(Error::BadReply)?).map_err(Into::into)
}
