//! A TSP surface document: the node tree a program builds with frame ops, a
//! port of the omp-native mod's `doc.js` (applyOp, mergeProps, snapshot) so
//! this phone holds the same tree as the host and the desktop view.

use serde_json::{Map, Value};
use std::collections::{HashMap, HashSet};

/// Kinds whose `text` prop the `text` op may set.
const TEXT_KINDS: [&str; 9] = [
    "text", "md", "code", "ansi", "math", "editor", "input", "shimmer", "el",
];

#[derive(Debug, Clone)]
struct Node {
    k: String,
    p: Map<String, Value>,
    c: Vec<String>,
    parent: Option<String>,
}

#[derive(Debug, Clone)]
pub struct Doc {
    root: String,
    nodes: HashMap<String, Node>,
    pub focus: Option<String>,
    pub suspended: bool,
}

type Op = Result<(), String>;

impl Doc {
    pub fn new(id: &str) -> Self {
        let root = Node {
            k: "col".to_owned(),
            p: Map::new(),
            c: Vec::new(),
            parent: None,
        };
        Self {
            root: id.to_owned(),
            nodes: HashMap::from([(id.to_owned(), root)]),
            focus: None,
            suspended: false,
        }
    }

    /// Rebuilds from a surface's `doc` snapshot `{root, focus, suspended}`.
    /// Nodes the snapshot gets wrong are skipped, as `fromSnapshot` throws
    /// per subtree only in the host's own, well-formed output.
    pub fn from_snapshot(id: &str, snap: &Value) -> Self {
        let mut doc = Self::new(id);
        if let Some(children) = snap["root"]["c"].as_array() {
            for wire in children {
                let root = doc.root.clone();
                if let Ok(node) = doc.build(wire, &root) {
                    doc.insert(&root, &node, None);
                }
            }
        }
        doc.focus = snap["focus"].as_str().map(str::to_owned);
        doc.suspended = snap["suspended"].as_bool().unwrap_or(false);
        doc
    }

    #[cfg(test)]
    pub fn contains(&self, id: &str) -> bool {
        self.nodes.contains_key(id)
    }

    /// Applies a frame's ops in order; a rejected op leaves the rest to apply.
    pub fn apply_ops(&mut self, ops: &Value) {
        if let Some(ops) = ops.as_array() {
            for op in ops {
                if let Err(message) = self.apply_op(op) {
                    tracing::debug!(message, "tsp op rejected");
                }
            }
        }
    }

    fn apply_op(&mut self, op: &Value) -> Op {
        let op = op.as_array().ok_or("op is not an array")?;
        let arg = |i: usize| op.get(i).unwrap_or(&Value::Null);
        match arg(0).as_str().unwrap_or_default() {
            "add" => {
                let (id, parent_id) = (str_arg(arg(1)), str_arg(arg(2)));
                let wire = arg(4);
                if wire["id"].as_str() != Some(&id) {
                    return Err(format!("add: id {id} differs from its node"));
                }
                self.need(&parent_id)?;
                let node = self.build(wire, &parent_id)?;
                self.insert(&parent_id, &node, arg(3).as_str());
                Ok(())
            }
            "set" => {
                let id = str_arg(arg(1));
                self.need(&id)?;
                if let (Some(node), Some(patch)) = (self.nodes.get_mut(&id), arg(2).as_object()) {
                    merge_props(&mut node.p, patch);
                }
                Ok(())
            }
            "text" => {
                let id = str_arg(arg(1));
                let node = self.need_mut(&id)?;
                if !TEXT_KINDS.contains(&node.k.as_str()) {
                    return Err(format!("text: {id} is a {}", node.k));
                }
                let text = js_string(arg(3));
                let text = if arg(2).as_str() == Some("append") {
                    let mut current = node.p.get("text").map(js_string).unwrap_or_default();
                    current.push_str(&text);
                    current
                } else {
                    text
                };
                node.p.insert("text".to_owned(), Value::String(text));
                Ok(())
            }
            "splice" => {
                let id = str_arg(arg(1));
                let node = self.need_mut(&id)?;
                let current: Vec<u16> = node
                    .p
                    .get("text")
                    .map(js_string)
                    .unwrap_or_default()
                    .encode_utf16()
                    .collect();
                let (at, del) = (index(arg(2)), index(arg(3)));
                let (Some(at), Some(del)) = (at, del) else {
                    return Err("splice: bad index".to_owned());
                };
                if at + del > current.len() {
                    return Err(format!("splice: {at}+{del} outside {}", current.len()));
                }
                let mut next: Vec<u16> = current[..at].to_vec();
                next.extend(js_string(arg(4)).encode_utf16());
                next.extend_from_slice(&current[at + del..]);
                node.p.insert(
                    "text".to_owned(),
                    Value::String(String::from_utf16_lossy(&next)),
                );
                Ok(())
            }
            "move" => {
                let (id, parent_id) = (str_arg(arg(1)), str_arg(arg(2)));
                self.need(&id)?;
                self.need(&parent_id)?;
                if id == self.root {
                    return Err("move: the root stays".to_owned());
                }
                let mut up = Some(parent_id.clone());
                while let Some(at) = up {
                    if at == id {
                        return Err("move: into its own subtree".to_owned());
                    }
                    up = self.nodes.get(&at).and_then(|node| node.parent.clone());
                }
                let before = arg(3).as_str();
                if before == Some(&id) {
                    return Err("move: before itself".to_owned());
                }
                self.detach(&id);
                self.insert(&parent_id, &id, before);
                Ok(())
            }
            "del" => {
                let id = str_arg(arg(1));
                self.need(&id)?;
                if id == self.root {
                    return Err("del: the root stays".to_owned());
                }
                self.detach(&id);
                self.unindex(&id);
                Ok(())
            }
            "focus" => {
                self.focus = arg(1).as_str().map(str::to_owned);
                Ok(())
            }
            // Scroll hints for a desktop view: only the ids must exist.
            "reveal" | "scroll" => self.need(&str_arg(arg(1))),
            "settle" => Ok(()),
            "suspend" => {
                self.suspended = true;
                Ok(())
            }
            "resume" => {
                self.suspended = false;
                Ok(())
            }
            other => Err(format!("unknown op {other}")),
        }
    }

