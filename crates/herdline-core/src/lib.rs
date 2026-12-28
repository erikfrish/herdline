/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
//! Herdline's Android core. The Kotlin app owns the screens and gestures;
//! this library owns everything below them: SSH to the host, Herdr's
//! remote bridge and protocol (through herdr-client), and the libghostty-vt
//! terminal that turns daemon surfaces into frames the app draws.

pub(crate) mod agent;
mod agent_chat;
pub mod attach;
mod backend;
mod chat;
mod clipboard;
pub(crate) mod composer;
pub mod config;
pub mod contracts;
mod control;
mod delivery;
mod error;
mod herdr_config;
pub mod herdr_core;
pub mod herdr_setup;
pub mod hex;
mod hold;
mod host_assets;
pub(crate) mod host_backends;
mod ingress;
pub mod input;
pub mod keys;
mod launchers;
pub mod opencode;
pub mod orca;
pub(crate) mod render;
mod reply;
pub mod run;
mod screen;
pub(crate) mod scroll;
pub mod server_start;
pub mod session;
mod shown;
pub mod ssh;
pub mod ssh_config;
pub(crate) mod steer;
pub mod t3code;
pub mod tern;
pub mod theme;
pub(crate) mod transcript;
mod util;
pub(crate) mod view;
pub(crate) mod visible;
pub(crate) mod vt;
pub(crate) mod watch;

pub use error::{Error, Result};
pub use screen::Screen;
