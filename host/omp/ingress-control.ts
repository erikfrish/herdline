/**
 * `caps` and the control requests (slash commands, models, thinking, context,
 * the `ask` dialogs, a slash command to run), fenced to this exact instance like
 * a send. Nothing here sends a prompt to the model.
 */
import type { ExtensionAPI, ExtensionContext } from "@oh-my-pi/pi-coding-agent";
import constants from "./herdline-constants.json" with { type: "json" };
import type { DialogBook } from "./ingress-intercept";
import { COMMANDS_MAX, CONTROL_OPS, type ControlOp, type Line, MODELS_MAX, type Published, nativeAnswer, parseAnswers } from "./ingress-wire";

const VOICE = /^[A-Za-z0-9_-]{1,64}$/;
const SDP_MAX = 65536;
const TOKEN = /^[A-Za-z0-9_-]{8,64}$/;
const ENTRY_ID = /^[A-Za-z0-9_.:-]{1,128}$/;
const STOPPED_MAX = 32;
export const REWIND_COMMAND = "herdline-rewind";

type LiveSession = { sdpAnswer: string; voice?: string; stop(): Promise<void> | void };
type LiveStartOptions = {
	sdpOffer: string;
	voice?: string;
	onPhase(phase: string): void;
	onTranscript(transcript: { role: string; text: string; turn: number; final: boolean }): void;
	onEnd(error?: Error): void;
};
type LiveCtx = { startLive(options: LiveStartOptions): Promise<LiveSession> };
type LiveTranscript = { role: string; text: string; turn: number; final: boolean };
type LiveState = {
	active: boolean;
	phase: string | null;
	voice: string | null;
	transcript: LiveTranscript | null;
	error: string | null;
};
const IDLE: LiveState = { active: false, phase: null, voice: null, transcript: null, error: null };
const TRANSCRIPTS_MAX = 16;
const detail = (error: unknown) => String(error instanceof Error ? error.message : error).slice(0, 300);

const COMMAND_SOURCES = ["builtin", "skill", "prompt", "extension"];

export class Control {
	readonly #pi: ExtensionAPI;
	readonly #book: DialogBook;
	readonly #same: (published: Published, given: unknown) => boolean;
	readonly #runner: Commands;
	readonly #rewind: ((ctx: ExtensionContext, entryId: string) => Promise<Run>) | undefined;
	#session: LiveSession | undefined;
	#token: object | undefined;
	#live: LiveState = IDLE;
	#autoThinking = false;
	#sessionId: string | undefined;
	/** Tokens stopped before or during their start, so a `live_start` arriving after its own `live_stop` starts nothing. */
	#stopped: string[] = [];
	#seq = 0;
	#recent: (LiveTranscript & { seq: number })[] = [];

	constructor(
		pi: ExtensionAPI,
		book: DialogBook,
		same: (published: Published, given: unknown) => boolean,
		commands: Commands,
		rewind?: (ctx: ExtensionContext, entryId: string) => Promise<Run>,
	) {
		this.#pi = pi;
		this.#book = book;
		this.#same = same;
		this.#runner = commands;
		this.#rewind = rewind;
	}

	/** Whether [op] is one of the requests this module answers. */
	static handles(op: unknown): boolean {
		return op === "caps" || CONTROL_OPS.includes(op as ControlOp);
	}

