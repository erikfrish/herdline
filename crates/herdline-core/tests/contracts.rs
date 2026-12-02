#![allow(clippy::unwrap_used)]
//! `contracts/constants.json` against the generated `herdline_core::contracts`
//! and the literals the public API still carries.

use herdline_core::{attach, contracts, herdr_core::identity};
use serde_json::{Value, json};

fn constants() -> Value {
    let path = concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../contracts/constants.json"
    );
    serde_json::from_str(&std::fs::read_to_string(path).unwrap()).unwrap()
}

fn list(value: &Value) -> Vec<&str> {
    value
        .as_array()
        .unwrap()
        .iter()
        .map(|item| item.as_str().unwrap())
        .collect()
}

#[test]
fn the_generated_module_is_the_json() {
    let json = constants();
    assert_eq!(json["extension"]["version"], contracts::EXTENSION_VERSION);
    assert_eq!(
        json["limits"]["client_line_max"],
        contracts::LIMITS_CLIENT_LINE_MAX
    );
    assert_eq!(
        json["limits"]["host_line_max"],
        contracts::LIMITS_HOST_LINE_MAX
    );
    assert_eq!(json["limits"]["image_bytes"], contracts::LIMITS_IMAGE_BYTES);
    assert_eq!(
        json["limits"]["commands_max"],
        contracts::LIMITS_COMMANDS_MAX
    );
    assert_eq!(json["limits"]["models_max"], contracts::LIMITS_MODELS_MAX);
    assert_eq!(json["limits"]["sidecar_max"], contracts::LIMITS_SIDECAR_MAX);
    assert_eq!(json["ingress"]["dir_name"], contracts::INGRESS_DIR_NAME);
    assert_eq!(
        json["ingress"]["custom_type"],
        contracts::INGRESS_CUSTOM_TYPE
    );
    assert_eq!(
        json["ingress"]["wire_version"],
        contracts::INGRESS_WIRE_VERSION
    );
    assert_eq!(list(&json["image_mime_types"]), contracts::IMAGE_MIME_TYPES);
    assert_eq!(list(&json["hook_files"]), contracts::HOOK_FILES);
    assert_eq!(
        list(&json["hook_entry_points"]),
        contracts::HOOK_ENTRY_POINTS
    );
    assert_eq!(list(&json["label_keys"]), contracts::LABEL_KEYS);
    assert_eq!(list(&json["refusal_reasons"]), contracts::REFUSAL_REASONS);
    assert_eq!(
        list(&json["wire_ops"]["control"]),
        contracts::WIRE_OPS_CONTROL
    );
    assert_eq!(list(&json["wire_ops"]["full"]), contracts::WIRE_OPS_FULL);
    assert_eq!(list(&json["wire_ops"]["basic"]), contracts::WIRE_OPS_BASIC);
    assert_eq!(
        list(&json["app_ops"]["ingress"]),
        contracts::APP_OPS_INGRESS
    );
    assert_eq!(
        list(&json["app_ops"]["control"]),
        contracts::APP_OPS_CONTROL
    );
}

#[test]
fn the_attachment_cap_is_the_contracts() {
    assert_eq!(attach::IMAGE_LIMIT, contracts::LIMITS_IMAGE_BYTES);
}

#[test]
fn the_labels_the_hook_sets_are_the_ones_the_identity_reads() {
    // All five keys, as the hook publishes them, name the instance; dropping any one of the four it requires does not.
    let [agent, file, id, pid, _parent] = [0, 1, 2, 3, 4].map(|at| contracts::LABEL_KEYS[at]);
    let labels = |skip: Option<&str>| {
        let all = [
            (agent, "omp"),
            (file, "/home/u/.omp/agent/sessions/x/a.jsonl"),
            (id, "abc-1"),
            (pid, "4242"),
        ];
        let map: serde_json::Map<String, Value> = all
            .into_iter()
            .filter(|(key, _)| Some(*key) != skip)
            .map(|(key, value)| (key.to_owned(), json!(value)))
            .collect();
        json!({"address": "t7", "state": "live", "foreground": {"pid": 4242, "name": "omp"}, "labels": map})
    };
    assert!(identity::of(&labels(None), "p1").is_ok());
    for key in [agent, file, id, pid] {
        assert!(identity::of(&labels(Some(key)), "p1").is_err(), "{key}");
    }
}
