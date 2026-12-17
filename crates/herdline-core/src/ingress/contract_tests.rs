//! What the TypeScript extension really answers (`contracts/fixtures/ingress/`,
//! written by `bun test host/omp`) read through this module's own parsers, and
//! the shared constants held against the literals this module carries.

use super::*;
use crate::contracts;
use control::ControlOp;
use std::path::PathBuf;

const SESSION_FILE: &str = "/home/u/.omp/sessions/s1.jsonl";
const ID: &str = "0f8e7c1a-2b3d-4e5f-8a9b-0c1d2e3f4a5b";
const SIDECAR: &str = "/run/user/1000/herdline-ingress/s1-4242.json";

fn text(name: &str) -> String {
    let path = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../../contracts/fixtures/ingress")
        .join(format!("{name}.json"));
    std::fs::read_to_string(&path).unwrap_or_else(|error| panic!("{}: {error}", path.display()))
}

fn fixture(name: &str) -> Value {
    serde_json::from_str(&text(name)).unwrap()
}

fn found(name: &str) -> Discovery {
    sidecar(SIDECAR, &text(name), 4242, SESSION_FILE)
}

fn strings(value: &Value) -> Vec<&str> {
    value
        .as_array()
        .unwrap()
        .iter()
        .map(|item| item.as_str().unwrap())
        .collect()
}

#[test]
fn a_full_sidecar_is_an_endpoint_with_its_caps_and_ops() {
    let Discovery::Found(endpoint) = found("sidecar-full") else {
        panic!("not found")
    };
    assert_eq!(endpoint.session_id, "s1");
    assert_eq!(endpoint.pid, 4242);
    assert_eq!(endpoint.ops, ["abort"]);
    let wire = fixture("sidecar-full");
    assert_eq!(endpoint.caps, strings(&wire["caps"]));
    assert_eq!(endpoint.nonce, wire["nonce"].as_str().unwrap());
    // The version of the extension is additive: it neither blocks nor changes the endpoint.
    assert_eq!(wire["ext"], contracts::EXTENSION_VERSION);
    assert_eq!(wire["v"], contracts::INGRESS_WIRE_VERSION);
    assert!(text("sidecar-full").len() <= contracts::LIMITS_SIDECAR_MAX as usize);
}

#[test]
fn a_sidecar_of_an_omp_without_hooks_is_partial_with_the_missing_ones_named_and_still_stops() {
    let Discovery::Partial(endpoint, missing) = found("sidecar-basic") else {
        panic!("not partial")
    };
    assert_eq!(missing, strings(&fixture("sidecar-basic")["unsupported"]));
    assert!(endpoint.caps.iter().any(|cap| cap == "send_basic"));
    // Its own abort needs none of the missing hooks: a Stop goes there, not to a key.
    assert_eq!(endpoint.ops, ["abort"]);
}

#[test]
fn every_cap_the_extension_lists_is_one_this_side_knows() {
    let known: Vec<&str> = ["send_basic", "steer_basic"]
        .into_iter()
        .chain(contracts::WIRE_OPS_CONTROL.iter().copied())
        .collect();
    for name in ["sidecar-full", "sidecar-basic"] {
        for cap in strings(&fixture(name)["caps"]) {
            assert!(known.contains(&cap), "{name}: {cap}");
        }
    }
}

fn reply(op: Op, name: &str, dialog: Option<&str>) -> Value {
    let wire = fixture(name);
    let id = wire["id"].as_str().unwrap();
    serde_json::from_str(
        &answer_reply(op, id, dialog, &wire).unwrap_or_else(|| panic!("{name}: no reply")),
    )
    .unwrap()
}

#[test]
fn send_outcomes_and_the_state_survive_the_trip() {
    for (name, outcome) in [
        ("send-accepted", "accepted"),
        ("send-admitted", "admitted"),
        ("send-replayed", "replayed"),
        ("send-uncertain", "uncertain"),
        ("status-accepted", "accepted"),
        ("status-uncertain", "uncertain"),
    ] {
        let op = if name.starts_with("status") {
            Op::Status
        } else {
            Op::Send
        };
        let reply = reply(op, name, None);
        assert_eq!(reply["outcome"], outcome, "{name}");
        assert_eq!(reply["endpoint"], "live");
        assert_eq!(reply["id"], fixture(name)["id"], "{name}");
        // Only replies that carry a state keep one, whole.
        let wire = &fixture(name)["state"];
        if wire.is_object() {
            assert_eq!(reply["state"]["idle"], wire["idle"], "{name}");
            assert_eq!(
                reply["state"]["queued"], wire["queued"],
                "{name}: queue entries drifted"
            );
            assert_eq!(
                reply["state"]["subagents"], wire["subagents"],
                "{name}: subagents drifted"
            );
        }
    }
}

#[test]
fn a_refusal_keeps_its_reason_and_every_reason_is_one_of_the_contract() {
    for (name, reason) in [
        ("send-refused-instance", "instance_changed"),
        ("send-refused-dialog", "dialog_open"),
    ] {
        let reply = reply(Op::Send, name, None);
        assert_eq!(reply["outcome"], "refused", "{name}");
        assert_eq!(reply["reason"], reason, "{name}");
        assert!(contracts::REFUSAL_REASONS.contains(&reason));
    }
}

