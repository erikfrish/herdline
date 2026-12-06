/**
 * The reply OMP is writing, live: its `message_update` events carry the assistant message so far,
 * which reaches the session file only once it is complete. Herdline's watch subscribes on the
 * endpoint (`op: "live"`) and relays what this pushes to Chat (crates/herdline-core/src/watch.rs).
 *
 * Coalesced: at most one push per {@link LIVE_MS}, the first at once. Each push says only what
 * changed since the one before, per content block by its index in the message: text and thinking
 * as an append (`add`), or whole (`set`) when the block is new or was rewritten; a tool call as
 * its name and arguments, strings cut to {@link ARG_CHARS}. A new subscriber first gets the whole
 * of what was pushed (`reset`). The message's own `timestamp` names it, as the session file will.
 *
 * Then OMP runs the message's tool calls: its `tool_execution_*` events go with the same pushes,
 * per call by its id (`tools`): running from its start, the tail of its output so far (the last
 * {@link OUT_CHARS}, read only when a push goes), and at its end done or failed with how long it
 * took. Each push carries only the calls that changed, each whole.
 */

/** The shortest time between two pushes. */
export const LIVE_MS = 60;
/** Characters of text one push adds at most; the rest goes with the next. */
export const PUSH_CHARS = 16 * 1024;
/** Characters of a block's text pushed at all: past Herdline's own cap (64 KiB) nothing more shows. */
export const BLOCK_CHARS = 64 * 1024 + 1;
/** Characters kept of each string among a tool call's arguments. */
export const ARG_CHARS = 8 * 1024;
/** Characters kept of a running tool's output: its newest end. */
export const OUT_CHARS = 8 * 1024;
/** Tool calls one message tracks at most: Herdline draws no more blocks of a message. */
export const TOOLS_MAX = 64;

export type LivePart =
	| { i: number; type: "text" | "thinking"; add?: string; set?: string }
	| { i: number; type: "toolCall"; id: string; name: string; args: unknown };

/** One tool call as OMP runs it: its state, the tail of its output, and once ended its duration. */
export interface LiveTool {
	id: string;
	state: "running" | "done" | "error";
	out: string;
	ms?: number;
}

/** One push: the message by its timestamp, what changed, and whether it is complete. */
export interface LiveUpdate {
	ts: number;
	reset?: true;
	parts?: LivePart[];
	tools?: LiveTool[];
	end?: true;
}

/** What a tool call holds between pushes: its state, its output not yet read, what went last. */
interface Running {
	state: LiveTool["state"];
	started: number;
	ms?: number;
	/** OMP's newest (partial) result, read at the next push. */
	result: unknown;
	out: string;
	/** The JSON of the last push of it; undefined until one went. */
	json?: string;
	dirty: boolean;
}

interface Message {
	role?: unknown;
	timestamp?: unknown;
	content?: unknown;
}

type Sent = { kind: "text" | "thinking"; text: string } | { kind: "toolCall"; json: string; part: LivePart } | undefined;

export class LiveReply {
	readonly #push: (update: LiveUpdate) => void;
	readonly #ms: number;
	/** The newest partial message, read at the next push. */
	#message: Message | undefined;
	/** The message the subscribers hold, and what they hold of it. */
	#ts: number | undefined;
	#sent: Sent[] = [];
	#ended = false;
	/** The message's tool calls as OMP runs them, by call id. */
	readonly #tools = new Map<string, Running>();
	#timer: NodeJS.Timeout | undefined;
	#last = 0;

	constructor(push: (update: LiveUpdate) => void, ms = LIVE_MS) {
		this.#push = push;
		this.#ms = ms;
	}

	/** A `message_update`: cheap, only remembered; the push follows within {@link LIVE_MS}. */
	update(message: Message): void {
		if (message.role !== "assistant" || typeof message.timestamp !== "number") return;
		this.#message = message;
		this.#schedule();
	}

	/** An assistant `message_end`: what is left goes now, then that it is complete. */
	end(message: Message): void {
		if (message.role !== "assistant" || typeof message.timestamp !== "number") return;
		this.#cancel();
		this.#message = message;
		this.flush();
		this.#message = undefined;
		this.#ended = true;
		this.#push({ ts: message.timestamp, end: true });
	}

