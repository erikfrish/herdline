//! Questions a host asks that only the person can answer (a verification
//! code, a hardware token's passcode): sent to the UI, answered or cancelled
//! from it. Answers are passed on to the host and never stored or logged.

use super::SETUP_TIMEOUT;
use crate::util::lock;
use std::{
    future::Future,
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};
use tokio::sync::oneshot;

/// How long the person has to answer before the sign-in is given up.
const ANSWER_TIMEOUT: Duration = Duration::from_secs(120);

/// One line a host asks, and whether the answer is shown as typed.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Question {
    pub prompt: String,
    pub echo: bool,
}

/// A keyboard-interactive round the app cannot answer itself.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AuthPrompt {
    pub hop: usize,
    pub host: String,
    pub name: String,
    pub instructions: String,
    pub prompts: Vec<Question>,
}

/// The answers, one per question; `None` when the person cancelled.
pub type Reply = Option<Vec<String>>;

/// Where the UI's answer to the pending prompt goes.
#[derive(Debug, Default, Clone)]
pub struct PromptSlot(Arc<Mutex<Option<oneshot::Sender<Reply>>>>);

impl PromptSlot {
    /// Answer the pending prompt (`None` cancels it); nothing pending is fine.
    pub fn answer(&self, reply: Reply) {
        if let Some(sender) = lock(&self.0).take() {
            let _ = sender.send(reply);
        }
    }
}

/// When setting up a link gives up: moved out while a prompt waits.
#[derive(Debug)]
pub(super) struct Deadline(Mutex<Instant>);

impl Deadline {
    pub(super) fn new() -> Self {
        Self(Mutex::new(Instant::now() + SETUP_TIMEOUT))
    }

    pub(super) fn reset(&self) {
        *lock(&self.0) = Instant::now() + SETUP_TIMEOUT;
    }

    pub(super) fn passed(&self) -> bool {
        Instant::now() >= *lock(&self.0)
    }

    /// `fut`'s output, or `None` once the deadline passed.
    pub(super) async fn bound<T>(&self, fut: impl Future<Output = T>) -> Option<T> {
        tokio::pin!(fut);
        loop {
            let at = tokio::time::Instant::from_std(*lock(&self.0));
            tokio::select! {
                out = &mut fut => return Some(out),
                () = tokio::time::sleep_until(at) => {
                    if self.passed() {
                        return None;
                    }
                }
            }
        }
    }
}

/// Asks the person a host's questions through the UI.
#[derive(Clone)]
pub struct Prompter {
    slot: PromptSlot,
    show: Arc<dyn Fn(AuthPrompt) + Send + Sync>,
    pub(super) deadline: Arc<Deadline>,
}

impl Prompter {
    /// `show` puts a prompt on screen; its answer comes through `slot`.
    pub fn new(slot: PromptSlot, show: impl Fn(AuthPrompt) + Send + Sync + 'static) -> Self {
        Self {
            slot,
            show: Arc::new(show),
            deadline: Arc::new(Deadline::new()),
        }
    }

    /// Show `prompt` and wait for the answer; `None` when cancelled or not
    /// answered in time. Sign-in setup does not time out meanwhile.
    pub(super) async fn ask(&self, prompt: AuthPrompt) -> Reply {
        let (sender, receiver) = oneshot::channel();
        *lock(&self.slot.0) = Some(sender);
        *lock(&self.deadline.0) = Instant::now() + ANSWER_TIMEOUT + SETUP_TIMEOUT;
        (self.show)(prompt);
        let reply = tokio::time::timeout(ANSWER_TIMEOUT, receiver)
            .await
            .ok()
            .and_then(Result::ok)
            .flatten();
        self.deadline.reset();
        reply
    }
}
