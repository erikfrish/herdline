//! The agents Chat knows by name. One enum owns every per-agent fact that
//! used to live in a parallel list of strings, so a new agent is a compile
//! error wherever it still has to be handled. On the wire an agent stays its
//! lowercase name (`omp`, `opencode`, `mastracode`, ...).

use serde::{Deserialize, Serialize};

#[derive(Debug, Default, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Agent {
    #[default]
    Omp,
    Pi,
    Claude,
    Codex,
    OpenCode,
    Qwen,
    Hermes,
    Kilo,
    Grok,
    Copilot,
    MastraCode,
    Kimi,
    Gemini,
    Letta,
}

impl Agent {
    pub const ALL: [Self; 14] = [
        Self::Omp,
        Self::Pi,
        Self::Claude,
        Self::Codex,
        Self::OpenCode,
        Self::Qwen,
        Self::Hermes,
        Self::Kilo,
        Self::Grok,
        Self::Copilot,
        Self::MastraCode,
        Self::Kimi,
        Self::Gemini,
        Self::Letta,
    ];

    /// The name on the wire and the executable Herdr detects.
    pub const fn name(self) -> &'static str {
        match self {
            Self::Omp => "omp",
            Self::Pi => "pi",
            Self::Claude => "claude",
            Self::Codex => "codex",
            Self::OpenCode => "opencode",
            Self::Qwen => "qwen",
            Self::Hermes => "hermes",
            Self::Kilo => "kilo",
            Self::Grok => "grok",
            Self::Copilot => "copilot",
            Self::MastraCode => "mastracode",
            Self::Kimi => "kimi",
            Self::Gemini => "gemini",
            Self::Letta => "letta",
        }
    }

    /// The agent named exactly `name`.
    pub fn parse(name: &str) -> Option<Self> {
        Self::ALL.into_iter().find(|agent| agent.name() == name)
    }

    /// [`Self::parse`] for a name from a pane's own report, whose case is
    /// not ours.
    pub fn parse_ignore_case(name: &str) -> Option<Self> {
        Self::ALL
            .into_iter()
            .find(|agent| agent.name().eq_ignore_ascii_case(name))
    }

    /// Whether Herdr reports this agent's `agent_session`. Gemini and Letta
    /// are named by their own launcher or binding instead.
    pub const fn reports_session(self) -> bool {
        !matches!(self, Self::Gemini | Self::Letta)
    }

    /// Whether the session reference is a file path (OMP, Pi) and not an id.
    pub const fn path_ref(self) -> bool {
        matches!(self, Self::Omp | Self::Pi)
    }

    /// Whether the agent's history is read from its own store by a host
    /// script instead of a byte range of one JSONL file.
    pub const fn store_reader(self) -> bool {
        !matches!(self, Self::Omp | Self::Pi | Self::Claude | Self::Codex)
    }

    /// Whether the agent runs the Herdline Chat hook (host/omp), whose
    /// per-session endpoint carries Send, Stop and the control requests:
    /// OMP, and Pi, which OMP forked.
    pub const fn has_endpoint(self) -> bool {
        matches!(self, Self::Omp | Self::Pi)
    }

    /// Whether Stop is not a key but the agent's own control endpoint
    /// (OpenCode and Kilo are steered over their servers).
    pub const fn stops_by_endpoint(self) -> bool {
        matches!(self, Self::OpenCode | Self::Kilo)
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::Agent;

    #[test]
    fn names_round_trip_through_parse_and_serde() {
        for agent in Agent::ALL {
            assert_eq!(Agent::parse(agent.name()), Some(agent));
            let json = serde_json::to_string(&agent).unwrap();
            assert_eq!(json, format!("\"{}\"", agent.name()));
            assert_eq!(serde_json::from_str::<Agent>(&json).unwrap(), agent);
        }
        assert_eq!(Agent::parse("cursor"), None);
        assert_eq!(Agent::parse_ignore_case("OMP"), Some(Agent::Omp));
    }
}
