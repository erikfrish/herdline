/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
use thiserror::Error;

#[derive(Debug, Error)]
pub enum Error {
    // keep-sorted start
    /// `hop` is the rejecting host's place in the route.
    #[error("{host} rejected the sign-in")]
    AuthRejected { hop: usize, host: String },
    /// A backend's own refusal: a short machine `kind` (such as
    /// `t3code_not_running`) and a sentence for the log.
    #[error("{1}")]
    Backend(String, String),
    #[error("the host's reply could not be read")]
    BadReply,
    #[error("connection setup was cancelled")]
    Cancelled,
    #[error(transparent)]
    Client(#[from] herdr_client::Error),
    #[error("the command on the host did not finish in time")]
    CommandTimeout,
    /// The caller's own input was refused before anything ran.
    #[error("invalid request: {0}")]
    InvalidRequest(&'static str),
    #[error("{0} is not an ARGB colour")]
    Colour(String),
    #[error("herdr-core answered: {kind}: {message}")]
    CoreError { kind: String, message: String },
    #[error("herdr-core speaks protocol generation {0}, this app speaks 1")]
    CoreGeneration(u64),
    #[error("herdr-core lacks the method {0}")]
    CoreLacks(String),
    #[error("herdr-core is not installed on the host")]
    CoreMissing,
    #[error("herdr-core broke its protocol: {0}")]
    CoreProtocol(&'static str),
    #[error("the route has no hosts")]
    EmptyRoute,
    #[error("a transcript entry is larger than chat can load")]
    EntryTooLarge,
    #[error(transparent)]
    Ghostty(#[from] libghostty_vt::error::Error),
    #[error("Herdr's command-line tool was not found on the host")]
    HerdrNotFound,
    #[error(transparent)]
    Io(#[from] std::io::Error),
    #[error(transparent)]
    Jni(#[from] jni::errors::Error),
    #[error(transparent)]
    Json(#[from] serde_json::Error),
    #[error("jump host {jump} could not reach {target}: {source}")]
    Jump {
        jump: String,
        target: String,
        source: Box<russh::Error>,
    },
    #[error(transparent)]
    Key(#[from] russh::keys::ssh_key::Error),
    #[error("the key is protected by a passphrase")]
    KeyEncrypted,
    #[error("no such session")]
    NoSession,
    #[error("the pane is not an agent with a session Herdline can read")]
    NoTranscript,
    #[error("not connected to a daemon yet")]
    NotReady,
    #[error("the pane is gone")]
    PaneGone,
    #[error("system random source failed: {0}")]
    Random(getrandom::Error),
    /// The host at `hop` asks for more than the key or password: a
    /// verification code, or another keyboard-interactive question.
    #[error("{host} asks for a second factor")]
    SecondFactor { hop: usize, host: String },
    #[error(transparent)]
    Ssh(#[from] russh::Error),
    #[error("SSH closed before the bridge started")]
    SshClosed,
    #[error(transparent)]
    SshKey(#[from] russh::keys::Error),
    #[error("OpenCode is not installed on the host")]
    OpenCodeMissing,
    #[error("no OpenCode server runs on the host")]
    OpenCodeNotRunning,
    #[error("Tern is not installed on the host")]
    TernMissing,
    #[error("no Tern session daemon runs on the host")]
    TernNotRunning,
    #[error("Tern answered something this app cannot read: {0}")]
    TernProtocol(String),
    #[error("timed out connecting")]
    Timeout,
    /// A read that ended in an answer Chat says in words, not in a failure.
    #[error(transparent)]
    Transcript(#[from] crate::transcript::Stop),
    #[error("the session file is outside OMP's session folder")]
    TranscriptUnconfined,
    #[error("unknown endpoint method `{0}`")]
    UnknownMethod(String),
    #[error("host key {fingerprint} of {host} is not trusted")]
    UntrustedHostKey {
        hop: usize,
        host: String,
        fingerprint: String,
        changed: bool,
    },
    // keep-sorted end
}

pub type Result<T> = std::result::Result<T, Error>;
