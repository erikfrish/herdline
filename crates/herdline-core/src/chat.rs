//! Chat's calls that reach an agent through the host, shared by every
//! backend: the ingress call (send, steer, abort, ask), the OMP control
//! call and the order in which a stop tries the agent's own endpoint before
//! the pane's key. A backend only says where it finds the agent's instance,
//! what it does for an agent without an endpoint, and how it presses a key.

use crate::{
    Error, Result, agent::Agent, backend::Source, composer::Refusal, delivery, hold, ingress,
    reply::NoEndpoint, ssh::Exec, util::sh,
};

pub(crate) trait ChatHost {
    /// The Herdr session this connection speaks to.
    fn session(&self) -> &str;
    /// The boot ID of the daemon run the connection last saw.
    fn boot(&self) -> Option<String>;
    /// Commands on the host, once the connection is up.
    fn exec(&self) -> Option<Exec>;
    /// Where `pane`'s OMP instance is reached; `None` when the backend
    /// confirmed no instance in it.
    fn omp_source(&self, pane: &str) -> Option<Source>;
    /// Wake a hibernated OMP pane before sending to it, returning the newly
    /// confirmed live source and updating `request.instance`.
    fn wake_omp(&self, _pane: &str, _request: &mut ingress::Request) -> Option<Source> {
        None
    }
    /// An ingress call for an agent that is not OMP and not a stop.
    fn other_agent(&self, exec: &Exec, request: ingress::Request) -> Result<String>;
    /// Stop the working agent with a key on the pane.
    fn stop(&self, exec: &Exec, request: &ingress::Request) -> String;
}

/// One call to the pane's OMP ingress endpoint, as JSON; see [`ingress`]. A
/// send is refused while the pane's last PTY delivery is unsettled, as a PTY
/// delivery would be. Blocks on the host.
pub(crate) fn ingress(
    host: &(impl ChatHost + ?Sized),
    request: ingress::Request,
) -> Result<String> {
    if request.session != host.session() || host.boot().as_deref() != Some(request.boot.as_str()) {
        return Ok(delivery::refused(Refusal::BootChanged));
    }
    let send = request.op == ingress::Op::Send;
    if send && hold::holds().is_held(&request.target()) {
        return Ok(delivery::refused(Refusal::Unsettled));
    }
    let Some(exec) = host.exec() else {
        // Nothing was sent: a send is refused, the rest have no answer.
        return if send {
            Ok(delivery::refused(Refusal::NotConnected))
        } else {
            Err(Error::NotReady)
        };
    };
    let agent = request.instance.agent;
    if request.op == ingress::Op::Abort && !agent.stops_by_endpoint() {
        // The agent's own abort first, where its endpoint offers one (OMP, Pi);
        // the pane's key only when nothing went there.
        if agent.has_endpoint()
            && let Some(source) = host.omp_source(&request.pane)
        {
            let reply = ingress::run(&exec, source.get(), request.clone())?;
            if reply.reached() {
                return Ok(reply.into_json());
            }
        }
        return Ok(host.stop(&exec, &request));
    }
    if request.op == ingress::Op::Abort && agent == Agent::Codex {
        // A Codex attached to the shared app-server stops over its own
        // `turn/interrupt`; one that is not (started by hand) is not reached
        // there, and its pane's key stops it.
        let reply = host.other_agent(&exec, request.clone())?;
        if serde_json::from_str::<serde_json::Value>(&reply)
            .is_ok_and(|reply| reply["endpoint"] == "live")
        {
            return Ok(reply);
        }
        return Ok(host.stop(&exec, &request));
    }
    if !agent.has_endpoint() {
        return host.other_agent(&exec, request);
    }
    let mut request = request;
    if request.instance.pid.is_none() && request.instance.source.ends_with(":hibernated") {
        if request.op == ingress::Op::State {
            return Ok(
                serde_json::json!({"endpoint": "live", "state": {"idle": true, "queued": []}})
                    .to_string(),
            );
        }
        if send {
            let pane = request.pane.clone();
            return match host.wake_omp(&pane, &mut request) {
                Some(source) => Ok(ingress::run(&exec, source.get(), request)?.into_json()),
                None => Ok(delivery::refused(Refusal::InstanceUnknown)),
            };
        }
    }
    match host.omp_source(&request.pane) {
        Some(source) => Ok(ingress::run(&exec, source.get(), request)?.into_json()),
        None if send => Ok(delivery::refused(Refusal::InstanceUnknown)),
        None => Ok(NoEndpoint::Unusable {
            reason: "instance_unknown",
        }
        .json()),
    }
}

/// One control call to the pane's OMP ingress endpoint (commands, models,
/// thinking, context), as JSON; see [`ingress::control`]. Blocks on the host.
pub(crate) fn omp_control(
    host: &(impl ChatHost + ?Sized),
    request: ingress::Control,
) -> Result<String> {
    if request.session != host.session() || host.boot().as_deref() != Some(request.boot.as_str()) {
        return Ok(ingress::control_failed("boot_changed"));
    }
    let Some(exec) = host.exec() else {
        return Ok(ingress::control_failed("not_connected"));
    };
    // OpenCode, Kilo and a shared-server Codex have no OMP endpoint: their
    // model controls go through the control script of their own server.
    if matches!(
        request.instance.agent,
        Agent::OpenCode | Agent::Kilo | Agent::Codex
    ) {
        return match host.omp_source(&request.pane) {
            Some(source) => crate::agent_chat::control(&exec, source.get(), request),
            None => Ok(ingress::control_failed("instance_unknown")),
        };
    }
    match host.omp_source(&request.pane) {
        Some(source) => ingress::control(&exec, source.get(), request),
        None => Ok(ingress::control_failed("instance_unknown")),
    }
}