    fn need(&self, id: &str) -> Op {
        self.nodes
            .contains_key(id)
            .then_some(())
            .ok_or_else(|| format!("unknown id {id}"))
    }

    fn need_mut(&mut self, id: &str) -> Result<&mut Node, String> {
        self.nodes
            .get_mut(id)
            .ok_or_else(|| format!("unknown id {id}"))
    }

    /// Indexes a wire subtree under `parent`, not yet linked into its
    /// children; nothing is indexed when any node of it is bad.
    fn build(&mut self, wire: &Value, parent: &str) -> Result<String, String> {
        let mut fresh = Vec::new();
        let mut seen = HashSet::new();
        let id = self.make(wire, parent, &mut fresh, &mut seen)?;
        self.nodes.extend(fresh);
        Ok(id)
    }

    fn make(
        &self,
        wire: &Value,
        parent: &str,
        fresh: &mut Vec<(String, Node)>,
        seen: &mut HashSet<String>,
    ) -> Result<String, String> {
        let id = wire["id"]
            .as_str()
            .filter(|id| !id.is_empty())
            .ok_or("node without id")?;
        let k = wire["k"]
            .as_str()
            .ok_or_else(|| format!("node {id} without kind"))?;
        if self.nodes.contains_key(id) || !seen.insert(id.to_owned()) {
            return Err(format!("duplicate id {id}"));
        }
        let mut node = Node {
            k: k.to_owned(),
            p: Map::new(),
            c: Vec::new(),
            parent: Some(parent.to_owned()),
        };
        if let Some(patch) = wire["p"].as_object() {
            merge_props(&mut node.p, patch);
        }
        let at = fresh.len();
        fresh.push((id.to_owned(), node));
        if let Some(children) = wire["c"].as_array() {
            for child in children {
                let child = self.make(child, id, fresh, seen)?;
                fresh[at].1.c.push(child);
            }
        }
        Ok(id.to_owned())
    }

    /// Links `id` into `parent` before `before`; an unknown `before` appends.
    fn insert(&mut self, parent: &str, id: &str, before: Option<&str>) {
        if let Some(node) = self.nodes.get_mut(id) {
            node.parent = Some(parent.to_owned());
        }
        if let Some(parent) = self.nodes.get_mut(parent) {
            let at = before
                .and_then(|before| parent.c.iter().position(|c| c == before))
                .unwrap_or(parent.c.len());
            parent.c.insert(at, id.to_owned());
        }
    }

    fn detach(&mut self, id: &str) {
        let Some(parent) = self.nodes.get_mut(id).and_then(|node| node.parent.take()) else {
            return;
        };
        if let Some(parent) = self.nodes.get_mut(&parent) {
            parent.c.retain(|c| c != id);
        }
    }

    fn unindex(&mut self, id: &str) {
        if self.focus.as_deref() == Some(id) {
            self.focus = None;
        }
        if let Some(node) = self.nodes.remove(id) {
            for child in node.c {
                self.unindex(&child);
            }
        }
    }

