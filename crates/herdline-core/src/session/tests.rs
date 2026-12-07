use super::*;
use serde_json::Value;

fn json(event: UiEvent) -> Value {
    serde_json::from_str(&event.to_json()).unwrap()
}

#[test]
fn an_outdated_host_install_refused_by_the_bridge_is_a_version_mismatch() {
    let error = Error::Client(herdr_client::Error::BridgeIncompatible {
        generation: None,
        version: Some("0.8.0".into()),
    });
    assert_eq!(
        connector_mismatch(&error),
        Some(VersionMismatch::DaemonOutdated {
            server_version: Some("0.8.0".into())
        })
    );
}

#[test]
fn other_connector_failures_are_not_version_mismatches() {
    assert_eq!(connector_mismatch(&Error::Timeout), None);
    assert_eq!(
        connector_mismatch(&Error::Client(herdr_client::Error::SshTimeout)),
        None
    );
}

#[test]
fn version_mismatches_name_the_side_to_update() {
    let daemon = json(
        VersionMismatch::DaemonOutdated {
            server_version: Some("0.8.0".into()),
        }
        .into(),
    );
    assert_eq!(daemon["type"], "version_mismatch");
    assert_eq!(daemon["outdated"], "daemon");
    assert_eq!(daemon["server_version"], "0.8.0");
    assert_eq!(daemon["min_version"], MIN_HERDR_VERSION);

    let app = json(
        VersionMismatch::ClientOutdated {
            server_version: None,
        }
        .into(),
    );
    assert_eq!(app["outdated"], "app");
    assert!(app["server_version"].is_null());
}

#[test]
fn a_rejected_sign_in_names_the_hop_to_retry() {
    let error = Error::AuthRejected {
        hop: 1,
        host: "box:22".into(),
    };
    let event = json(connector_refusal(&error).unwrap());
    assert_eq!(event["type"], "auth_rejected");
    assert_eq!(event["hop"], 1);
    assert_eq!(event["host"], "box:22");
}

#[test]
fn a_second_factor_is_its_own_refusal_not_a_rejected_sign_in() {
    let error = Error::SecondFactor {
        hop: 1,
        host: "box:22".into(),
    };
    let event = json(connector_refusal(&error).unwrap());
    assert_eq!(event["type"], "second_factor");
    assert_eq!(event["hop"], 1);
    assert_eq!(event["host"], "box:22");
}

#[test]
fn an_untrusted_host_key_is_a_refusal_and_a_timeout_is_not() {
    let untrusted = Error::UntrustedHostKey {
        hop: 0,
        host: "box:22".into(),
        fingerprint: "SHA256:x".into(),
        changed: false,
    };
    assert_eq!(
        json(connector_refusal(&untrusted).unwrap())["type"],
        "host_key"
    );
    assert!(connector_refusal(&Error::Timeout).is_none());
}

#[test]
fn a_bridge_closed_before_any_herdr_answered_offers_an_install() {
    let error = Error::Client(herdr_client::Error::SshClosed);
    let event = connector_refusal(&error).unwrap();
    assert_eq!(event, UiEvent::HerdrMissing);
    assert_eq!(json(event)["type"], "herdr_missing");
    assert_eq!(connector_refusal(&Error::SshClosed), None);
}

/// Classic Herdr over a stand-in daemon on a socket pair, with the host's
/// `herdr` CLI and `ps` stood in on PATH, as the backend contract drives it.
mod contract {
    use super::*;
    use crate::backend::contract::{self, Rig};
    use crate::composer::tests::frame;
    use herdr_client::protocol::{
        self, ClientMessage, ServerMessage,
        endpoint::{ENDPOINT_SNAPSHOT_KIND, ENDPOINT_WELCOME_KIND},
    };
    use std::{
        collections::HashMap,
        os::unix::net::UnixStream,
        sync::atomic::{AtomicBool, Ordering},
    };

    const WELCOME: &str =
        include_str!("../../../herdr-protocol/tests/fixtures/endpoint-welcome-v1.json");
    const SNAPSHOT: &str =
        include_str!("../../../herdr-protocol/tests/fixtures/endpoint-snapshot-v1.json");
    const PANE: &str = "w1:p1";
    /// The fixture snapshot's daemon run.
    const BOOT: &str = "boot-v1";

    /// The host's CLI as Herdr's own reports an idle omp started from zsh:
    /// `pane get`, `pane process-info`, and `pane run`, which only logs.
    const HERDR: &str = r#"#!/bin/sh
shift 2
case "$1 $2" in
  "pane get") echo '{"result":{"pane":{"agent":"omp","agent_status":"idle","agent_session":{"kind":"path","value":"/s/a.jsonl"}}}}';;
  "pane process-info") echo '{"result":{"process_info":{"shell_pid":10,"foreground_processes":[{"pid":20,"argv":["omp","--resume=/s/a.jsonl"]}]}}}';;
  "pane run") printf '%s\n' "$4" >> "$HOME/lines.log";;
