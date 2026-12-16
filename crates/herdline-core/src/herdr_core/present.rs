//! What the pump publishes: focus resolution, the composed frame, the shell
//! view, the composer registry, and agent identity claims.

use super::{
    detect::{self, Outcome, Target, Why},
    doc,
    identity::{self, Claim, NativeSession, Verdict},
    layout::{self, Part, Placed},
    lock,
    pump::{Pump, Verified, state},
    view::{self, Agent, Pane, ShellView, Tab, Workspace},
    wire::{self, Kind},
};
use crate::{
    Result,
    composer::{PaneFacts, PaneScroll},
    render::{Rect, RenderFrame},
    screen, transcript,
};
use herdr_client::protocol::AgentStatus;
use serde_json::Value;
use std::{
    collections::{HashMap, HashSet},
    thread,
};

impl Pump {
    /// The focused space: this phone's choice while it exists, else the first.
    pub(super) fn space(&self) -> Option<&Value> {
        let spaces = doc::space_list(self.view_doc());
        self.focus
            .space
            .as_deref()
            .and_then(|focused| spaces.iter().find(|space| doc::id(space) == focused))
            .or_else(|| spaces.first())
    }

    /// The active tab of `space`, the same way.
    pub(super) fn tab_in<'a>(&self, space: &'a Value) -> Option<&'a Value> {
        let tabs = doc::tabs(space);
        self.focus
            .tabs
            .get(doc::id(space))
            .and_then(|focused| tabs.iter().find(|tab| doc::id(tab) == focused))
            .or_else(|| tabs.first())
    }

    pub(super) fn tab(&self) -> Option<&Value> {
        self.space().and_then(|space| self.tab_in(space))
    }

    /// The panes `tab` shows on this phone's surface.
    pub(super) fn placed_in(&self, tab: &Value) -> Vec<Placed> {
        let Some(root) = tab.get("root") else {
            return Vec::new();
        };
        let zoomed = self.focus.zoomed.get(doc::id(tab)).map(String::as_str);
        let (cols, rows) = self.size;
        layout::place(
            root,
            Rect {
                x: 0,
                y: 0,
                width: cols,
                height: rows,
            },
            zoomed,
        )
    }

    pub(super) fn placed(&self) -> Vec<Placed> {
        self.tab()
            .map(|tab| self.placed_in(tab))
            .unwrap_or_default()
    }

    /// The focused pane of `tab` among `placed`.
    fn pane_in(&self, tab: &Value, placed: &[Placed]) -> Option<String> {
        self.focus
            .panes
            .get(doc::id(tab))
            .filter(|focused| placed.iter().any(|placed| &placed.pane == *focused))
            .cloned()
            .or_else(|| placed.first().map(|placed| placed.pane.clone()))
    }

    pub(super) fn render(&mut self) -> Result<()> {
        let placed = self.placed();
        let focused = self.tab().and_then(|tab| self.pane_in(tab, &placed));
        // An interactive terminal takes its pane's size.
        for part in &placed {
            let Some(terminal) = self.interactive.get(&part.pane) else {
                continue;
            };
            let size = (part.rect.width.max(1), part.rect.height.max(1));
            if let Some(term) = self.terms.get_mut(terminal)
                && !term.observe
                && term.sent != size
                && let Some(channel) = term.channel
            {
                term.sent = size;
                self.link
                    .frame(channel, Kind::Resize, &wire::size(size.0, size.1))?;
            }
        }
        let mut screens: HashMap<String, RenderFrame> = HashMap::new();
        let mut scroll: HashMap<String, PaneScroll> = HashMap::new();
        let mut looks = HashMap::new();
        for part in &placed {
            let Some(terminal) = &part.terminal else {
                continue;
            };
            let Some(term) = self.terms.get(terminal) else {
                continue;
            };
            match self.reader.read(&term.vt) {
                Ok(frame) => {
                    screens.insert(part.pane.clone(), frame);
                }
                Err(error) => tracing::warn!(%error, "terminal not read"),
            }
            let modes = term.tracker.modes();
            looks.insert(
                part.pane.clone(),
                (modes.mouse(), modes.alternate, term.offset > 0),
            );
            scroll.insert(
                part.pane.clone(),
                PaneScroll {
                    scrolled: term.offset > 0,
                    rows: u64::from(term.vt.rows().unwrap_or(0)),
                },
            );
        }
        let parts: Vec<Part<'_>> = placed
            .iter()
            .map(|placed| {
                let (mouse_reporting, alternate_screen, scrolled) =
                    looks.get(&placed.pane).copied().unwrap_or_default();
                Part {
                    pane: &placed.pane,
                    rect: placed.rect,
                    screen: screens.get(&placed.pane),
                    focused: focused.as_deref() == Some(placed.pane.as_str()),
                    mouse_reporting,
                    alternate_screen,
                    scrolled,
                }
            })
            .collect();
        let colors = (
            screen::argb(self.theme.foreground),
            screen::argb(self.theme.background),
            screen::argb(self.theme.cursor),
        );
        let frame = layout::compose(self.size.0, self.size.1, colors, &parts);
        self.shared.out.shown().publish(frame, scroll);
        self.shared.out.announce_frame();
        Ok(())
    }

    fn confirmed(&self, terminal: &str) -> Option<&Claim> {
        matches!(
            self.claims.verdicts.get(terminal),
            Some(Verdict::Confirmed | Verdict::Pending)
        )
        .then(|| self.claims.current.get(terminal).map(|(_, claim)| claim))
        .flatten()
    }

    /// The shell view and the composer registry, from the document, the
    /// records and this phone's focus.
    pub(super) fn publish_view(&mut self) {
        let focused_space = self.space().map(doc::id);
        let focused_tab = self.tab().map(doc::id);
        let placed = self.placed();
        let focused_pane = self.tab().and_then(|tab| self.pane_in(tab, &placed));
        let interactive: HashSet<&str> = self.interactive.keys().map(String::as_str).collect();
        let mut workspaces = Vec::new();
        let mut tabs = Vec::new();
        let mut panes = Vec::new();
        let mut agents = Vec::new();
        let mut hookless = HashMap::new();
        let mut waiting = HashMap::new();
        let mut terminals = HashMap::new();
        let mut registry = HashMap::new();
        for (s, space) in doc::space_list(self.view_doc()).iter().enumerate() {
            let space_id = doc::id(space);
            let active_tab = self.tab_in(space).map(doc::id).unwrap_or_default();
            let mut space_statuses = Vec::new();
            for (t, tab) in doc::tabs(space).iter().enumerate() {
                let tab_id = doc::id(tab);
                let mut tab_statuses = Vec::new();
                let tab_placed = if Some(tab_id) == focused_tab {
                    placed.clone()
                } else {
                    self.placed_in(tab)
                };
                let tab_focus = self.pane_in(tab, &tab_placed);
                let blocks = tab.get("root").map(doc::blocks).unwrap_or_default();
                for block in blocks {
                    let pane_id = doc::id(block);
                    let focused =
                        Some(tab_id) == focused_tab && focused_pane.as_deref() == Some(pane_id);
                    // An omp-native block is a mod panel here too, but its OMP's host
                    // terminal gives it an agent, a status and Chat.
                    let (kind, terminal) = match doc::content(block) {
                        // Herdr may also place the host terminal as a pane of its own: the
                        // block already shows that OMP, so the phone shows it once.
                        doc::Content::Terminal(terminal)
                            if self.docs.host_of.values().any(|host| host == terminal) =>
                        {
                            continue;
                        }
                        doc::Content::Terminal(terminal) => ("terminal", Some(terminal)),
                        doc::Content::Unsupported => {
                            ("mod", self.docs.host_of.get(pane_id).map(String::as_str))
                        }
                    };
                    let host = kind == "mod" && terminal.is_some();
                    if let Some(terminal) = terminal {
                        terminals.insert(pane_id.to_owned(), terminal.to_owned());
                    }
                    let record = terminal.and_then(|terminal| self.records.get(terminal));
                    let claim = terminal.and_then(|terminal| self.confirmed(terminal));
                    // An omp-native host whose OMP has no session yet (no labels at all) is
                    // still a live Chat: empty, and its first prompt goes through the host.
                    // So is one whose session the host's state file names, until the host confirms it.
                    let unwritten = terminal
                        .zip(record)
                        .filter(|(terminal, record)| {
                            host && claim.is_none()
                                && (!self.claims.current.contains_key(*terminal)
                                    || identity::claim(record, pane_id).is_err())
                        })
                        .and_then(|(_, record)| identity::pending_native(record, pane_id));
                    let word = record.and_then(state);
                    let status = view::status(word);
                    if word.is_some() {
                        tab_statuses.push(status);
                    }
                    // An omp-native block with no host: its OMP has ended (exited, or its host was
                    // ended); the block stays in the tab, and a Restart starts its host again.
                    let native = doc::native_session(block).is_some();
                    let unsupported = view::unsupported(kind, native, record);
                    let field = |key: &str| {
                        record
                            .and_then(|record| record[key].as_str())
                            .filter(|text| !text.is_empty())
                    };
                    let cwd = record.and_then(|record| {
                        record["foreground"]["cwd"]
                            .as_str()
                            .or_else(|| record["last_cwd"].as_str())
                            .or_else(|| record["cwd"].as_str())
                            .filter(|cwd| !cwd.is_empty())
                    });
                    let hookless_record = record.filter(|record| {
                        claim.is_none() && unwritten.is_none() && hookless_omp(record)
                    });
                    let chat = if claim.is_some() || unwritten.is_some() {
                        None
                    } else if let Some(terminal) = terminal.filter(|_| hookless_record.is_some()) {
                        hookless.insert(pane_id.to_owned(), terminal.to_owned());
                        Some(HOOKLESS_OMP)
                    } else {
                        Some("identity_unknown")
                    };
                    panes.push(Pane {
                        id: pane_id,
                        workspace: space_id,
                        tab: tab_id,
                        label: field("name").filter(|_| !host),
                        cwd,
                        focused,
                        kind,
                        restartable: hookless_record
                            .filter(|_| chat == Some(HOOKLESS_OMP))
                            .and_then(restartable),
                        chat,
                        chat_pending: claim.is_none()
                            && terminal.is_some_and(|t| self.claims.inflight.contains(t)),
                        unsupported,
                        interactive: interactive.contains(pane_id),
                    });
                    let known = claim.or(unwritten.as_ref());
                    let agent_name = known.map(|claim| claim.identity.agent.name()).or_else(|| {
                        record
                            .and_then(|record| record["status"]["app"].as_str())
                            .filter(|app| !app.is_empty())
                    });
                    if word.is_some() || known.is_some() {
                        agents.push(Agent {
                            pane: pane_id,
                            workspace: space_id,
                            tab: tab_id,
                            name: field("name").filter(|_| !host),
                            agent: agent_name,
                            title: field("title").map(view::still_title),
                            status,
                            state_seq: record.and_then(|record| record["status_ms"].as_u64()),
                            focused,
                        });
                    }
                    registry.insert(
                        pane_id.to_owned(),
                        PaneFacts {
                            agent: known.map(|claim| claim.identity.agent.name().to_owned()),
                            status: word.map(|word| match word {
                                "idle" => AgentStatus::Idle,
                                "working" => AgentStatus::Working,
                                "blocked" => AgentStatus::Blocked,
                                // A turn that ended in an error leaves the agent at rest at its prompt.
                                "done" | "error" => AgentStatus::Done,
                                _ => AgentStatus::Unknown,
                            }),
                        },
                    );
                    if let (Some(claim), Some(terminal)) = (unwritten, terminal) {
                        waiting.insert(pane_id.to_owned(), self.core_of(claim, terminal));
                    }
                }
                let tab_status = view::aggregate(tab_statuses.iter().copied());
                space_statuses.extend(tab_statuses);
                let name = doc::text(tab, "name");
                tabs.push(Tab {
                    id: tab_id,
                    workspace: space_id,
                    number: t + 1,
                    label: name,
                    zoomed: self.focus.zoomed.contains_key(tab_id) && tab_focus.is_some(),
                    focused: Some(tab_id) == focused_tab,
                    status: tab_status,
                    color: None,
                });
            }
            let name = doc::text(space, "name");
            let label = if name.is_empty() {
                let folder = doc::text(space, "folder").trim_end_matches('/');
                folder.rsplit('/').next().unwrap_or(folder)
            } else {
                name
            };
            workspaces.push(Workspace {
                id: space_id,
                number: s + 1,
                label,
                branch: None,
                ahead: None,
                behind: None,
                worktree: None,
                linked_worktree: false,
                active_tab,
                focused: Some(space_id) == focused_space,
                status: view::aggregate(space_statuses.iter().copied()),
                color: self.space_colors.get(space_id).map(String::as_str),
            });
        }
        let shell = ShellView {
            revision: 0,
            boot: &self.boot,
            focused_workspace: focused_space,
            focused_tab,
            focused_pane: focused_pane.as_deref(),
            update_available: None,
            workspaces,
            tabs,
            panes,
            agents,
        };
        // A view the phone already has (the same document, records and focus once a spinner frame is
        // dropped) is not published again: no event, no parse, no recomposition, no frame.
        let body = serde_json::to_string(&shell);
        drop(shell);
        lock(&self.shared.registry).panes = registry;
        {
            let mut index = lock(&self.shared.index);
            index.hookless = hookless;
            index.waiting = waiting;
            index.terminals = terminals;
        }
        match body {
            Ok(body) if body != self.last_view => {
                self.revision += 1;
                // `revision` is the first field: the body as it is, with this revision in it.
                let json = body
                    .strip_prefix(UNREVISED)
                    .map(|rest| format!("{{\"revision\":{}{rest}", self.revision));
                self.last_view = body;
                match json {
                    Some(json) => self.shared.out.publish_view(json),
                    None => tracing::warn!("shell view not encoded as expected"),
                }
            }
            Ok(_) => {}
            Err(error) => tracing::warn!(%error, "shell view not encoded"),
        }
    }

    /// Recompute every terminal's claim.
    pub(super) fn reclaim_all(&mut self) {
        let terminals: HashSet<String> = self
            .claims
            .current
            .keys()
            .chain(self.docs.pane_of.keys())
            .cloned()
            .collect();
        for terminal in terminals {
            self.reclaim(&terminal, false);
        }
    }

    /// Recompute `terminal`'s claim from its labels, foreground and pane. A
    /// new claim is checked on the host; with `reverify`, a pending one is
    /// checked again, and the session of an unlabelled agent is proved again
    /// (a turn may have ended in a new one).
    pub(super) fn reclaim(&mut self, terminal: &str, reverify: bool) {
        let (labelled, detected, native) =
            match (self.docs.pane_of.get(terminal), self.records.get(terminal)) {
                (Some(pane), Some(record)) => {
                    let labelled = identity::claim(record, pane)
                        .ok()
                        .map(|claim| (pane.clone(), claim));
                    let detected = labelled.is_none().then(|| detect::target(record)).flatten();
                    let native = (labelled.is_none() && detected.is_none())
                        .then(|| identity::pending_native(record, pane))
                        .flatten();
                    (labelled, detected, native)
                }
                _ => (None, None, None),
            };
        if let Some(target) = detected {
            self.detect(terminal, target, reverify);
            return;
        }
        if let Some(pending) = native {
            self.native(terminal, &pending, reverify);
            return;
        }
        self.claims.targets.remove(terminal);
        let now = labelled;
        let changed = self.claims.current.get(terminal) != now.as_ref();
        if changed {
            tracing::info!(terminal = %terminal, available = now.is_some(), "core identity claim changed");
            self.drop_claim(terminal);
            if let Some(now) = now {
                self.claims.current.insert(terminal.to_owned(), now);
                self.verify(terminal);
            }
        } else if reverify
            && self.claims.current.contains_key(terminal)
            && self.claims.verdicts.get(terminal) != Some(&Verdict::Confirmed)
        {
            self.verify(terminal);
        }
    }

    /// Forget `terminal`'s claim, its verdict and its published instance.
    fn drop_claim(&mut self, terminal: &str) {
        self.claims.verdicts.remove(terminal);
        self.unpublish(terminal);
        self.claims.current.remove(terminal);
        self.dirty_view = true;
    }

    fn unpublish(&self, terminal: &str) {
        lock(&self.shared.index)
            .instances
            .retain(|_, core| core.identity.terminal_id != terminal);
    }

    /// The terminal runs `target`, no hook labelled it: a new process is
    /// proved at once, the same one again on an event that may have moved its
    /// session. Without the kernel proof of process starts nothing is proved.
    fn detect(&mut self, terminal: &str, target: Target, reverify: bool) {
        if self.core_run.is_none() {
            self.claims.targets.remove(terminal);
            self.drop_claim(terminal);
            return;
        }
        let known = self.claims.targets.get(terminal).map(|(held, _)| held) == Some(&target);
        if known && !reverify {
            return;
        }
        if !known {
            tracing::info!(terminal = %terminal, agent = target.agent.name(), "core agent process changed");
            self.drop_claim(terminal);
            self.claims
                .targets
                .insert(terminal.to_owned(), (target.clone(), None));
        }
        self.prove(terminal, target);
    }

    /// The terminal runs an omp-native host whose OMP no hook labelled
    /// (`pending`): the session the host's state file names is that OMP's
    /// claim. Read at once for a new host, again on an event that may have
    /// moved the session, and on the pump's tick while none is confirmed.
    fn native(&mut self, terminal: &str, pending: &Claim, reverify: bool) {
        self.claims.targets.remove(terminal);
        let held = self
            .claims
            .current
            .get(terminal)
            .is_some_and(|(pane, claim)| {
                *pane == pending.identity.pane_id && claim.host_state == pending.host_state
            });
        if !held && self.claims.current.contains_key(terminal) {
            self.drop_claim(terminal);
        }
        if held && !reverify {
            return;
        }
        let Some(state) = pending.host_state.clone() else {
            return;
        };
        if self.claims.inflight.contains(terminal) {
            self.claims.again.insert(terminal.to_owned());
            return;
        }
        let exec = self.exec.clone();
        let to = self.verified.clone();
        let address = terminal.to_owned();
        let spawned = thread::Builder::new()
            .name("herdline-core-native".into())
            .spawn(move || {
                let found = match exec.run(
                    identity::native_state_command(&state),
                    identity::VERIFY_TIMEOUT,
                    identity::VERIFY_LIMIT,
                ) {
                    Ok(output) => identity::native_session(output.exit_status, &output.tail),
                    Err(error) => {
                        tracing::warn!(%error, "omp-native host state not read");
                        None
                    }
                };
                let _ = to.send(Verified::Native(address, state, found));
            });
        match spawned {
            Ok(_) => {
                self.claims.inflight.insert(terminal.to_owned());
            }
            Err(error) => tracing::warn!(%error, "omp-native host state read not started"),
        }
    }

    /// Unlabelled omp-native hosts whose OMP has no confirmed session: their
    /// state files are read again, the host names the session only once
    /// OMP holds it open.
    pub(super) fn reread_native(&mut self) {
        let due: Vec<String> = self
            .docs
            .pane_of
            .iter()
            .filter(|(terminal, pane)| {
                self.claims.verdicts.get(*terminal) != Some(&Verdict::Confirmed)
                    && self.records.get(*terminal).is_some_and(|record| {
                        identity::claim(record, pane).is_err()
                            && identity::pending_native(record, pane).is_some()
                    })
            })
            .map(|(terminal, _)| terminal.clone())
            .collect();
        for terminal in due {
            self.reclaim(&terminal, true);
        }
    }

    /// The host's state file `state` named `found` for `terminal`'s OMP; it
    /// counts only while that very host runs there unlabelled.
    fn native_read(&mut self, terminal: &str, state: &str, found: Option<NativeSession>) {
        self.claims.inflight.remove(terminal);
        let Some(pane) = self.docs.pane_of.get(terminal).cloned() else {
            return;
        };
        let Some(record) = self.records.get(terminal) else {
            return;
        };
        if identity::claim(record, &pane).is_ok() {
            return;
        }
        let Some(pending) = identity::pending_native(record, &pane)
            .filter(|pending| pending.host_state.as_deref() == Some(state))
        else {
            return;
        };
        // Nothing named yet, or not this host's: what holds stays.
        let Some(claim) = found.and_then(|found| identity::native_claim(&pending, record, &found))
        else {
            return;
        };
        let now = (pane, claim);
        if self.claims.current.get(terminal) == Some(&now) {
            if self.claims.verdicts.get(terminal) != Some(&Verdict::Confirmed) {
                self.verify(terminal);
            }
            return;
        }
        tracing::info!(terminal = %terminal, "omp-native host named its session");
        self.drop_claim(terminal);
        self.claims.current.insert(terminal.to_owned(), now);
        self.verify(terminal);
    }

    /// Prove `target`'s session on the host, off this thread.
    fn prove(&mut self, terminal: &str, target: Target) {
        if self.claims.inflight.contains(terminal) {
            self.claims.again.insert(terminal.to_owned());
            return;
        }
        let exec = self.exec.clone();
        let to = self.verified.clone();
        let address = terminal.to_owned();
        let spawned = thread::Builder::new()
            .name("herdline-core-prove".into())
            .spawn(move || {
                let outcome =
                    match exec.run(detect::command(&target), detect::TIMEOUT, detect::LIMIT) {
                        Ok(output) => detect::outcome(output.exit_status, &output.tail),
                        Err(error) => {
                            tracing::warn!(%error, "agent session not proved");
                            Outcome::Unavailable
                        }
                    };
                let _ = to.send(Verified::Proved(address, target, outcome));
            });
        match spawned {
            Ok(_) => {
                self.claims.inflight.insert(terminal.to_owned());
                self.dirty_view = true;
            }
            Err(error) => tracing::warn!(%error, "session proof not started"),
        }
    }

    /// Check `terminal`'s current claim on the host, off this thread.
    fn verify(&mut self, terminal: &str) {
        if self.claims.inflight.contains(terminal) {
            self.claims.again.insert(terminal.to_owned());
            return;
        }
        let Some((_, claim)) = self.claims.current.get(terminal).cloned() else {
            return;
        };
        let exec = self.exec.clone();
        let to = self.verified.clone();
        let address = terminal.to_owned();
        let spawned = thread::Builder::new()
            .name("herdline-core-verify".into())
            .spawn(move || {
                let verdict = match exec.run(
                    identity::verify_command(&claim),
                    identity::VERIFY_TIMEOUT,
                    identity::VERIFY_LIMIT,
                ) {
                    Ok(output) => Some(identity::verdict(output.exit_status)),
                    Err(error) => {
                        tracing::warn!(%error, "agent identity not checked");
                        None
                    }
                };
                let _ = to.send(Verified::Hook(address, claim, verdict));
            });
        match spawned {
            Ok(_) => {
                self.claims.inflight.insert(terminal.to_owned());
            }
            Err(error) => tracing::warn!(%error, "identity check not started"),
        }
    }

    /// A host check came back; it counts only for the claim it checked.
    pub(super) fn verified(&mut self, verified: Verified) {
        let terminal = match verified {
            Verified::Hook(terminal, claim, verdict) => {
                self.hook_verified(&terminal, claim, verdict);
                terminal
            }
            Verified::Proved(terminal, target, outcome) => {
                self.proved(&terminal, &target, outcome);
                terminal
            }
            Verified::Native(terminal, state, found) => {
                self.native_read(&terminal, &state, found);
                terminal
            }
        };
        if self.claims.again.remove(&terminal) {
            self.reclaim(&terminal, true);
        }
    }

    fn hook_verified(&mut self, terminal: &str, claim: Claim, verdict: Option<Verdict>) {
        self.claims.inflight.remove(terminal);
        let current = self
            .claims
            .current
            .get(terminal)
            .filter(|(_, now)| *now == claim)
            .cloned();
        if let Some((pane, claim)) = current {
            tracing::info!(terminal = %terminal, ?verdict, "core identity verification completed");
            match verdict {
                Some(verdict) => {
                    self.claims.verdicts.insert(terminal.to_owned(), verdict);
                }
                None => {
                    self.claims.verdicts.remove(terminal);
                }
            }
            self.unpublish(terminal);
            if matches!(verdict, Some(Verdict::Confirmed | Verdict::Pending)) {
                self.publish(&pane, claim, terminal);
            }
            self.dirty_view = true;
        }
    }

    /// The host proved, or refused, a session for the process `target`; it
    /// counts only while the terminal still runs that process.
    fn proved(&mut self, terminal: &str, target: &Target, outcome: Outcome) {
        self.claims.inflight.remove(terminal);
        if self.claims.targets.get(terminal).map(|(held, _)| held) != Some(target) {
            return;
        }
        let Some(pane) = self.docs.pane_of.get(terminal).cloned() else {
            return;
        };
        tracing::info!(terminal = %terminal, agent = target.agent.name(), ?outcome, "core agent session proof completed");
        let refused = match outcome {
            Outcome::Unavailable => return,
            Outcome::Refused(why) => Some(why),
            Outcome::Proved(proved) => match detect::claim(target, &proved, &pane, terminal) {
                Some(claim) => {
                    let same =
                        self.claims.current.get(terminal) == Some(&(pane.clone(), claim.clone()));
                    if !same {
                        self.drop_claim(terminal);
                        self.claims
                            .current
                            .insert(terminal.to_owned(), (pane.clone(), claim.clone()));
                        self.claims
                            .verdicts
                            .insert(terminal.to_owned(), Verdict::Confirmed);
                        self.publish(&pane, claim, terminal);
                    }
                    None
                }
                None => Some(Why::Unproven),
            },
        };
        if let Some(why) = refused {
            self.drop_claim(terminal);
            if let Some(entry) = self.claims.targets.get_mut(terminal) {
                entry.1 = Some(why);
            }
        } else if let Some(entry) = self.claims.targets.get_mut(terminal) {
            entry.1 = None;
        }
        self.dirty_view = true;
    }

    /// Make `claim` the confirmed instance of block `pane`.
    fn publish(&self, pane: &str, claim: Claim, terminal: &str) {
        let core = self.core_of(claim, terminal);
        lock(&self.shared.index)
            .instances
            .insert(pane.to_owned(), core);
    }

    /// `claim` of `terminal` as the instance Chat reads.
    fn core_of(&self, claim: Claim, terminal: &str) -> transcript::Core {
        transcript::Core {
            identity: claim.identity,
            session_id: claim.session_id,
            argv: claim.argv,
            status: view::status(self.records.get(terminal).and_then(state)).to_owned(),
            session: self.shared.session.clone(),
            run: self.core_run.clone(),
            host_state: claim.host_state,
            resolved: claim.resolved,
        }
    }
}