	/** Answers `{id, ok: true, ...}` or `{id, ok: false, reason}`. */
	async answer(published: Published, id: string, line: Line): Promise<object> {
		const refuse = (reason: string) => ({ id, ok: false, reason });
		if (line.v !== 1) return refuse("version");
		if (!this.#same(published, line.instance)) return refuse("instance_changed");
		const { ctx, caps } = published;
		const op = line.op as string;
		if (op === "caps") return { id, ok: true, caps };
		if (!caps.includes(op as ControlOp)) return refuse("unsupported");
		const dialogs = this.#book.dialogs;
		try {
			switch (op) {
				case "live_start":
					return await this.#liveStart(id, ctx, line);
				case "live_stop": {
					const given = (line as { token?: unknown }).token;
					if (typeof given === "string") {
						if (given !== this.#sessionId) {
							this.#remember(given);
							return { id, ok: true };
						}
					}
					await this.stopLive();
					return { id, ok: true };
				}
				case "live_state": {
					const since = (line as { since?: unknown }).since;
					const after = typeof since === "number" ? since : -1;
					return { id, ok: true, live: { ...this.#live, seq: this.#seq, transcripts: this.#recent.filter(t => t.seq > after) } };
				}
			}
			switch (op as ControlOp) {
				case "commands":
					return { id, ok: true, commands: this.#commands() };
				case "run_command": {
					const run = await this.#runner.run(ctx, line.name, line.args);
					return run.ok ? { id, ok: true } : refuse(run.reason);
				}
				case "rewind": {
					const entry = line.entry;
					if (typeof entry !== "string" || !ENTRY_ID.test(entry)) return refuse("bad_request");
					if (!this.#rewind) return refuse("unsupported");
					const run = await this.#rewind(ctx, entry);
					return run.ok ? { id, ok: true } : refuse(run.reason);
				}
				case "models":
					return { id, ok: true, ...this.#models(ctx) };
				case "context": {
					const usage = ctx.getContextUsage();
					return {
						id,
						ok: true,
						context: usage
							? { tokens: usage.tokens ?? null, contextWindow: usage.contextWindow ?? null, percent: usage.percent ?? null }
							: null,
					};
				}
				case "ask_dialogs":
					return {
						id,
						ok: true,
						dialogs: [...dialogs.values()].map(d => ({
							id: d.id,
							questions: d.questions,
							at: d.at,
							...(d.timeout ? { timeout: d.timeout } : {}),
							...(d.native ? { dialog: d.native } : {}),
						})),
					};
				case "ask_answer": {
					const dialog = typeof line.dialog === "string" ? dialogs.get(line.dialog) : undefined;
					if (!dialog) return refuse("gone");
					// One answer per dialog: the first that fits resolves it and unlists it. An answer in the
					// shape OMP's own dialog returns (the listed `dialog`'s) travels as the one item `{answer}`.
					const native = nativeAnswer(line.answers);
					const answers = native ? undefined : parseAnswers(line.answers);
					const taken = native ? dialog.answerNative?.(native.answer) === true : answers !== undefined && dialog.answer(answers);
					if (!taken) return refuse("bad_answer");
					dialogs.delete(dialog.id);
					return { id, ok: true };
				}
				case "ask_cancel": {
					const dialog = typeof line.dialog === "string" ? dialogs.get(line.dialog) : undefined;
					if (!dialog) return refuse("gone");
					dialog.cancel();
					dialogs.delete(dialog.id);
					return { id, ok: true };
				}
				case "set_model": {
					// `id` names the request, so the model's own id travels as `model`.
					const { provider, model: modelId } = line as { provider?: unknown; model?: unknown };
					const model = ctx.models.list().find(m => m.provider === provider && m.id === modelId);
					if (!model) return refuse("unknown_model");
					return (await this.#pi.setModel(model)) ? { id, ok: true } : refuse("no_key");
				}
				case "set_thinking": {
					const level = line.level;
					if (typeof level !== "string" || !this.#levels(ctx).includes(level)) return refuse("bad_level");
					this.#pi.setThinkingLevel(level as Parameters<ExtensionAPI["setThinkingLevel"]>[0]);
					this.#autoThinking = level === "auto";
					const reported = this.#pi.getThinkingLevel() ?? null;
					return { id, ok: true, thinking: this.#autoThinking ? "auto" : reported };
				}
			}
		} catch (error) {
			this.#pi.logger.warn("herdline-ingress: control request failed", { op, error: String(error) });
			return refuse("error");
		}
	}

	async #liveStart(id: string, ctx: ExtensionContext, line: Line): Promise<object> {
		const refuse = (reason: string, why?: string) => ({ id, ok: false, reason, ...(why ? { detail: why } : {}) });
		const { sdpOffer, voice, token: given } = line as { sdpOffer?: unknown; voice?: unknown; token?: unknown };
		if (typeof sdpOffer !== "string" || sdpOffer === "" || sdpOffer.length > SDP_MAX) return refuse("bad_request");
		if (voice !== undefined && (typeof voice !== "string" || !VOICE.test(voice))) return refuse("bad_request");
		if (given !== undefined && (typeof given !== "string" || !TOKEN.test(given))) return refuse("bad_request");
		if (typeof given === "string" && this.#stopped.includes(given)) return refuse("live_failed", "stopped before start");
		if (this.#token) return refuse("already_active");
		// Claimed before the slow signaling call, so a second start meanwhile is refused too.
		const token = {};
		this.#token = token;
		this.#sessionId = typeof given === "string" ? given : crypto.randomUUID();
		this.#recent = [];
		this.#live = { active: true, phase: "connecting", voice: voice ?? null, transcript: null, error: null };
		const update = (patch: Partial<LiveState>) => {
			if (this.#token === token) this.#live = { ...this.#live, ...patch };
		};
		let session: LiveSession;
		try {
			session = await (ctx as unknown as LiveCtx).startLive({
				sdpOffer,
				voice,
				onPhase: phase => update({ phase }),
				onTranscript: transcript => {
					if (this.#token !== token) return;
					this.#recent = [...this.#recent, { ...transcript, seq: ++this.#seq }].slice(-TRANSCRIPTS_MAX);
					update({ transcript });
				},
				onEnd: error => {
					if (this.#token !== token) return;
					this.#token = undefined;
					this.#session = undefined;
					this.#live = { ...this.#live, active: false, error: error ? detail(error) : null };
				},
			});
		} catch (error) {
			if (this.#token === token) {
				this.#token = undefined;
				this.#live = { ...IDLE, error: detail(error) };
			}
			return refuse("live_failed", detail(error));
		}
		if (this.#token !== token) {
			// Ended or stopped while signaling.
			await Promise.resolve(session.stop()).catch(() => {});
			return refuse("live_failed", this.#live.error ?? "ended during start");
		}
		const resolvedVoice = typeof session.voice === "string" ? session.voice : voice;
		this.#session = session;
		this.#live = { ...this.#live, voice: resolvedVoice ?? null };
		return { id, ok: true, sdpAnswer: session.sdpAnswer, token: this.#sessionId, ...(resolvedVoice ? { voice: resolvedVoice } : {}) };
	}

	#remember(token: string): void {
		if (!this.#stopped.includes(token)) this.#stopped = [...this.#stopped, token].slice(-STOPPED_MAX);
	}

	/** Ends the live session if there is one; idempotent, never throws. */
	async stopLive(): Promise<void> {
		if (this.#sessionId) this.#remember(this.#sessionId);
		const session = this.#session;
		this.#session = undefined;
		this.#token = undefined;
		this.#sessionId = undefined;
		if (this.#live.active) this.#live = { ...this.#live, active: false };
		if (session) await Promise.resolve(session.stop()).catch(() => {});
	}

	#commands(): object[] {
		return this.#pi.getCommands().filter(command => command.name !== REWIND_COMMAND).slice(0, COMMANDS_MAX).map(command => {
			const extra = command as { argumentHint?: unknown };
			return {
				name: command.name,
				description: command.description ?? "",
				source: COMMAND_SOURCES.includes(command.source) ? command.source : "extension",
				...(typeof extra.argumentHint === "string" && extra.argumentHint !== "" ? { args: extra.argumentHint } : {}),
			};
		});
	}

	/** The thinking levels the current model takes, as OMP reports them: `off`, `auto` (when verified) and its efforts. */
	#levels(ctx: ExtensionContext): string[] {
		const current = ctx.models.current();
		const efforts: string[] = current?.reasoning ? (current.thinking?.efforts ?? []) : [];
		if (efforts.length === 0) return [];
		const unverified = (current?.thinking as { unverified?: boolean } | undefined)?.unverified === true;
		return unverified ? ["off", ...efforts] : ["off", "auto", ...efforts];
	}

	#models(ctx: ExtensionContext): object {
		const describe = (m: ReturnType<ExtensionContext["models"]["list"]>[number]) => ({
			provider: m.provider,
			id: m.id,
			name: m.name,
			contextWindow: m.contextWindow ?? null,
			reasoning: m.reasoning === true,
			cost: m.cost && typeof m.cost.input === "number" ? { input: m.cost.input, output: m.cost.output ?? null } : null,
		});
		const current = ctx.models.current();
		const all = ctx.models.list();
		let items = all.slice(0, MODELS_MAX);
		// The one in use is always there to pick the list's position by.
		if (current && !items.some(m => m.provider === current.provider && m.id === current.id)) items = [current, ...items.slice(1)];
		const reported = typeof this.#pi.getThinkingLevel === "function" ? (this.#pi.getThinkingLevel() ?? null) : null;
		if (reported === "off") this.#autoThinking = false;
		return {
			current: current ? { provider: current.provider, id: current.id, name: current.name } : null,
			thinking: this.#autoThinking ? "auto" : reported,
			levels: this.#levels(ctx),
			items: items.map(describe),
			total: all.length,
		};
	}
}

/**
 * `run_command` (class {@link Commands}): a slash command from Chat, run by OMP's own dispatcher.
 *
 * `pi.sendUserMessage` skips command handling on purpose, and OMP's public
 * extension API has no call that runs a command: a built-in exists only in
 * the TUI's submit path, an extension or prompt command only behind
 * `session.prompt`. So the command goes through that submit path, as typed:
 * its text into the composer, then Enter. OMP's `input` event is the proof it
 * was taken (it fires for every submitted line, built-ins too), and the answer
 * is sent the moment it comes: a command that rolls the session (`/new`) tears
 * this endpoint down right after, and what it then does is OMP's own.
 *
 * Only a quiet composer takes it (empty, no dialog open), and a
 * command that sends a prompt (a built-in, a skill, a prompt command) only an
 * idle agent: an extension command runs at any time, as in the TUI. A name no
 * command list knows is refused, never typed: an unknown `/word` would go to
 * the model as a message. A collab guest's composer does not run it (OMP says
 * so itself): no `input` event comes, and that is `not_submitted`. Pi has no composer to press: its extension commands
 * run through `sendUserMessage` with command expansion, and everything else
 * is `unsupported`, which Chat answers by typing into the pane.
 */
const BUILTINS: readonly string[] = constants.omp_builtins;
const TERMINAL_ONLY: readonly string[] = constants.omp_terminal_only;
const NAME = /^[A-Za-z0-9_:.-]{1,64}$/;
/** Longest argument text; one line, no control characters (Enter would submit early). */
export const ARGS_MAX = 8192;
const CONTROL = /[\u0000-\u001f\u007f]/;
const SUBMIT_MS = 2000;

export type Run = { ok: true } | { ok: false; reason: string };

/** How Pi runs a line as a command, where it has no composer to press. */
export type ViaApi = (text: string) => void;

/** The name Chat types for [command]: a skill is `skill:<name>`. */
function typed(command: { name: string; source: string }): string {
	return command.source === "skill" && !command.name.startsWith("skill:") ? `skill:${command.name}` : command.name;
}

export class Commands {
	readonly #pi: ExtensionAPI;
	readonly #press: (data: string) => void;
	readonly #ms: number;
	readonly #via: ViaApi | undefined;
	#waiting: { text: string; seen: () => void } | undefined;

	constructor(pi: ExtensionAPI, press: ((data: string) => void) | undefined, ms: number | undefined, via: ViaApi | undefined) {
		this.#pi = pi;
		this.#press = press ?? (data => void process.stdin.emit("data", Buffer.from(data)));
		this.#ms = ms ?? SUBMIT_MS;
		this.#via = via;
	}

	/** Whether this OMP can run a command: a composer to type into (TUI only), or Pi's own call. */
	can(ctx: ExtensionContext): boolean {
		if (typeof this.#pi.getCommands !== "function") return false;
		if (this.#via) return true;
		const mode = (ctx as { mode?: string }).mode;
		return (
			(mode === undefined || mode === "tui") &&
			ctx.hasUI === true &&
			typeof ctx.ui?.setEditorText === "function" &&
			typeof ctx.ui?.getEditorText === "function"
		);
	}

	/** OMP's `input` event: [text] was submitted. */
	seen(text: string): void {
		if (this.#waiting?.text === text) this.#waiting.seen();
	}

	async run(ctx: ExtensionContext, name: unknown, args: unknown): Promise<Run> {
		const refuse = (reason: string): Run => ({ ok: false, reason });
		if (typeof name !== "string" || !NAME.test(name)) return refuse("unknown_command");
		const rest = args === undefined ? "" : args;
		if (typeof rest !== "string" || rest.length > ARGS_MAX || CONTROL.test(rest)) return refuse("bad_args");
		if (!this.can(ctx)) return refuse("unsupported");
		if (TERMINAL_ONLY.includes(name)) return refuse("terminal_only");
		const listed = this.#pi.getCommands().find(command => typed(command) === name);
		if (!listed && !BUILTINS.includes(name)) return refuse("unknown_command");
		return await this.dispatch(ctx, `/${name}`, rest, listed?.source === "extension");
	}

	/** Submits a slash command line into OMP's interactive composer (used by `run_command` and internal `rewind`). */
	async dispatch(ctx: ExtensionContext, slash: string, rest: string, allowWhileWorking: boolean): Promise<Run> {
		const refuse = (reason: string): Run => ({ ok: false, reason });
		if (!this.can(ctx)) return refuse("unsupported");
		const text = rest.trim() === "" ? slash : `${slash} ${rest.trim()}`;
		if (this.#via) {
			if (!allowWhileWorking) return refuse("unsupported");
			this.#via(text);
			return { ok: true };
		}
		if (ctx.ui.hasOpenDialog?.()) return refuse("dialog_open");
		if (!allowWhileWorking && !ctx.isIdle()) return refuse("agent_working");
		if (this.#waiting || ctx.ui.getEditorText() !== "") return refuse("composer_busy");
		const { promise, resolve } = Promise.withResolvers<boolean>();
		this.#waiting = { text, seen: () => resolve(true) };
		const timer = setTimeout(() => resolve(false), this.#ms);
		try {
			ctx.ui.setEditorText(text);
			this.#press("\r");
			if (await promise) return { ok: true };
			// Not taken: the line must not wait there for the user's next Enter.
			if (ctx.ui.getEditorText() === text) ctx.ui.setEditorText("");
			return refuse("not_submitted");
		} catch (error) {
			this.#pi.logger?.warn("herdline-ingress: command not run", { error: String(error) });
			return refuse("error");
		} finally {
			clearTimeout(timer);
			this.#waiting = undefined;
		}
	}
}