#[test]
fn withdraw_abort_and_dialogs_read_as_the_app_expects() {
    assert_eq!(reply(Op::Withdraw, "withdraw", None)["withdrawn"], true);
    assert_eq!(reply(Op::Abort, "abort", None)["aborted"], true);
    let dialogs = reply(Op::Dialogs, "dialogs", None);
    assert_eq!(dialogs["dialogs"], fixture("dialogs")["dialogs"]);
    let submit = reply(Op::DialogSubmit, "dialog-submit", Some("d1"));
    assert_eq!(
        (submit["dialogId"].as_str(), submit["result"].as_str()),
        (Some("d1"), Some("submitted"))
    );
}

#[test]
fn control_answers_keep_the_fields_the_app_reads() {
    for (name, op) in [
        ("commands", ControlOp::Commands),
        ("models", ControlOp::Models),
        ("context", ControlOp::Context),
        ("dialogs", ControlOp::Dialogs),
    ] {
        let wire = fixture(name);
        let mut wire = wire.as_object().unwrap().clone();
        // `dialogs` is also the hook-based op's fixture, which has no `ok`.
        wire.insert("ok".into(), Value::Bool(true));
        let reply: Value =
            serde_json::from_str(&control::answer_reply(op, &Value::Object(wire.clone()))).unwrap();
        assert_eq!(reply["ok"], true, "{name}: {reply}");
        for key in wire
            .keys()
            .filter(|key| !matches!(key.as_str(), "id" | "ok"))
        {
            assert_eq!(reply[key], wire[key], "{name}.{key}");
        }
    }
    let refused: Value = serde_json::from_str(&control::answer_reply(
        ControlOp::SetThinking,
        &fixture("control-refused"),
    ))
    .unwrap();
    assert_eq!(refused, json!({"ok": false, "reason": "bad_level"}));
}

#[test]
fn constants_equal_the_literals_in_use() {
    assert_eq!(LINE_MAX as u64, contracts::LIMITS_CLIENT_LINE_MAX);
    assert_eq!(SIDECAR_MAX as u64, contracts::LIMITS_SIDECAR_MAX);
    assert_eq!(DIR_NAME, contracts::INGRESS_DIR_NAME);
    assert_eq!(attach::IMAGE_LIMIT, contracts::LIMITS_IMAGE_BYTES);
    // The extension reads lines up to its own, larger bound.
    const { assert!(contracts::LIMITS_HOST_LINE_MAX > contracts::LIMITS_CLIENT_LINE_MAX) };
    let mimes: Vec<&str> = ["a.png", "a.jpg", "a.jpeg", "a.gif", "a.webp"]
        .into_iter()
        .map(mime)
        .collect();
    for expected in contracts::IMAGE_MIME_TYPES {
        assert!(mimes.contains(expected), "{expected}");
    }
    assert!(
        mimes
            .iter()
            .all(|mime| contracts::IMAGE_MIME_TYPES.contains(mime))
    );
}

#[test]
fn the_op_names_are_the_ones_the_app_and_the_extension_use() {
    for name in contracts::APP_OPS_INGRESS {
        serde_json::from_value::<Op>(json!(name)).unwrap_or_else(|_| panic!("ingress op {name}"));
    }
    for name in contracts::APP_OPS_CONTROL {
        serde_json::from_value::<ControlOp>(json!(name))
            .unwrap_or_else(|_| panic!("control op {name}"));
    }
    // Each wire op an app control op becomes is a capability the sidecar can list.
    let names: Vec<&str> = [
        ControlOp::Commands,
        ControlOp::Models,
        ControlOp::SetModel,
        ControlOp::SetThinking,
        ControlOp::Context,
        ControlOp::Dialogs,
        ControlOp::Answer,
        ControlOp::Cancel,
        ControlOp::RunCommand,
        ControlOp::LiveStart,
        ControlOp::LiveStop,
        ControlOp::LiveState,
        ControlOp::Rewind,
    ]
    .into_iter()
    .map(op_name)
    .collect();
    assert_eq!(names, contracts::WIRE_OPS_CONTROL);
}

fn op_name(op: ControlOp) -> &'static str {
    // The line a control request becomes names the op the extension answers.
    let request = Control {
        op,
        session: String::new(),
        boot: String::new(),
        pane: String::new(),
        instance: Identity::default(),
        id: ID.into(),
        provider: Some("p".into()),
        model: Some("m".into()),
        level: Some("low".into()),
        dialog: Some("d1".into()),
        answers: Some(json!([{"id": "q", "selected": []}])),
        name: Some("new".into()),
        args: None,
        sdp_offer: Some("v=0".into()),
        voice: None,
        token: None,
        since: None,
        entry: Some("e1".into()),
    };
    let endpoint = Endpoint {
        sidecar: SIDECAR.into(),
        socket: String::new(),
        content: String::new(),
        session_id: "s1".into(),
        session_file: SESSION_FILE.into(),
        pid: 1,
        nonce: "n".into(),
        ops: Vec::new(),
        caps: Vec::new(),
    };
    let line: Value = serde_json::from_str(&control::line(&request, &endpoint).unwrap()).unwrap();
    let wire = line["op"].as_str().unwrap().to_owned();
    contracts::WIRE_OPS_CONTROL
        .iter()
        .copied()
        .find(|name| *name == wire)
        .unwrap_or_else(|| panic!("{wire} is not a contract op"))
}

#[test]
fn the_staged_runtime_is_the_contracts_file_list() {
    let staged: Vec<&str> = crate::host_assets::OMP_RUNTIME
        .iter()
        .map(|(name, _)| *name)
        .collect();
    assert_eq!(staged, contracts::HOOK_FILES);
}
