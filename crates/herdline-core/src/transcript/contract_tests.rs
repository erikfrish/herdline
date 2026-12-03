//! Golden transcript answers, shared with the Kotlin app: each reply this
//! core serializes for a read is written to `contracts/fixtures/transcript/`,
//! and `TranscriptContractTest` parses the same files. A renamed or dropped
//! field fails one side or the other. `UPDATE_FIXTURES=1 cargo test` rewrites them.

use super::*;
use crate::agent::Agent;
use omp_probe::Unbound;
use std::path::PathBuf;

fn golden(name: &str, answer: &Answer) {
    let path = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../../contracts/fixtures/transcript")
        .join(format!("{name}.json"));
    let text = format!("{}\n", serde_json::to_string_pretty(answer).unwrap());
    if std::env::var_os("UPDATE_FIXTURES").is_some_and(|value| value == "1") {
        std::fs::create_dir_all(path.parent().unwrap()).unwrap();
        std::fs::write(&path, text).unwrap();
        return;
    }
    let found = std::fs::read_to_string(&path)
        .unwrap_or_else(|error| panic!("{}: {error}", path.display()));
    assert_eq!(
        found, text,
        "{name}: run with UPDATE_FIXTURES=1 and review the diff"
    );
}

fn identity() -> Identity {
    Identity {
        pane_id: "w1:p1".into(),
        terminal_id: "term_1".into(),
        pid: Some(4242),
        path: "/home/u/.omp/agent/sessions/-work/s.jsonl".into(),
        start: Some(918_273),
        ..Identity::default()
    }
}

fn message(offset: u64, end: u64, role: &str, blocks: Vec<Block>) -> Entry {
    Entry {
        id: Some(format!("e{offset}")),
        parent_id: offset.checked_sub(100).map(|parent| format!("e{parent}")),
        offset,
        end,
        kind: Kind::Message,
        role: Some(role.into()),
        blocks,
        timestamp: Some(1_764_720_000_000 + offset),
        usage: None,
        stop_reason: None,
        steer: None,
        subagent_ends: Vec::new(),
        model: None,
        provider: None,
    }
}

fn page() -> Answer {
    let mut user = message(
        0,
        100,
        "user",
        vec![Block::Text {
            text: "fix the parser".into(),
            truncated: false,
        }],
    );
    user.steer = Some(Steer::Steering);
    let mut assistant = message(
        100,
        400,
        "assistant",
        vec![
            Block::Thinking {
                text: "look at the lexer first".into(),
                truncated: false,
            },
            Block::Text {
                text: "Reading it now.".into(),
                truncated: true,
            },
            Block::ToolCall {
                call_id: "call-1".into(),
                name: "bash".into(),
                args: "{\"command\":\"cargo test\"}".into(),
                intent: Some("Running the tests".into()),
                truncated: false,
            },
            Block::Image(Image {
                part: 3,
                source: Source::Inline { bytes: 2048 },
            }),
            Block::Marker {
                marker: Marker::StoppedByYou,
                text: String::new(),
                truncated: false,
            },
        ],
    );
    assistant.usage = Some(Usage {
        input: 1200,
        output: 340,
        total_tokens: 1540,
        cost: Some(0.0123),
        cache_read: Some(800),
        cache_write: Some(64),
        duration_ms: Some(5400),
        ttft_ms: Some(420),
    });
    assistant.stop_reason = Some("toolUse".into());
    assistant.model = Some("opus".into());
    assistant.provider = Some("anthropic".into());
    let mut result = message(
        400,
        700,
        "toolResult",
        vec![
            Block::ToolResult {
                call_id: "call-1".into(),
                name: "task".into(),
                text: "3 passed".into(),
                is_error: false,
                images: vec![
                    Image {
                        part: 0,
                        source: Source::Blob {
                            hash: "a".repeat(64),
                        },
                    },
                    Image {
                        part: 1,
                        source: Source::Unreadable,
                    },
                ],
                truncated: false,
                exit_code: Some(0),
                answers: vec![FormAnswer {
                    name: "scope".into(),
                    question: "Which scope?".into(),
                    answer: "Core".into(),
                    options: vec![
                        FormAnswerOption {
                            label: "Core".into(),
                            selected: true,
                        },
                        FormAnswerOption {
                            label: "UI".into(),
                            selected: false,
                        },
                    ],
                }],
                timed_out: false,
                subagents: vec![subagents::Subagent {
                    id: "Parser".into(),
                    agent: "Parser".into(),
                    agent_type: Some("scout".into()),
                    status: "running",
                    task: Some("read the lexer".into()),
                    stage: Some("reading".into()),
                    output: Some("so far".into()),
                    error: None,
                    duration_ms: Some(1500),
                    requests: Some(3),
                    exit_code: None,
                }],
            },
            Block::Marker {
                marker: Marker::ToDo,
                text: "ship it".into(),
                truncated: false,
            },
        ],
    );
    result.subagent_ends = vec![subagents::Completion {
        id: "Parser".into(),
        status: "completed",
        duration_ms: Some(2600),
    }];
    let compaction = Entry {
        kind: Kind::Compaction,
        role: None,
        blocks: Vec::new(),
        ..message(700, 800, "", Vec::new())
    };
    Answer::Page(Box::new(Response {
        identity: identity(),
        status: "working".into(),
        reset: true,
        size: 800,
        start: 0,
        end: 800,
        has_older: false,
        entries: vec![user, assistant, result, compaction],
        todos: Some(vec![todos::Phase {
            name: "Parser".into(),
            tasks: vec![
                todos::Task {
                    content: "lex".into(),
                    status: "completed",
                },
                todos::Task {
                    content: "parse".into(),
                    status: "in_progress",
                },
            ],
        }]),
        context: None,
    }))
}

#[test]
fn golden_pages_and_refusals() {
    golden("page", &page());
    golden(
        "pending",
        &Answer::Pending {
            pending: Pending { agent: Agent::Omp },
        },
    );
    golden(
        "refused-unsupported-format",
        &Answer::Refused {
            refused: Refused::UnsupportedFormat {
                format: "managed_session_journal",
            },
        },
    );
    golden(
        "refused-outside-home",
        &Answer::Refused {
            refused: Refused::OutsideHome,
        },
    );
    golden(
        "refused-unsupported-version",
        &Answer::Refused {
            refused: Refused::UnsupportedVersion {
                agent: Agent::Codex,
                found: Some(3),
                supported: 2,
            },
        },
    );
    golden(
        "refused-unbound",
        &Answer::Refused {
            refused: Refused::Unbound {
                reason: Unbound::LeaseNotHeld,
            },
        },
    );
    golden(
        "detached-refused",
        &Answer::Detached {
            detached: Detached::Refused {
                reason: Unbound::NoOmp,
            },
        },
    );
    golden(
        "detached-rebound",
        &Answer::Detached {
            detached: Detached::Rebound,
        },
    );
}
