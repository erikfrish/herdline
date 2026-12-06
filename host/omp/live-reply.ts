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
 */

/** The shortest time between two pushes. */
export const LIVE_MS = 60;
/** Characters of text one push adds at most; the rest goes with the next. */
export const PUSH_CHARS = 16 * 1024;
/** Characters of a block's text pushed at all: past Herdline's own cap (64 KiB) nothing more shows. */
export const BLOCK_CHARS = 64 * 1024 + 1;
/** Characters kept of each string among a tool call's arguments. */
export const ARG_CHARS = 8 * 1024;

export type LivePart =
	| { i: number; type: "text" | "thinking"; add?: string; set?: string }
	| { i: number; type: "toolCall"; id: string; name: string; args: unknown };

/** One push: the message by its timestamp, what changed, and whether it is complete. */
export interface LiveUpdate {
	ts: number;
	reset?: true;
	parts?: LivePart[];
	end?: true;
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

	/** Everything pushed so far as one update, for a new subscriber; none before the first push. */
	snapshot(): LiveUpdate | undefined {
		if (this.#ts === undefined) return undefined;
		const parts: LivePart[] = [];
		this.#sent.forEach((sent, i) => {
			if (sent?.kind === "toolCall") parts.push(sent.part);
			else if (sent) parts.push({ i, type: sent.kind, set: sent.text });
		});
		return { ts: this.#ts, reset: true, parts, ...(this.#ended ? { end: true as const } : {}) };
	}

	/** Forgets everything: another session, or none. */
	clear(): void {
		this.#cancel();
		this.#message = undefined;
		this.#ts = undefined;
		this.#sent = [];
		this.#ended = false;
	}

	/** Pushes what changed since the last push. */
	flush(): void {
		const message = this.#message;
		if (!message || typeof message.timestamp !== "number") return;
		this.#last = Date.now();
		const ts = message.timestamp;
		const reset = ts !== this.#ts;
		if (reset) {
			this.#ts = ts;
			this.#sent = [];
			this.#ended = false;
		}
		const parts: LivePart[] = [];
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
		if (reset || parts.length > 0) this.#push({ ts, ...(reset ? { reset: true as const } : {}), parts });
		if (more) this.#schedule();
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