	/** A `tool_execution_start`: the call runs from now. Only for the message the subscribers hold. */
	toolStarted(id: unknown): void {
		this.#tool(id);
		this.#schedule();
	}

	/** A `tool_execution_update`: cheap, only remembered; its output is read at the next push. */
	toolUpdated(id: unknown, partial: unknown): void {
		const tool = this.#tool(id);
		if (tool?.state !== "running") return;
		tool.result = partial;
		tool.dirty = true;
		this.#schedule();
	}

	/** A `tool_execution_end`: done or failed, after how long, with the output it ended on. */
	toolEnded(id: unknown, result: unknown, isError: unknown): void {
		const tool = this.#tool(id);
		if (tool?.state !== "running") return;
		tool.state = isError === true ? "error" : "done";
		tool.ms = Date.now() - tool.started;
		tool.result = result;
		tool.dirty = true;
		this.#schedule();
	}

	/** The call [id] names, started now when it is new; none without a message, a usable id or room. */
	#tool(id: unknown): Running | undefined {
		if (this.#ts === undefined || typeof id !== "string" || id === "" || id.length > 256) return undefined;
		const known = this.#tools.get(id);
		if (known || this.#tools.size >= TOOLS_MAX) return known;
		const tool: Running = { state: "running", started: Date.now(), result: undefined, out: "", dirty: true };
		this.#tools.set(id, tool);
		return tool;
	}

	/** Everything pushed so far as one update, for a new subscriber; none before the first push. */
	snapshot(): LiveUpdate | undefined {
		if (this.#ts === undefined) return undefined;
		const parts: LivePart[] = [];
		this.#sent.forEach((sent, i) => {
			if (sent?.kind === "toolCall") parts.push(sent.part);
			else if (sent) parts.push({ i, type: sent.kind, set: sent.text });
		});
		const tools = [...this.#tools.values()].flatMap(tool => (tool.json === undefined ? [] : [JSON.parse(tool.json) as LiveTool]));
		return {
			ts: this.#ts,
			reset: true,
			parts,
			...(tools.length > 0 ? { tools } : {}),
			...(this.#ended ? { end: true as const } : {}),
		};
	}

	/** Forgets everything: another session, or none. */
	clear(): void {
		this.#cancel();
		this.#message = undefined;
		this.#ts = undefined;
		this.#sent = [];
		this.#ended = false;
		this.#tools.clear();
	}

	/** Pushes what changed since the last push. */
	flush(): void {
		this.#last = Date.now();
		const message = this.#message;
		const parts: LivePart[] = [];
		let reset = false;
		let more = false;
		if (message && typeof message.timestamp === "number") {
			reset = message.timestamp !== this.#ts;
			if (reset) {
				this.#ts = message.timestamp;
				this.#sent = [];
				this.#ended = false;
				this.#tools.clear();
			}
			more = this.#parts(message, parts);
		}
		const ts = this.#ts;
		if (ts === undefined) return;
		const tools = this.#changedTools();
		if (reset || parts.length > 0 || tools.length > 0) {
			this.#push({
				ts,
				...(reset ? { reset: true as const } : {}),
				...(reset || parts.length > 0 ? { parts } : {}),
				...(tools.length > 0 ? { tools } : {}),
			});
		}
		if (more) this.#schedule();
	}