esac
"#;
    const PS: &str = "#!/bin/sh\nprintf '10 1 zsh\\n20 10 omp\\n'\n";

    struct Fake {
        herdr: Herdr,
        /// Dropped to let the connector reach the stand-in daemon.
        open: Mutex<Option<Sender<()>>>,
        /// The daemon's end of the socket, once connected.
        daemon: Arc<Mutex<Option<UnixStream>>>,
        typed: Arc<Mutex<String>>,
        republish: AtomicBool,
        home: tempfile::TempDir,
    }

    fn send(daemon: &Mutex<Option<UnixStream>>, kind: &str, data: &str) {
        let mut daemon = lock(daemon);
        let message = ServerMessage::EndpointControl {
            kind: kind.into(),
            data: data.into(),
        };
        protocol::write_message(
            daemon.as_mut().unwrap(),
            &message,
            protocol::MAX_GRAPHICS_FRAME_SIZE,
        )
        .unwrap();
    }

    /// Answer the client's hello with the fixture welcome and snapshot, then
    /// record the text it types, in order.
    fn serve(
        stream: UnixStream,
        daemon: Arc<Mutex<Option<UnixStream>>>,
        typed: Arc<Mutex<String>>,
    ) {
        let mut reader = stream.try_clone().unwrap();
        *lock(&daemon) = Some(stream);
        thread::spawn(move || {
            let Ok(ClientMessage::EndpointControl { .. }) =
                protocol::read_message(&mut reader, protocol::MAX_FRAME_SIZE)
            else {
                return;
            };
            send(&daemon, ENDPOINT_WELCOME_KIND, WELCOME);
            send(&daemon, ENDPOINT_SNAPSHOT_KIND, SNAPSHOT);
            while let Ok(message) = protocol::read_message(&mut reader, protocol::MAX_FRAME_SIZE) {
                if let ClientMessage::ClientShellPaneInput { events, .. } = message {
                    for event in events {
                        if let ClientPaneInputEvent::TextCommit(text) = event {
                            lock(&typed).push_str(&text);
                        }
                    }
                }
            }
        });
    }

    impl Fake {
        fn new() -> Self {
            let home = tempfile::tempdir().unwrap();
            let bin = home.path().join("bin");
            std::fs::create_dir_all(&bin).unwrap();
            for (name, script) in [("herdr", HERDR), ("ps", PS)] {
                let path = bin.join(name);
                std::fs::write(&path, script).unwrap();
                std::fs::set_permissions(
                    &path,
                    std::os::unix::fs::PermissionsExt::from_mode(0o755),
                )
                .unwrap();
            }
            let options = options(80, 24, 9, 18);
            let (shared, events) = Shared::new("s".to_owned(), &options);
            *lock(&shared.boot) = Some(BOOT.to_owned());
            lock(&shared.registry).boot = Some(BOOT.to_owned());
            *lock(&shared.exec) = Some(ssh::Exec::local(vec![
                ("HOME".to_owned(), home.path().display().to_string()),
                (
                    "PATH".to_owned(),
                    format!("{}:/usr/bin:/bin", bin.display()),
                ),
            ]));
            let (open, opened) = bounded::<()>(0);
            let daemon: Arc<Mutex<Option<UnixStream>>> = Arc::default();
            let typed: Arc<Mutex<String>> = Arc::default();
            let (to_daemon, to_typed) = (daemon.clone(), typed.clone());
            let herdr = Herdr::open(shared, events, options, Theme::DARK, move |_| {
                // Stalled until released: herdr-client queues every command meanwhile.
                let _ = opened.recv();
                let (ours, theirs) = UnixStream::pair()?;
                serve(theirs, to_daemon, to_typed);
                Ok(Transport::Local(ours))
            })
            .unwrap();
            Self {
                herdr,
                open: Mutex::new(Some(open)),
                daemon,
                typed,
                republish: AtomicBool::new(false),
                home,
            }
        }
    }

    impl Rig for Fake {
        fn backend(&self) -> &dyn backend::Backend {
            &self.herdr
        }

        fn pane(&self) -> String {
            PANE.to_owned()
        }

        fn stall(&self) -> String {
            String::new()
        }

        fn release(&self) {
            lock(&self.open).take();
        }

        fn typed(&self) -> String {
            lock(&self.typed).clone()
        }

        /// Herdr refuses commands of a run whose snapshot it has not read yet.
        fn stalled_input_lands(&self) -> bool {
            false
        }

        fn show(&self, screen: &str) {
            self.herdr
                .shared
                .out
                .shown()
                .publish(frame(PANE, screen), HashMap::new());
        }

        fn restart_lines(&self) -> Vec<String> {
            std::fs::read_to_string(self.home.path().join("lines.log"))
                .unwrap_or_default()
                .lines()
                .map(str::to_owned)
                .collect()
        }

        /// The daemon's first snapshot is the connection's own; later ones
        /// send the same snapshot again.
        fn publish_view(&self) {
            if self.republish.swap(true, Ordering::AcqRel) {
                send(&self.daemon, ENDPOINT_SNAPSHOT_KIND, SNAPSHOT);
            }
        }

        fn begin(&self) -> String {
            contract::begin("s", BOOT, PANE)
        }

        fn claim(&self, _pane: &str) -> Option<transcript::Identity> {
            None
        }
    }

    #[test]
    fn typing_on_a_full_queue_lands_as_a_prefix_without_gaps() {
        contract::typing_on_a_full_queue_lands_as_a_prefix_without_gaps(&Fake::new());
    }

    #[test]
    fn an_unchanged_view_is_not_announced_again() {
        contract::an_unchanged_view_is_not_announced_again(&Fake::new());
    }

    #[test]
    fn a_restart_types_nothing_into_a_box_that_holds_a_draft() {
        contract::a_restart_types_nothing_into_a_box_that_holds_a_draft(&Fake::new());
    }

    #[test]
    fn a_disconnect_cancels_the_links_uploads() {
        contract::a_disconnect_cancels_the_links_uploads(&Fake::new());
    }

    #[test]
    fn a_watch_follows_the_source_its_read_does() {
        contract::a_watch_follows_the_source_its_read_does(&Fake::new());
    }
}
