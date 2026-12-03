//! The replies Kotlin reads for a delivery, an ingress call and a stop, as
//! typed values serialized once. The field names and reason codes are the
//! contract with the app, so they live here and nowhere else.

use crate::composer::Refusal;
use serde::Serialize;
use serde_json::Value;

/// How a delivery or send ended before any agent endpoint spoke.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(tag = "outcome", rename_all = "snake_case")]
pub(crate) enum Delivery<'a> {
    Refused {
        reason: Refusal,
    },
    /// The input may have reached the pane and nothing confirmed it.
    Uncertain {
        reason: Refusal,
    },
    Queued {
        receipt: &'a str,
    },
    Staged {
        receipt: &'a str,
    },
}

/// What the agent's own endpoint answered when it is not live.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(tag = "endpoint", rename_all = "snake_case")]
pub(crate) enum NoEndpoint<'a> {
    Absent,
    Unusable { reason: &'a str },
    Unsupported { missing: Vec<&'a str> },
}

/// How a stop ended, by the route that pressed the key.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(tag = "outcome", rename_all = "snake_case")]
pub(crate) enum Stop {
    Refused {
        reason: crate::control::pty::Refusal,
    },
    Uncertain {
        reason: Refusal,
    },
    Stopped {
        key: crate::control::pty::Key,
    },
}

#[derive(Serialize)]
struct PtyStop {
    route: &'static str,
    #[serde(flatten)]
    stop: Stop,
}

impl Stop {
    pub(crate) fn json(self) -> String {
        to_json(&PtyStop {
            route: "pty",
            stop: self,
        })
    }
}

macro_rules! rendered {
    ($($type:ty),*) => {$(
        impl $type {
            pub(crate) fn json(&self) -> String {
                to_json(self)
            }

            pub(crate) fn value(&self) -> Value {
                serde_json::to_value(self).unwrap_or(Value::Null)
            }
        }
    )*};
}

rendered!(Delivery<'_>, NoEndpoint<'_>);

fn to_json<T: Serialize>(reply: &T) -> String {
    serde_json::to_string(reply).unwrap_or_else(|_| "{}".to_owned())
}

/// A send that no agent saw, refused for `reason`: a delivery's own code, or
/// another stage's (an upload's) in the same shape.
pub(crate) fn refused(reason: impl Serialize) -> String {
    #[derive(Serialize)]
    struct Refused<R> {
        outcome: &'static str,
        reason: R,
    }
    to_json(&Refused {
        outcome: "refused",
        reason,
    })
}
