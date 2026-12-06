//! The reply an OMP is writing, as its ingress endpoint pushes it
//! (host/omp/live-reply.ts) and the watch relays it: per content block by
//! its index in the message, text and thinking appended or set whole, a tool
//! call whole. Kept per pane, it answers a poll as the blocks so far, read
//! the way the session file's own message will be ([`transcript::content_blocks`]),
//! so the phone can put the finished message in its place.

use crate::transcript;
use serde_json::{Map, Value, json};

/// Blocks one message may hold here; a part beyond them is dropped.
const BLOCKS_MAX: usize = 64;
/// Bytes of a block's text kept: just past what the transcript shows, so it
/// reads as cut the same way.
const TEXT_MAX: usize = transcript::TEXT_LIMIT + 4;

#[derive(Debug, Clone, PartialEq)]
pub(super) struct Reply {
    /// The message's own timestamp, as the session file will record it.
    ts: u64,
    /// OMP's content blocks so far, `Null` where nothing came.
    content: Vec<Value>,
    ended: bool,
}

impl Reply {
    /// Applies one push to `slot`: true when it changed what a poll answers.
    /// A push for another message starts that one; `gone` (the endpoint
    /// closed) forgets the reply.
    pub(super) fn apply(slot: &mut Option<Reply>, update: &Value) -> bool {
        if update["gone"] == true {
            return slot.take().is_some();
        }
        let Some(ts) = update["ts"].as_u64() else {
            return false;
        };
        let reply = match slot {
            Some(reply) if reply.ts == ts && update["reset"] != true => reply,
            _ => slot.insert(Reply {
                ts,
                content: Vec::new(),
                ended: false,
            }),
        };
        for part in update["parts"].as_array().into_iter().flatten() {
            reply.part(part);
        }
        if update["end"] == true {
            reply.ended = true;
        }
        true
    }

    fn part(&mut self, part: &Value) {
        let Some(index) = part["i"].as_u64().and_then(|i| usize::try_from(i).ok()) else {
            return;
        };
        if index >= BLOCKS_MAX {
            return;
        }
        let block = match part["type"].as_str() {
            Some(kind @ ("text" | "thinking")) => {
                let old = self
                    .content
                    .get(index)
                    .filter(|old| old["type"] == kind)
                    .and_then(|old| old[kind].as_str());
                let text = match (part["set"].as_str(), part["add"].as_str(), old) {
                    (Some(set), _, _) => capped(String::new(), set),
                    (None, Some(add), Some(old)) => capped(old.to_owned(), add),
                    (None, Some(add), None) => capped(String::new(), add),
                    (None, None, _) => return,
                };
                let mut block = Map::new();
                block.insert("type".into(), kind.into());
                block.insert(kind.into(), text.into());
                Value::Object(block)
            }
            Some("toolCall") => json!({
                "type": "toolCall",
                "id": part["id"],
                "name": part["name"],
                "arguments": part["args"],
            }),
            _ => return,
        };
        if self.content.len() <= index {
            self.content.resize(index + 1, Value::Null);
        }
        self.content[index] = block;
    }

    /// What a poll answers: the blocks as the transcript reads a message, at revision `rev`.
    pub(super) fn answer(&self, rev: u64) -> Value {
        // Taken by reference: no copy of the text per poll.
        let blocks = transcript::content_blocks(&self.content);
        json!({"rev": rev, "ts": self.ts, "ended": self.ended, "blocks": blocks})
    }
}

/// `text` with `add` appended, kept to [`TEXT_MAX`] bytes at a character boundary.
fn capped(mut text: String, add: &str) -> String {
    let room = TEXT_MAX.saturating_sub(text.len());
    let mut end = add.len().min(room);
    while !add.is_char_boundary(end) {
        end -= 1;
    }
    text.push_str(&add[..end]);
    text
}
