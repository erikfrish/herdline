//! Host-side scripts and extensions embedded into the library.
//! The files live under `host/` at the repository root; this is the one place
//! that names their paths.

pub(crate) const AGENT_CHAT_CLAUDE_CTL: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/agent_chat/claude_ctl.py"
));
/// The Claude Code hook the installer stages in `~/.claude/hooks/`.
pub(crate) const CLAUDE_HOOK: &[u8] = include_bytes!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/claude/herdline-claude-hook.py"
));
pub(crate) const HERDR_INSTALL_CLAUDE_HOOK: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/herdr/install_claude_hook.py"
));
pub(crate) const AGENT_CHAT_CODEX_CTL: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/agent_chat/codex_ctl.py"
));
pub(crate) const AGENT_CHAT_CODEX_SERVER: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/agent_chat/codex_server.py"
));
pub(crate) const AGENT_CHAT_KILO_CTL: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/agent_chat/kilo_ctl.py"
));
pub(crate) const AGENT_CHAT_OPENCODE_CTL: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/agent_chat/opencode_ctl.py"
));
/// Agent Chat's gate: passes only a pane report that is exactly the expected instance.
pub(crate) const AGENT_CHAT_GATE_VERIFY: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/agent_chat/gate_verify.py"
));
/// The media helper plus a newline, to precede a control script in one heredoc.
pub(crate) const AGENT_CHAT_OPENCODE_MEDIA_LINE: &str = concat!(
    include_str!(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../host/py/agent_chat/opencode_media.py"
    )),
    "\n"
);
pub(crate) const HERDR_INSTALL_OMP_RUNTIME: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/herdr/install_omp_runtime.py"
));
/// Starts an agent in a fresh Herdr pane, only while it is still that pane.
pub(crate) const HERDR_START_AGENT: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/herdr/start_agent.py"
));
pub(crate) const HERDR_OMP_DISCOVERY: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/herdr/omp_discovery.py"
));
pub(crate) const INGRESS_NATIVE_HOST: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/ingress/native_host.py"
));
/// A relay for hosts that forbid forwarding (`DisableForwarding`): connects
/// to `127.0.0.1:<port>` and copies bytes both ways until either side
/// closes. Run as `python3 -c <script> <port>` on a plain exec channel.
pub(crate) const SSH_RELAY: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/ssh/relay.py"
));
/// [`SSH_RELAY`] for a Unix socket: `python3 -c <script> <socket path>`.
pub(crate) const SSH_RELAY_UNIX: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/ssh/relay_unix.py"
));
/// Reports a Tern pane as Herdr would, only while it still makes the confirmed claim.
pub(crate) const TRANSCRIPT_TERN_REPORT: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/transcript/tern_report.py"
));
pub(crate) const TRANSCRIPT_CORE_GET: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/transcript/core_get.py"
));
/// Chat's file watch: one per connection, told on stdin which session files to watch.
pub(crate) const TRANSCRIPT_WATCH: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/transcript/watch.py"
));
/// The agent resolver, then the checker that reports a core terminal as
/// Herdr would: one script, so a read re-proves the session it reports.
pub(crate) const TRANSCRIPT_CORE_REPORT: &str = concat!(
    include_str!(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../host/py/transcript/core_agent.py"
    )),
    "\n",
    include_str!(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../host/py/transcript/core_report.py"
    )),
);
/// The session an omp-native host's state file names, for an OMP no hook labelled.
pub(crate) const NATIVE_STATE: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/transcript/native_state.py"
));
/// The agent resolver, then the command that names a terminal's session.
pub(crate) const TRANSCRIPT_CORE_RESOLVE: &str = concat!(
    include_str!(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../host/py/transcript/core_agent.py"
    )),
    "\n",
    include_str!(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../host/py/transcript/core_resolve.py"
    )),
);
/// The agent resolver, then the binder that names a shared-server Codex's thread.
pub(crate) const TRANSCRIPT_CODEX_BIND: &str = concat!(
    include_str!(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../host/py/transcript/core_agent.py"
    )),
    "\n",
    include_str!(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../host/py/transcript/codex_bind.py"
    )),
);
pub(crate) const TRANSCRIPT_OMH_BIND: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/transcript/omh_bind.py"
));
pub(crate) const TRANSCRIPT_OMP_PROBE: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/transcript/omp_probe.py"
));
pub(crate) const TRANSCRIPT_RESOLVE_SESSION: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/transcript/resolve_session.py"
));
#[cfg(test)]
pub(crate) const GEMINI_WRAPPER: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/gemini/wrapper.js"
));
#[cfg(test)]
pub(crate) const GEMINI_HOOK: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/gemini/hook.js"
));
#[cfg(test)]
pub(crate) const GEMINI_SIDECAR: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/gemini/sidecar.js"
));
pub(crate) const OMP_CORE: &[u8] = include_bytes!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/omp/herdline-core.ts"
));
pub(crate) const OMP_INGRESS: &[u8] = include_bytes!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/omp/herdline-ingress.ts"
));
pub(crate) const OMP_SUBAGENTS: &[u8] = include_bytes!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/omp/live-subagents.ts"
));
pub(crate) const OMP_LIVE_REPLY: &[u8] = include_bytes!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/omp/live-reply.ts"
));
pub(crate) const OMP_DIALOGS: &[u8] = include_bytes!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/omp/herdline-dialogs.ts"
));
pub(crate) const OMP_HERDLINE_CONSTANTS: &[u8] = include_bytes!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/omp/herdline-constants.json"
));
pub(crate) const OMP_INGRESS_WIRE: &[u8] = include_bytes!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/omp/ingress-wire.ts"
));
pub(crate) const OMP_INGRESS_ROLES: &[u8] = include_bytes!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/omp/ingress-roles.ts"
));
pub(crate) const OMP_INGRESS_RECORDS: &[u8] = include_bytes!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/omp/ingress-records.ts"
));
pub(crate) const OMP_INGRESS_SEND: &[u8] = include_bytes!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/omp/ingress-send.ts"
));
pub(crate) const OMP_INGRESS_CONTROL: &[u8] = include_bytes!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/omp/ingress-control.ts"
));
pub(crate) const OMP_INGRESS_INTERCEPT: &[u8] = include_bytes!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/omp/ingress-intercept.ts"
));
pub(crate) const OMP_INGRESS_SERVER: &[u8] = include_bytes!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/omp/ingress-server.ts"
));
pub(crate) const OMP_PI_COMPAT: &[u8] = include_bytes!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/omp/pi-compat.ts"
));
pub(crate) const OMP_PI_DIALOGS: &[u8] = include_bytes!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/omp/pi-dialogs.ts"
));
/// Every file the OMP runtime is staged from, in the order of `hook_files` in contracts/constants.json.
pub(crate) const OMP_RUNTIME: &[(&str, &[u8])] = &[
    ("herdline-core.ts", OMP_CORE),
    ("herdline-ingress.ts", OMP_INGRESS),
    ("live-subagents.ts", OMP_SUBAGENTS),
    ("live-reply.ts", OMP_LIVE_REPLY),
    ("herdline-dialogs.ts", OMP_DIALOGS),
    ("herdline-constants.json", OMP_HERDLINE_CONSTANTS),
    ("ingress-wire.ts", OMP_INGRESS_WIRE),
    ("ingress-roles.ts", OMP_INGRESS_ROLES),
    ("ingress-records.ts", OMP_INGRESS_RECORDS),
    ("ingress-send.ts", OMP_INGRESS_SEND),
    ("ingress-control.ts", OMP_INGRESS_CONTROL),
    ("ingress-intercept.ts", OMP_INGRESS_INTERCEPT),
    ("ingress-server.ts", OMP_INGRESS_SERVER),
    ("pi-compat.ts", OMP_PI_COMPAT),
    ("pi-dialogs.ts", OMP_PI_DIALOGS),
];
/// Herdline's Gemini launcher, session hook and pane sidecar, staged under `~/.herdline/gemini/`.
pub(crate) const GEMINI_LAUNCHER: &[(&str, &[u8])] = &[
    (
        "wrapper.js",
        include_bytes!(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../host/gemini/wrapper.js"
        )),
    ),
    (
        "sidecar.js",
        include_bytes!(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../host/gemini/sidecar.js"
        )),
    ),
    (
        "hook.js",
        include_bytes!(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../host/gemini/hook.js"
        )),
    ),
];
pub(crate) const HERDR_INSTALL_GEMINI_LAUNCHER: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../host/py/herdr/install_gemini_launcher.py"
));
