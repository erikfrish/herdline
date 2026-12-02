use super::*;
use serde_json::json;

fn document() -> Value {
    json!({"spaces": [{"id": "sp1", "tabs": [{"id": "tb1", "root": {"id": "tb1", "type": "row", "children": [
        {"id": "p1", "type": "block", "content": {"terminal": "t1"}},
        {"id": "p2", "type": "block", "content": {"mod": "omp-native", "props": {"id": "s-9"}}},
    ]}}]}]})
}

fn records(live: bool) -> HashMap<String, Value> {
    HashMap::from([(
        "t9".to_owned(),
        json!({"state": if live { "live" } else { "gone" }, "labels": {"omp-native": "s-9"}}),
    )])
}

#[test]
fn panes_terminals_and_native_sessions_come_from_the_document() {
    let mut index = DocIndex::default();
    index.rebuild(&document());
    assert_eq!(index.terminal_of.get("p1").map(String::as_str), Some("t1"));
    assert_eq!(index.pane_of.get("t1").map(String::as_str), Some("p1"));
    assert_eq!(index.native_of.get("s-9").map(String::as_str), Some("p2"));
    assert!(!index.terminal_of.contains_key("p2"));
}

#[test]
fn a_live_labelled_terminal_hosts_its_native_block_and_stops_when_it_leaves() {
    let mut index = DocIndex::default();
    index.rebuild(&document());
    index.pair_hosts(&records(true));
    assert_eq!(index.host_of.get("p2").map(String::as_str), Some("t9"));
    assert_eq!(index.pane_of.get("t9").map(String::as_str), Some("p2"));
    index.pair_hosts(&records(false));
    assert!(index.host_of.is_empty());
    assert!(!index.pane_of.contains_key("t9"));
}