    /// The subtree at `id` in wire form `{id, k, p?, c?}`.
    pub fn wire(&self, id: &str) -> Option<Value> {
        let node = self.nodes.get(id)?;
        let mut wire = Map::new();
        wire.insert("id".to_owned(), Value::String(id.to_owned()));
        wire.insert("k".to_owned(), Value::String(node.k.clone()));
        if !node.p.is_empty() {
            wire.insert("p".to_owned(), Value::Object(node.p.clone()));
        }
        if !node.c.is_empty() {
            let children = node.c.iter().filter_map(|c| self.wire(c)).collect();
            wire.insert("c".to_owned(), Value::Array(children));
        }
        Some(Value::Object(wire))
    }

    /// Ids of the outermost nodes below `id` (not `id` itself) whose role starts
    /// with `prefix`, in document order.
    pub fn with_role_below(&self, id: &str, prefix: &str) -> Vec<String> {
        let mut found = Vec::new();
        let mut stack: Vec<&String> = self.children(id).iter().rev().collect();
        while let Some(at) = stack.pop() {
            if self.role(at).is_some_and(|role| role.starts_with(prefix)) {
                found.push(at.clone());
            } else {
                stack.extend(self.children(at).iter().rev());
            }
        }
        found
    }

    /// The node's `role` prop.
    pub fn role(&self, id: &str) -> Option<&str> {
        self.nodes.get(id)?.p.get("role")?.as_str()
    }

    /// A prop of the node.
    pub fn prop(&self, id: &str, key: &str) -> Option<&Value> {
        self.nodes.get(id)?.p.get(key)
    }

    /// The `key` props of the nodes at and below `id`, in document order.
    pub fn props_below(&self, id: &str, key: &str) -> Vec<&Value> {
        let mut found = Vec::new();
        let mut stack = vec![id];
        while let Some(at) = stack.pop() {
            if let Some(node) = self.nodes.get(at) {
                found.extend(node.p.get(key));
                stack.extend(node.c.iter().rev().map(String::as_str));
            }
        }
        found
    }

    /// The root's children's ids.
    pub fn children(&self, id: &str) -> &[String] {
        self.nodes.get(id).map_or(&[], |node| &node.c)
    }

    /// Whether the subtree at `id` holds a node for which `found` is true.
    pub fn any(&self, id: &str, found: &impl Fn(&str, &Map<String, Value>) -> bool) -> bool {
        self.nodes.get(id).is_some_and(|node| {
            found(&node.k, &node.p) || node.c.iter().any(|c| self.any(c, found))
        })
    }
}

/// Shallow prop merge: each key replaces the prop whole, `null` deletes it.
/// A picker's `itemsAdd` / `itemsDel` patch its `items` by id instead of
/// staying as props.
pub fn merge_props(p: &mut Map<String, Value>, patch: &Map<String, Value>) {
    for (key, value) in patch {
        if key == "itemsAdd" || key == "itemsDel" {
            continue;
        }
        if value.is_null() {
            p.remove(key);
        } else {
            p.insert(key.clone(), value.clone());
        }
    }
    let (add, del) = (patch.get("itemsAdd"), patch.get("itemsDel"));
    if !add.is_some_and(Value::is_array) && !del.is_some_and(Value::is_array) {
        return;
    }
    let mut items = match p.get("items") {
        Some(Value::Array(items)) => items.clone(),
        _ => Vec::new(),
    };
    let key = |item: &Value| item.get("id").map(Value::to_string).unwrap_or_default();
    let mut at: HashMap<String, usize> = items
        .iter()
        .enumerate()
        .map(|(i, item)| (key(item), i))
        .collect();
    for item in add.and_then(Value::as_array).into_iter().flatten() {
        match at.get(&key(item)) {
            Some(&i) => items[i] = item.clone(),
            None => {
                at.insert(key(item), items.len());
                items.push(item.clone());
            }
        }
    }
    let gone: HashSet<String> = del
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
        .map(Value::to_string)
        .collect();
    if !gone.is_empty() {
        items.retain(|item| {
            !gone.contains(&item.get("id").map(Value::to_string).unwrap_or_default())
        });
    }
    p.insert("items".to_owned(), Value::Array(items));
}

fn str_arg(value: &Value) -> String {
    value
        .as_str()
        .map(str::to_owned)
        .unwrap_or_else(|| value.to_string())
}

/// JS `String(value ?? "")`.
fn js_string(value: &Value) -> String {
    match value {
        Value::Null => String::new(),
        Value::String(text) => text.clone(),
        other => other.to_string(),
    }
}

fn index(value: &Value) -> Option<usize> {
    value.as_u64().and_then(|n| usize::try_from(n).ok())
}