/// Most file names one listing carries.
const FILES_MAX: usize = 2000;
const FILE_NAME_MAX: usize = 1024;
const FILES_WAIT: std::time::Duration = std::time::Duration::from_secs(10);
/// Room for [`FILES_MAX`] long names; the host's own `head` is the real cap.
const FILES_BYTES: usize = 1 << 20;

/// What the composer's `@` completion lists: the files under `cwd`, read-only
/// and bounded. A git work tree lists its tracked and unignored files; any
/// other folder its files at most three folders down.
fn files_command(cwd: &str) -> String {
    let script = format!(
        "exec 2>/dev/null; cd {} || exit 3; \
         if git rev-parse --is-inside-work-tree >/dev/null; then \
         git ls-files --cached --others --exclude-standard; \
         else find . -maxdepth 4 -type f -not -path '*/.git/*' | sed 's|^\\./||'; fi \
         | head -n {}",
        herdr_client::shell_quote(cwd),
        FILES_MAX + 1,
    );
    sh(&script)
}

/// The JSON of a listing from the command's output: `{"ok":true,"files":[…],
/// "truncated":bool}`, or `{"ok":false,"reason"}`.
fn files_reply(output: &crate::ssh::Output) -> String {
    if output.exit_status != Some(0) {
        return ingress::control_failed(if output.exit_status == Some(3) {
            "no_folder"
        } else {
            "unavailable"
        });
    }
    let text = String::from_utf8_lossy(&output.tail);
    let mut files: Vec<&str> = text
        .lines()
        .filter(|name| {
            !name.is_empty() && name.len() <= FILE_NAME_MAX && !name.contains(char::is_control)
        })
        .collect();
    let truncated = files.len() > FILES_MAX;
    files.truncate(FILES_MAX);
    serde_json::json!({"ok": true, "files": files, "truncated": truncated}).to_string()
}

/// The files of `request`'s `{"cwd": "/absolute/folder"}` on the host, as JSON;
/// see [`files_reply`]. Blocks on the host: call it from a background thread.
pub(crate) fn host_files(host: &(impl ChatHost + ?Sized), request: &str) -> Result<String> {
    #[derive(serde::Deserialize)]
    struct Request {
        cwd: String,
    }
    let Request { cwd } = serde_json::from_str(request)?;
    if !cwd.starts_with('/') || cwd.len() > 4096 || cwd.contains(char::is_control) {
        return Ok(ingress::control_failed("bad_request"));
    }
    let Some(exec) = host.exec() else {
        return Ok(ingress::control_failed("not_connected"));
    };
    let output = exec.run(files_command(&cwd), FILES_WAIT, FILES_BYTES)?;
    Ok(files_reply(&output))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ssh::Output;
    use serde_json::{Value, json};

    fn listed(cwd: &std::path::Path) -> Value {
        let exec = Exec::local(vec![(
            "PATH".into(),
            std::env::var("PATH").unwrap_or_default(),
        )]);
        let output = exec
            .run(
                files_command(&cwd.to_string_lossy()),
                FILES_WAIT,
                FILES_BYTES,
            )
            .unwrap_or(Output {
                exit_status: None,
                tail: Vec::new(),
            });
        serde_json::from_str(&files_reply(&output)).unwrap_or_default()
    }

    #[test]
    fn a_folder_lists_its_files_three_folders_down_and_skips_dot_git() {
        let root = std::env::temp_dir().join(format!("hl-files-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        let deep = root.join("a/b/c/d");
        std::fs::create_dir_all(&deep).unwrap_or_default();
        for file in ["top.txt", "a/one.rs", "a/b/c/three.rs", "a/b/c/d/four.rs"] {
            std::fs::write(root.join(file), "x").unwrap_or_default();
        }
        std::fs::create_dir_all(root.join("sp ace")).unwrap_or_default();
        std::fs::write(root.join("sp ace/it's.md"), "x").unwrap_or_default();
        let reply = listed(&root);
        let mut files: Vec<String> = reply["files"]
            .as_array()
            .map(|a| {
                a.iter()
                    .filter_map(|f| f.as_str().map(str::to_owned))
                    .collect()
            })
            .unwrap_or_default();
        files.sort();
        assert_eq!(
            files,
            ["a/b/c/three.rs", "a/one.rs", "sp ace/it's.md", "top.txt"]
        );
        assert_eq!(reply["truncated"], false);
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn a_missing_folder_and_a_failed_command_are_told_apart() {
        let missing = listed(std::path::Path::new("/nonexistent-hl-folder"));
        assert_eq!(missing, json!({"ok": false, "reason": "no_folder"}));
        let failed = Output {
            exit_status: Some(1),
            tail: Vec::new(),
        };
        assert_eq!(
            serde_json::from_str::<Value>(&files_reply(&failed)).unwrap_or_default(),
            json!({"ok": false, "reason": "unavailable"})
        );
    }

    #[test]
    fn a_listing_is_capped_and_odd_names_are_left_out() {
        let mut tail = String::new();
        for n in 0..=FILES_MAX {
            tail.push_str(&format!("f{n}\n"));
        }
        tail.push_str("bad\tname\n\n");
        let reply: Value = serde_json::from_str(&files_reply(&Output {
            exit_status: Some(0),
            tail: tail.into_bytes(),
        }))
        .unwrap_or_default();
        assert_eq!(reply["files"].as_array().map(Vec::len), Some(FILES_MAX));
        assert_eq!(reply["truncated"], true);
    }
}
