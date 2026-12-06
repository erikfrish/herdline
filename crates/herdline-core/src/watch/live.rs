//! The reply an OMP is writing, as its ingress endpoint pushes it
//! (host/omp/live-reply.ts) and the watch relays it: per content block by
//! its index in the message, text and thinking appended or set whole, a tool
//! call whole. Kept per pane, it answers a poll as the blocks so far, read
//! the way the session file's own message will be ([`transcript::content_blocks`]),
//! so the phone can put the finished message in its place. Then the
//! message's tool calls as OMP runs them (`tools`, by call id): running, the
//! newest end of their output, done or failed with how long they took. They
//! answer with the blocks, at the same revision.

use crate::transcript;
use serde_json::{Map, Value, json};

/// Blocks one message may hold here; a part beyond them is dropped.
const BLOCKS_MAX: usize = 64;
/// Bytes of a block's text kept: just past what the transcript shows, so it
/// reads as cut the same way.
const TEXT_MAX: usize = transcript::TEXT_LIMIT + 4;
/// Tool calls one message runs here at most: as many as it has blocks.
const TOOLS_MAX: usize = BLOCKS_MAX;
/// Bytes kept of a running tool's output, its newest end: the endpoint's 8 Ki
/// characters as UTF-8 at most (host/omp/live-reply.ts `OUT_CHARS`).
const OUT_MAX: usize = 8 * 1024 * 3;
/// Bytes of a tool call id kept at all: OMP's are short.
const ID_MAX: usize = 256;

#[derive(Debug, Clone, PartialEq)]
pub(super) struct Reply {
    /// The message's own timestamp, as the session file will record it.
    ts: u64,
    /// OMP's content blocks so far, `Null` where nothing came.
    content: Vec<Value>,
    ended: bool,
    /// The tool calls run so far, in the order they started.
    tools: Vec<Tool>,
}

/// One tool call as OMP runs it.
#[derive(Debug, Clone, PartialEq)]
struct Tool {
    id: String,
    state: &'static str,
    out: String,
    ms: Option<u64>,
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
                tools: Vec::new(),
            }),
        };
        for part in update["parts"].as_array().into_iter().flatten() {
            reply.part(part);
        }
        for tool in update["tools"].as_array().into_iter().flatten() {
            reply.tool(tool);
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

    /// One tool call's new state, whole: it replaces what the call had.
    fn tool(&mut self, tool: &Value) {
        let Some(id) = tool["id"]
            .as_str()
            .filter(|id| !id.is_empty() && id.len() <= ID_MAX)
        else {
            return;
        };
        let state = match tool["state"].as_str() {
            Some("running") => "running",
            Some("done") => "done",
            Some("error") => "error",
            _ => return,
        };
        let out = tail(tool["out"].as_str().unwrap_or_default(), OUT_MAX).to_owned();
        let ms = tool["ms"].as_u64();
        if let Some(known) = self.tools.iter_mut().find(|known| known.id == id) {
            known.state = state;
            known.out = out;
            known.ms = ms;
        } else if self.tools.len() < TOOLS_MAX {
            self.tools.push(Tool {
                id: id.to_owned(),
                state,
                out,
                ms,
            });
        }
    }

    /// What a poll answers: the blocks as the transcript reads a message, and
    /// the tool calls it runs, at revision `rev`.
    pub(super) fn answer(&self, rev: u64) -> Value {
        // Taken by reference: no copy of the text per poll.
        let blocks = transcript::content_blocks(&self.content);
        let mut answer = json!({"rev": rev, "ts": self.ts, "ended": self.ended, "blocks": blocks});
        if !self.tools.is_empty() {
            let tools: Vec<Value> = self
                .tools
                .iter()
                .map(|tool| {
                    let mut one = json!({"id": tool.id, "state": tool.state, "out": tool.out});
                    if let Some(ms) = tool.ms {
                        one["ms"] = ms.into();
                    }
                    one
                })
                .collect();
            answer["tools"] = tools.into();
        }
        answer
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

/// The last `max` bytes of `text` at most, starting at a character boundary.
fn tail(text: &str, max: usize) -> &str {
    let mut from = text.len().saturating_sub(max);
    while !text.is_char_boundary(from) {
        from += 1;
    }
    &text[from..]
}

#[cfg(test)]
mod tests {
    #![allow(clippy::unwrap_used)]

    use super::*;

    #[test]
    fn tool_calls_run_with_their_message_each_replaced_whole_and_kept_to_their_caps() {
        let mut slot = None;
        let call = json!({"i": 0, "type": "toolCall", "id": "c1", "name": "bash", "args": {"command": "seq 3"}});
        Reply::apply(
            &mut slot,
            &json!({"ts": 5, "reset": true, "parts": [call], "end": true}),
        );
        // Started after the message ended: the reply keeps its blocks and its end.
        assert!(Reply::apply(
            &mut slot,
            &json!({"ts": 5, "tools": [{"id": "c1", "state": "running", "out": ""}]})
        ));
        assert!(Reply::apply(
            &mut slot,
            &json!({"ts": 5, "tools": [{"id": "c1", "state": "running", "out": "line 1\nline 2"}]})
        ));
        let answer = slot.as_ref().unwrap().answer(3);
        assert_eq!(answer["ended"], true);
        assert_eq!(answer["blocks"][0]["call_id"], "c1");
        assert_eq!(
            answer["tools"],
            json!([{"id": "c1", "state": "running", "out": "line 1\nline 2"}])
        );
        // Its end takes the same entry; another call joins after it; a bad one is no call.
        Reply::apply(
            &mut slot,
            &json!({"ts": 5, "tools": [
                {"id": "c1", "state": "error", "out": "boom", "ms": 1200},
                {"id": "c2", "state": "running", "out": ""},
                {"id": "c3", "state": "paused", "out": ""},
                {"id": "", "state": "running"},
            ]}),
        );
        let answer = slot.as_ref().unwrap().answer(4);
        assert_eq!(
            answer["tools"],
            json!([
                {"id": "c1", "state": "error", "out": "boom", "ms": 1200},
                {"id": "c2", "state": "running", "out": ""},
            ])
        );
        // Output past its cap keeps its newest end, cut at a character.
        let long = format!("x{}", "é".repeat(OUT_MAX));
        Reply::apply(
            &mut slot,
            &json!({"ts": 5, "tools": [{"id": "c2", "state": "running", "out": long}]}),
        );
        let answer = slot.as_ref().unwrap().answer(5);
        let out = answer["tools"][1]["out"].as_str().unwrap();
        assert!(out.len() <= OUT_MAX && out.len() >= OUT_MAX - 1);
        assert!(out.chars().all(|c| c == 'é'));
        // No more calls than a message has blocks.
        let many: Vec<Value> = (0..TOOLS_MAX + 5)
            .map(|i| json!({"id": format!("m{i}"), "state": "running", "out": ""}))
            .collect();
        Reply::apply(&mut slot, &json!({"ts": 5, "tools": many}));
        assert_eq!(
            slot.as_ref().unwrap().answer(6)["tools"]
                .as_array()
                .unwrap()
                .len(),
            TOOLS_MAX
        );
        // The next message starts with none.
        Reply::apply(&mut slot, &json!({"ts": 6, "parts": []}));
        assert!(slot.as_ref().unwrap().answer(7).get("tools").is_none());
    }
}
