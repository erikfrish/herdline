//! The bounded queue from the UI threads to a backend's pump, and the latch
//! that keeps typed input whole across a full queue: once one input is
//! refused, every later one is refused too until the queue holds nothing from
//! before the refusal, so what the user typed reaches the pane as a prefix,
//! never with a hole in the middle.

use super::COMMAND_CAPACITY;
use crate::{Error, Result};
use crossbeam_channel::{Receiver, Sender, TrySendError, bounded};
use std::sync::atomic::{AtomicBool, Ordering};

/// The refusal of a command the pump has no room for.
pub(crate) fn queue_full() -> Error {
    Error::CoreError {
        kind: "busy".to_owned(),
        message: "queue_full".to_owned(),
    }
}

/// Set by an input refused on a full queue; open again once that queue drained.
#[derive(Debug, Default)]
pub(crate) struct Latch(AtomicBool);

impl Latch {
    /// Whether input may be queued now: always, unless an earlier one was
    /// refused and `drained` says the queue still holds input from before it.
    pub(crate) fn open(&self, drained: impl FnOnce() -> bool) -> bool {
        if !self.0.load(Ordering::Acquire) {
            return true;
        }
        if !drained() {
            return false;
        }
        self.0.store(false, Ordering::Release);
        true
    }

    /// An input found the queue full.
    pub(crate) fn refused(&self) {
        self.0.store(true, Ordering::Release);
    }
}

/// The UI threads' end of a pump's command queue.
pub(crate) struct Queue<C> {
    sender: Sender<C>,
    latch: Latch,
}

impl<C> Queue<C> {
    /// A queue of [`COMMAND_CAPACITY`] commands, and the pump's end of it.
    pub(crate) fn new() -> (Self, Receiver<C>) {
        let (sender, receiver) = bounded(COMMAND_CAPACITY);
        (
            Self {
                sender,
                latch: Latch::default(),
            },
            receiver,
        )
    }

    /// Queue `command`, refused with [`queue_full`] when there is no room
    /// and [`Error::NotReady`] once the pump is gone.
    pub(crate) fn send(&self, command: C) -> Result<()> {
        match self.sender.try_send(command) {
            Ok(()) => Ok(()),
            Err(TrySendError::Full(_)) => Err(queue_full()),
            Err(TrySendError::Disconnected(_)) => Err(Error::NotReady),
        }
    }

    /// Queue `command` if there is room; whether it was queued.
    pub(crate) fn offer(&self, command: C) -> bool {
        self.sender.try_send(command).is_ok()
    }

    /// Queue typed input behind the [`Latch`].
    pub(crate) fn input(&self, command: C) -> Result<()> {
        if !self.latch.open(|| self.sender.is_empty()) {
            return Err(queue_full());
        }
        match self.sender.try_send(command) {
            Ok(()) => Ok(()),
            Err(TrySendError::Full(_)) => {
                self.latch.refused();
                Err(queue_full())
            }
            Err(TrySendError::Disconnected(_)) => Err(Error::NotReady),
        }
    }
}

#[cfg(test)]
mod tests {
    #![allow(clippy::unwrap_used)]
    use super::*;

    #[test]
    fn input_refused_on_a_full_queue_stays_refused_until_the_pump_drained_it() {
        let (queue, pump) = Queue::new();
        let said: Vec<bool> = (0..100).map(|i| queue.input(i).is_ok()).collect();
        let accepted = said.iter().take_while(|ok| **ok).count();
        assert_eq!(accepted, COMMAND_CAPACITY);
        assert!(said[accepted..].iter().all(|ok| !ok), "{said:?}");
        // One taken: a slot is free, but input there would land past the gap.
        let mut taken = vec![pump.try_recv().unwrap()];
        assert!(queue.input(1000).is_err());
        // Other commands are not input: they go where there is room.
        assert!(queue.offer(2000));
        taken.extend(pump.try_iter());
        assert_eq!(taken.pop(), Some(2000));
        assert_eq!(taken, (0..accepted).collect::<Vec<_>>());
        assert!(queue.input(3000).is_ok());
        assert_eq!(pump.try_iter().collect::<Vec<_>>(), [3000]);
    }

    #[test]
    fn input_to_a_pump_that_is_gone_is_not_ready_and_latches_nothing() {
        let (queue, pump) = Queue::new();
        drop(pump);
        assert!(matches!(queue.input(1), Err(Error::NotReady)));
        assert!(matches!(queue.send(1), Err(Error::NotReady)));
    }
}
