/**
 * The ingress wire: names, limits and shapes shared by every part of the
 * endpoint. The values come from contracts/constants.json (staged beside
 * these files as `herdline-constants.json`), the one source Rust and Kotlin
 * are generated and tested against.
 */
import { createHash } from "node:crypto";
import type { ExtensionAPI, ExtensionContext } from "@oh-my-pi/pi-coding-agent";
import type { DialogAnswer } from "./herdline-dialogs";
import type { ChildSnapshot } from "./live-subagents";
import constants from "./herdline-constants.json" with { type: "json" };

export const CUSTOM_TYPE = constants.ingress.custom_type;
export const DIR_NAME = constants.ingress.dir_name;
export const WIRE_VERSION = constants.ingress.wire_version;
/** This copy of the extension; the newest loaded copy in a process holds the roles and is named in the sidecar as `ext`. */
export const EXTENSION_VERSION = constants.extension.version;
/** Herdline's own request lines stay under 256 KiB; this only bounds a broken client. */
export const LINE_MAX = constants.limits.host_line_max;
/** Herdline's staging cap for one image (crates/herdline-core/src/attach.rs IMAGE_LIMIT). */
export const IMAGE_LIMIT = constants.limits.image_bytes;
/** Most slash commands and models one answer carries. */
export const COMMANDS_MAX = constants.limits.commands_max;
export const MODELS_MAX = constants.limits.models_max;
export const IMAGE_TYPES: ReadonlySet<string> = new Set(constants.image_mime_types);
export const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
export const TOKEN = /^[A-Za-z0-9_-]{1,128}$/;

/** Read and control requests that need no Send hook, each gated by the capability of the same name. */
export type ControlOp =
	| "commands"
	| "models"
	| "set_model"
	| "set_thinking"
	| "context"
	// The `ask` dialogs of a plain TUI omp: listed and answered through the re-registered `ask` tool.
	| "ask_dialogs"
	| "ask_answer"
	// Closes one of them as Esc does.
	| "ask_cancel"
	// A slash command of the list, run by OMP's own dispatcher (ingress-control.ts).
	| "run_command"
	// Native Live voice: the phone carries the audio, OMP the Codex signaling (ingress-control.ts).
	| "live_start"
	| "live_stop"
	| "live_state"
	// Rewind to just before a user entry via OMP's navigateTree (ingress-control.ts).
	| "rewind";
export const CONTROL_OPS = constants.wire_ops.control as readonly ControlOp[];
/** Sending through `pi.sendUserMessage` alone, for an OMP without the queue and dialog hooks. */
export type Cap = ControlOp | "send_basic" | "steer_basic";

export type Outcome = "accepted" | "admitted" | "replayed" | "refused" | "uncertain";
export type Reason =
	| "instance_changed"
	| "dialog_open"
	| "collab"
	| "collab_state_unknown"
	| "too_large"
	| "unsupported_type"
	| "empty"
	| "dropped"
	| "agent_working"
	| "agent_idle"
	| "unsupported";
export const REASONS = constants.refusal_reasons as readonly Reason[];
export type Stored = "pending" | "accepted" | "admitted" | "refused";

/** One durable record of a request, as appended under {@link CUSTOM_TYPE}. */
export interface RequestRecord {
	id: string;
	digest: string;
	outcome: Stored;
	reason?: Reason;
	at: number;
}

export interface Queued {
	requestId: string | null;
	text: string;
	queue: "steering" | "followUp";
}

export interface JobSnapshot {
	id: string;
	type: string;
	status: string;
	label: string;
	intent?: string;
	caption?: string;
	startTime: number;
	endTime?: number;
}

export interface State {
	idle: boolean;
	queued: Queued[];
	subagents: ChildSnapshot[];
	jobs?: JobSnapshot[];
}

export type Content = Parameters<ExtensionAPI["sendUserMessage"]>[0];
export type Line = { [key: string]: unknown };
export type QueueEntry = { text: string; requestId?: string };

export interface IngressOptions {
	/** The agent's `XDG_RUNTIME_DIR`; without one no endpoint is published. */
	runtimeDir: string | undefined;
	/** Herdline's staging root; images are read only from below it. */
	stagingRoot: string;
	pid: number;
	/** How long a resolved queued send may take to show in the queue. */
	observeMs?: number;
	/** How long an idle send may take to reach `message_end`: under Herdline's 20 s socket idle. */
	admitMs?: number;
	/** Whether this copy still holds the ingress role; a newer copy in the process takes it over. */
	owns?: () => boolean;
	/** Presses a key into the terminal OMP reads (a command's Enter); stdin itself by default. */
	press?: (data: string) => void;
	/** How long a pressed command may take to show as submitted. */
	commandMs?: number;
}

/** The session this endpoint serves and how Herdline names it. */
export interface Published {
	ctx: ExtensionContext;
	sessionId: string;
	sessionFile: string;
	nonce: string;
	sidecar: string;
	socket?: string;
	/** The control requests this OMP can answer, as the sidecar lists them. */
	caps: Cap[];
	/** The extra wire ops this endpoint answers, as the sidecar lists them. */
	ops: string[];
}

export function queued(entry: QueueEntry, queue: "steering" | "followUp"): Queued {
	return { requestId: entry.requestId ?? null, text: entry.text, queue };
}

export function isRecord(value: unknown): value is Line {
	return typeof value === "object" && value !== null && !Array.isArray(value);
}

