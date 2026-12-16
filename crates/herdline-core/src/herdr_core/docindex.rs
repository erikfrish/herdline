//! What the pump looks up in herdr-app's document: which pane shows which
//! terminal, which pane an omp-native session is, and which live terminal
//! hosts it. Pure data rebuilt from the document and the terminal records,
//! so it needs no link to be tested.

use super::doc;
use serde_json::Value;
use std::collections::HashMap;

#[derive(Debug, Default)]
pub(super) struct DocIndex {
    /// The pane each terminal shows, from the document; an omp-native host
    /// terminal maps to the mod block that shows its OMP.
    pub pane_of: HashMap<String, String>,
    pub terminal_of: HashMap<String, String>,
    /// omp-native blocks by session id, from the document.
    pub native_of: HashMap<String, String>,
    /// The host terminal of each omp-native block: read for Chat, never
    /// attached, drawn or typed into (it is not in `terminal_of`).
    pub host_of: HashMap<String, String>,
}

impl DocIndex {
    /// Rebuild the pane and session maps from `document`; the host map is
    /// cleared and waits for [`Self::pair_hosts`].
    pub(super) fn rebuild(&mut self, document: &Value) {
        self.pane_of.clear();
        self.terminal_of.clear();
        self.native_of.clear();
        for space in doc::space_list(document) {
            for tab in doc::tabs(space) {
                let Some(root) = tab.get("root") else {
                    continue;
                };
                for block in doc::blocks(root) {
                    if let doc::Content::Terminal(terminal) = doc::content(block) {
                        let pane = doc::id(block).to_owned();
                        self.pane_of
                            .entry(terminal.to_owned())
                            .or_insert_with(|| pane.clone());
                        self.terminal_of.insert(pane, terminal.to_owned());
                    } else if let Some(session) = doc::native_session(block) {
                        self.native_of
                            .insert(session.to_owned(), doc::id(block).to_owned());
                    }
                }
            }
        }
        self.host_of.clear();
    }

    /// Pair each omp-native block with the live terminal labelled with its
    /// session, as records and the document change. The host terminal is the
    /// block's, also where herdr-app placed it as a pane of its own (it
    /// adopts a host labelled into a tab): the phone shows only the block.
    pub(super) fn pair_hosts(&mut self, records: &HashMap<String, Value>) {
        let hosts: HashMap<String, String> = records
            .iter()
            .filter(|(address, record)| {
                record["state"] == "live" && !super::identity::remote(address)
            })
            .filter_map(|(address, record)| {
                let pane = self
                    .native_of
                    .get(record["labels"]["omp-native"].as_str()?)?;
                Some((pane.clone(), address.clone()))
            })
            .collect();
        for terminal in self.host_of.values() {
            if !hosts.values().any(|now| now == terminal) {
                self.pane_of.remove(terminal);
            }
        }
        for (pane, terminal) in &hosts {
            self.pane_of.insert(terminal.clone(), pane.clone());
        }
        self.host_of = hosts;
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests;