/// The reason a pane's Chat is read only: its live terminal runs OMP in
/// the foreground without Herdline's hook labels. Whether that OMP is bound
/// to a session is proved on the host at each read, never here.
const HOOKLESS_OMP: &str = "hookless_omp";
/// How a view with `revision: 0` starts: its serialized body, before the revision it is published under.
const UNREVISED: &str = "{\"revision\":0";

fn hookless_omp(record: &Value) -> bool {
    record["state"] == "live"
        && !record["address"].as_str().is_some_and(identity::remote)
        && record["foreground"]["name"] == "omp"
        && record["labels"]
            .as_object()
            .is_none_or(|labels| !labels.keys().any(|key| key.starts_with("herdline.")))
}

/// The pid of the agent in `record` that the core's restart would take as
/// it stands ([`super::restart::plan`]: OMP or Pi by its command line, idle
/// or done, started from a shell), else `None`, so the phone offers a
/// restart only where the core would not refuse it up front.
fn restartable(record: &Value) -> Option<u64> {
    let agent = super::restart::agent_in(record)?;
    super::restart::plan(record, agent).ok()?;
    record["foreground"]["pid"].as_u64()
}

#[cfg(test)]
mod tests {
    use super::restartable;
    use serde_json::{Value, json};

    fn record(state: &str, shell: u64, argv: &[&str]) -> Value {
        json!({"address": "t1", "state": "live", "pid": shell, "status": {"state": state},
            "foreground": {"pid": 20, "name": "omp", "argv": argv, "cwd": "/w"}})
    }

    /// The offer is for the process the restart would take, and only where
    /// the restart would not refuse it up front: a binary Herdr names `omp`
    /// but whose command line is not OMP's is no restart (`not_omp`).
    #[test]
    fn a_hookless_omp_is_restartable_only_where_the_core_restart_takes_it() {
        assert_eq!(
            restartable(&record("idle", 10, &["/usr/bin/omp", "-c"])),
            Some(20)
        );
        assert_eq!(restartable(&record("done", 10, &["omp"])), Some(20));
        assert_eq!(restartable(&record("idle", 10, &["/q/bin/omp-real"])), None);
        assert_eq!(restartable(&record("working", 10, &["omp"])), None);
        // Started by a launcher, not a shell: nothing to type its command line into.
        assert_eq!(restartable(&record("idle", 20, &["omp"])), None);
    }
}