export function digestOf(text: string, attachments: unknown): string {
	return createHash("sha256")
		.update(JSON.stringify({ text, attachments: attachments ?? [] }))
		.digest("hex");
}

export function isDropped(error: unknown): boolean {
	return error instanceof Error && error.name === "PromptDroppedError";
}

/** The text of a user message's content, as `sendUserMessage` joins it. */
export function messageText(content: unknown): string {
	if (typeof content === "string") return content;
	if (!Array.isArray(content)) return "";
	return content
		.flatMap(part => (isRecord(part) && part.type === "text" && typeof part.text === "string" ? [part.text] : []))
		.join("\n");
}

/** [value] as answers when each has an id and string choices, with `other` and `note` strings if present. */
export function parseAnswers(value: unknown): DialogAnswer[] | undefined {
	if (!Array.isArray(value) || value.length === 0) return undefined;
	const answers: DialogAnswer[] = [];
	for (const item of value) {
		if (!isRecord(item) || typeof item.id !== "string" || !Array.isArray(item.selected)) return undefined;
		if (!item.selected.every((label): label is string => typeof label === "string")) return undefined;
		if (item.other !== undefined && typeof item.other !== "string") return undefined;
		if (item.note !== undefined && typeof item.note !== "string") return undefined;
		answers.push({
			id: item.id,
			selected: item.selected,
			...(item.other === undefined ? {} : { other: item.other }),
			...(item.note ? { note: item.note } : {}),
		});
	}
	return answers;
}

/**
 * [value]'s answer in the shape OMP's own dialog returns, when it is the one item `{answer}` (no `id`): how
 * Herdline answers a dialog listed with its OMP snapshot (a form's `{data}`, an approval's `{approval}`).
 */
export function nativeAnswer(value: unknown): { answer: unknown } | undefined {
	if (!Array.isArray(value) || value.length !== 1) return undefined;
	const [item] = value;
	return isRecord(item) && "answer" in item && !("id" in item) ? { answer: item.answer } : undefined;
}

/**
 * The public hooks the endpoint needs, missing from [ctx]'s OMP: the queue
 * and dialog-depth hooks of Slice O, the dialog snapshot and submit and the
 * session flush of O2. Collab is not among them: `ctx.isCollabSession()`
 * (O2) is asked per request, and a request is refused while it is missing
 * ({@link collabRefusal}).
 */
export function missingHooks(ctx: ExtensionContext): string[] {
	const missing: string[] = [];
	if (typeof ctx.getQueuedMessages !== "function") missing.push("getQueuedMessages");
	if (typeof ctx.withdrawQueuedMessage !== "function") missing.push("withdrawQueuedMessage");
	if (typeof ctx.ui?.hasOpenDialog !== "function") missing.push("hasOpenDialog");
	if (typeof ctx.ui?.getOpenDialogs !== "function") missing.push("getOpenDialogs");
	if (typeof ctx.ui?.submitDialog !== "function") missing.push("submitDialog");
	if (typeof ctx.sessionManager.flush !== "function") missing.push("flush");
	return missing;
}

/** The control requests [pi] and [ctx] can answer: a public call this OMP lacks leaves its request out. */
export function controlCaps(pi: ExtensionAPI, ctx: ExtensionContext): Cap[] {
	const caps: Cap[] = [];
	if (typeof pi.sendUserMessage === "function" && typeof ctx.isIdle === "function") caps.push("send_basic", "steer_basic");
	const models = typeof ctx.models?.list === "function" && typeof ctx.models?.current === "function";
	if (typeof pi.getCommands === "function") caps.push("commands");
	if (models) caps.push("models");
	if (models && typeof pi.setModel === "function") caps.push("set_model");
	if (typeof pi.setThinkingLevel === "function" && typeof pi.getThinkingLevel === "function") caps.push("set_thinking");
	if (typeof ctx.getContextUsage === "function") caps.push("context");
	if (typeof (ctx as { startLive?: unknown }).startLive === "function") caps.push("live_start", "live_stop", "live_state");
	return caps;
}

/**
 * Why a send must not go into [ctx]'s session because of collab, or
 * undefined when OMP says it is not shared. Only a plain `false` lets it
 * go: a hook this OMP lacks, a throw (`CollabStateUnknown`) or any other
 * answer leaves the state unknown, and the request is refused.
 */
export function collabRefusal(ctx: ExtensionContext): Reason | undefined {
	if (!("isCollabSession" in ctx) || typeof ctx.isCollabSession !== "function") return "collab_state_unknown";
	let shared: unknown;
	try {
		shared = ctx.isCollabSession();
	} catch {
		return "collab_state_unknown";
	}
	if (shared === false) return undefined;
	return shared === true ? "collab" : "collab_state_unknown";
}

/** The exact session, path and nonce [published] was published for, still [current]. */
export function sameInstance(current: Published | undefined, published: Published, given: unknown, pid: number): boolean {
	const instance = given as Line | undefined;
	const ctx = published.ctx;
	return (
		current === published &&
		typeof instance === "object" &&
		instance !== null &&
		instance.sessionId === published.sessionId &&
		instance.sessionFile === published.sessionFile &&
		instance.pid === pid &&
		instance.nonce === published.nonce &&
		ctx.sessionManager.getSessionId() === published.sessionId &&
		ctx.sessionManager.getSessionFile() === published.sessionFile
	);
}