	/** Into [parts], what changed of [message]'s blocks; true when text is left for the next push. */
	#parts(message: Message, parts: LivePart[]): boolean {
		let room = PUSH_CHARS;
		let more = false;
		const content = Array.isArray(message.content) ? message.content : [];
		content.forEach((block: { [key: string]: unknown }, i) => {
			const type = block?.type;
			if (type === "text" || type === "thinking") {
				const whole = block[type];
				if (typeof whole !== "string") return;
				const text = whole.length > BLOCK_CHARS ? cut(whole, BLOCK_CHARS) : whole;
				const sent = this.#sent[i];
				const appends = sent?.kind === type && text.startsWith(sent.text);
				const from = appends ? sent.text.length : 0;
				if (appends && from === text.length) return;
				if (room <= 0) {
					more = true;
					return;
				}
				const upTo = from + room < text.length ? from + cut(text.slice(from), room).length : text.length;
				const chunk = text.slice(from, upTo);
				if (upTo < text.length) more = true;
				room -= chunk.length;
				parts.push(appends ? { i, type, add: chunk } : { i, type, set: chunk });
				this.#sent[i] = { kind: type, text: text.slice(0, upTo) };
			} else if (type === "toolCall") {
				const part: LivePart = { i, type, id: String(block.id ?? ""), name: String(block.name ?? ""), args: capped(block.arguments, 0) };
				const json = JSON.stringify(part);
				const sent = this.#sent[i];
				if (sent?.kind === "toolCall" && sent.json === json) return;
				parts.push(part);
				this.#sent[i] = { kind: "toolCall", json, part };
			}
		});
		return more;
	}

	/** The tool calls that changed since the last push, each whole; their output read only now. */
	#changedTools(): LiveTool[] {
		const tools: LiveTool[] = [];
		for (const [id, tool] of this.#tools) {
			if (!tool.dirty) continue;
			tool.dirty = false;
			if (tool.result !== undefined) {
				tool.out = outputTail(tool.result);
				tool.result = undefined;
			}
			const live: LiveTool = { id, state: tool.state, out: tool.out, ...(tool.ms !== undefined ? { ms: tool.ms } : {}) };
			const json = JSON.stringify(live);
			if (json === tool.json) continue;
			tool.json = json;
			tools.push(live);
		}
		return tools;
	}

	#schedule(): void {
		if (this.#timer) return;
		const wait = Math.max(0, this.#last + this.#ms - Date.now());
		this.#timer = setTimeout(() => {
			this.#timer = undefined;
			this.flush();
		}, wait);
	}

	#cancel(): void {
		clearTimeout(this.#timer);
		this.#timer = undefined;
	}
}

/** At most [max] UTF-16 units of [text], never ending on half a surrogate pair. */
function cut(text: string, max: number): string {
	if (text.length <= max) return text;
	const code = text.charCodeAt(max - 1);
	return text.slice(0, code >= 0xd800 && code <= 0xdbff ? max - 1 : max);
}

/** A tool result's text, as OMP's `content` holds it: its last {@link OUT_CHARS}, terminal escapes left out. */
function outputTail(result: unknown): string {
	const content = (result as { content?: unknown } | null)?.content;
	if (!Array.isArray(content)) return "";
	// From the end, only as much as the tail needs (and some for escapes): a long result is never joined whole.
	const want = OUT_CHARS * 2;
	const pieces: string[] = [];
	let length = 0;
	for (let i = content.length - 1; i >= 0 && length < want; i--) {
		const text = (content[i] as { type?: unknown; text?: unknown } | null)?.text;
		if ((content[i] as { type?: unknown } | null)?.type !== "text" || typeof text !== "string") continue;
		const piece = text.length > want ? text.slice(-want) : text;
		pieces.unshift(piece);
		length += piece.length + 1;
	}
	const text = pieces.join("\n").replace(ANSI, "");
	if (text.length <= OUT_CHARS) return text;
	const from = text.length - OUT_CHARS;
	const code = text.charCodeAt(from);
	// Never starting on the second half of a surrogate pair.
	return text.slice(code >= 0xdc00 && code <= 0xdfff ? from + 1 : from);
}

/** A terminal's CSI and OSC sequences, which a phone draws as noise. */
const ANSI = /\x1b\[[0-?]*[ -/]*[@-~]|\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)/g;

/** [value] with every string cut to {@link ARG_CHARS}; deep structures end at a few levels. */
function capped(value: unknown, depth: number): unknown {
	if (typeof value === "string") return cut(value, ARG_CHARS);
	if (value === null || typeof value !== "object") return value;
	if (depth >= 6) return Array.isArray(value) ? [] : {};
	if (Array.isArray(value)) return value.slice(0, 64).map(item => capped(item, depth + 1));
	const out: { [key: string]: unknown } = {};
	for (const [key, item] of Object.entries(value).slice(0, 64)) out[key] = capped(item, depth + 1);
	return out;
}
