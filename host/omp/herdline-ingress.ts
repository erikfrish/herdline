/**
 * herdline-ingress: Herdline Chat's direct line into this OMP session.
 *
 * One per-session unix socket, `$XDG_RUNTIME_DIR/herdline-ingress/<sessionId>-<pid>.sock`,
 * named by a sidecar `<sessionId>-<pid>.json` that Herdline finds from the pane's
 * process (docs/decisions.md, "Chat Send through the OMP endpoint"). It speaks
 * newline-delimited JSON and uses only OMP's public extension API: requests
 * go in through `pi.sendUserMessage`, each with its id as `requestId`, and
 * every outcome Herdline may act on is first a durable `herdline-ingress`
 * session entry, so a repeated id is answered from that record and never sent
 * again.
 *
 * An OMP without the hooks Send needs gets a sidecar that says which are
 * missing: Herdline then shows that for Send, queue and dialogs, and never
 * types into the pane instead. Its socket still serves the control requests
 * ({@link CONTROL_OPS}: slash commands, models, thinking, context), which
 * need only the public API calls the sidecar's `caps` lists. A repository
 * asset: installed into an OMP only on the user's own decision.
 *
 * The same files run in Pi (OMP's upstream), whose public API is a subset:
 * `pi-compat` (adapters) and `pi-dialogs` (its extension dialogs) supply what
 * Pi can, and the sidecar lists only the caps it really has.
 *
 * Split by concern: `ingress-wire` (names, limits, shapes), `ingress-roles`
 * (which copy acts), `ingress-records` (durable records), `ingress-send`
 * (send and status, FULL and BASIC profiles), `ingress-control`,
 * `ingress-intercept` (dialogs), `ingress-server` (socket), `live-reply` (the reply being
 * written, pushed to subscribers), `pi-compat`, `pi-dialogs`. This file
 * publishes the endpoint and routes requests.
 */
import * as fs from "node:fs";
import * as os from "node:os";
import * as path from "node:path";
import { randomBytes } from "node:crypto";
import type { ExtensionAPI, ExtensionContext } from "@oh-my-pi/pi-coding-agent";
import type * as net from "node:net";
import { Commands, Control, REWIND_COMMAND, type Run } from "./ingress-control";
import { DialogBook } from "./ingress-intercept";
import { Journal } from "./ingress-records";
import { holdsRole, isSubagent, ownsRole } from "./ingress-roles";
import { Sender } from "./ingress-send";
import { Endpoint, privateDir } from "./ingress-server";
import { type Compat, adapt } from "./pi-compat";
import {
	CUSTOM_TYPE,
	DIR_NAME,
	EXTENSION_VERSION,
	type Cap,
	type IngressOptions,
	type Line,
	type Published,
	type QueueEntry,
	TOKEN,
	UUID,
	WIRE_VERSION,
	controlCaps,
	messageText,
	missingHooks,
	queued,
	sameInstance,
} from "./ingress-wire";
import { LiveSubagents } from "./live-subagents";
import { LiveReply } from "./live-reply";

export { CUSTOM_TYPE, DIR_NAME, type IngressOptions, collabRefusal, controlCaps, missingHooks, parseAnswers } from "./ingress-wire";
export { COMMANDS_MAX, CONTROL_OPS, IMAGE_LIMIT, LINE_MAX, MODELS_MAX } from "./ingress-wire";
export { inheritedTerminal, isSubagent, ownsRole } from "./ingress-roles";

/** What a publish keeps beside the session it serves. */
interface Live extends Published {
	endpoint: Endpoint;
}

export class Ingress {
	readonly #pi: ExtensionAPI;
	/** OMP, or Pi through its adapters (pi-compat.ts). */
	readonly #compat: Compat;
	readonly #options: IngressOptions;
	#published: Live | undefined;
	readonly #subagents = new LiveSubagents();
	#stopSubagents: (() => void)[] = [];
	readonly #book: DialogBook;
	readonly #journal: Journal;
	readonly #sender: Sender;
	readonly #control: Control;
	readonly #commands: Commands;
	readonly #hasRewindCommand: boolean;
	#pendingRewind: { entryId: string; done: (result: Run) => void } | undefined;
	/** The assistant message OMP is writing, pushed to the clients that asked for it. */
	readonly #live = new LiveReply(update => this.#published?.endpoint.pushLive({ live: update }));

	constructor(raw: ExtensionAPI, options: IngressOptions) {
		const compat = adapt(raw);
		const pi = compat.api;
		this.#compat = compat;
		this.#pi = pi;
		this.#options = options;
		const current = () => this.#published;
		this.#book = new DialogBook(pi, compat.flavor === "pi");
		this.#journal = new Journal(pi, current);
		this.#sender = new Sender(pi, options, this.#journal, this.#book, this.#subagents, current);
		this.#commands = new Commands(pi, options.press, options.commandMs, compat.command);
		this.#hasRewindCommand = typeof pi.registerCommand === "function" && compat.flavor === "omp";
		if (this.#hasRewindCommand) {
			pi.registerCommand(REWIND_COMMAND, {
				description: "Herdline internal session rewind",
				handler: async (args, cmdCtx) => {
					const target = args.trim();
					const waiter = this.#pendingRewind && this.#pendingRewind.entryId === target ? this.#pendingRewind : undefined;
					if (waiter) this.#pendingRewind = undefined;
					const finish = (res: Run) => waiter?.done(res);
					try {
						const entry = cmdCtx.sessionManager.getEntry?.(target);
						if (!entry || entry.type !== "message" || entry.message?.role !== "user") {
							finish({ ok: false, reason: "not_found" });
							return;
						}
						const nav = await cmdCtx.navigateTree(target, { summarize: false });
						if (nav?.cancelled) {
							finish({ ok: false, reason: "cancelled" });
							return;
						}
						// Persist the new leaf in the JSONL file so Herdline's currentBranch() sees the rewind immediately.
						this.#pi.appendEntry(CUSTOM_TYPE, { rewind: target, at: Date.now() });
						await cmdCtx.sessionManager.ensureOnDisk?.();
						await cmdCtx.sessionManager.flush?.();
						// Clear the terminal composer if navigateTree restored the prompt text into it, so the next mobile command works.
						if (typeof cmdCtx.ui?.getEditorText === "function" && typeof cmdCtx.ui?.setEditorText === "function") {
							cmdCtx.ui.setEditorText("");
						}
						finish({ ok: true });
					} catch (error) {
						this.#pi.logger?.warn("herdline-ingress: rewind failed", { error: String(error) });
						finish({ ok: false, reason: "error" });
					}
				},
			});
		}
		this.#control = new Control(
			pi,
			this.#book,
			(published, given) => this.#same(published, given),
			this.#commands,
			(ctx, entryId) => this.#runRewind(ctx, entryId),
		);
	}

	async #runRewind(ctx: ExtensionContext, entryId: string): Promise<Run> {
		if (!this.#hasRewindCommand || !this.#commands.can(ctx)) return { ok: false, reason: "unsupported" };
		if (!ctx.isIdle()) return { ok: false, reason: "agent_working" };
		if (ctx.ui.hasOpenDialog?.()) return { ok: false, reason: "dialog_open" };
		const entry = ctx.sessionManager.getEntry?.(entryId);
		if (!entry || entry.type !== "message" || entry.message?.role !== "user") return { ok: false, reason: "not_found" };
		if (this.#pendingRewind) return { ok: false, reason: "composer_busy" };
		const { promise, resolve } = Promise.withResolvers<Run>();
		const timer = setTimeout(() => {
			if (this.#pendingRewind?.entryId === entryId) this.#pendingRewind = undefined;
			resolve({ ok: false, reason: "not_submitted" });
		}, 10_000);
		this.#pendingRewind = { entryId, done: res => { clearTimeout(timer); resolve(res); } };
		const dispatched = await this.#commands.dispatch(ctx, `/${REWIND_COMMAND}`, entryId, false);
		if (!dispatched.ok) {
			clearTimeout(timer);
			if (this.#pendingRewind?.entryId === entryId) this.#pendingRewind = undefined;
			return dispatched;
		}
		return await promise;
	}

	#same(published: Published, given: unknown): boolean {
		return sameInstance(this.#published, published, given, this.#options.pid);
	}

	/** The control requests this OMP can answer; the dialog ones once its UI's dialogs go through us. */
	#caps(ctx: ExtensionContext): Cap[] {
		const caps = controlCaps(this.#pi, ctx);
		if (this.#book.intercept(ctx)) caps.push("ask_dialogs", "ask_answer", "ask_cancel");
		if (this.#commands.can(ctx)) caps.push("run_command");
		if (this.#hasRewindCommand && this.#commands.can(ctx) && typeof ctx.sessionManager.getEntry === "function") caps.push("rewind");
		return caps;
	}

	/** OMP's `input` event: a submitted line, which a command waiting to be taken looks for. */
	inputSubmitted(text: string): void {
		this.#commands.seen(text);
	}

	/** The sidecar's path while one is published. */
	get sidecar(): string | undefined {
		return this.#published?.sidecar;
	}

	/** The socket's path while one listens. */
	get socket(): string | undefined {
		return this.#published?.socket;
	}

	/**
	 * Publishes the endpoint for [ctx]'s session: the socket first, then the
	 * sidecar naming it, so a sidecar never names a socket not yet there.
	 * A session with no file has nowhere durable to record a request: it
	 * publishes nothing. A copy that a newer one in the process displaced
	 * publishes nothing either.
	 */
	async publish(given: ExtensionContext): Promise<void> {
		const ctx = this.#compat.ctx(given);
		await this.unpublish();
		if (this.#options.owns && !this.#options.owns()) return;
		const runtime = this.#options.runtimeDir;
		const sessionId = ctx.sessionManager.getSessionId();
		const sessionFile = ctx.sessionManager.getSessionFile();
		if (!runtime || !path.isAbsolute(runtime) || !sessionFile || !TOKEN.test(sessionId)) return;
		const dir = path.join(runtime, DIR_NAME);
		if (!privateDir(dir)) {
			this.#pi.logger.warn("herdline-ingress: the endpoint directory is not private; nothing published", { dir });
			return;
		}
		this.#journal.rebuild(ctx);
		const base = `${sessionId}-${this.#options.pid}`;
		const published: Live = {
			ctx,
			sessionId,
			sessionFile,
			nonce: randomBytes(24).toString("base64url"),
			sidecar: path.join(dir, `${base}.json`),
			caps: this.#caps(ctx),
			// OMP's own abort needs none of the queue and dialog hooks: an OMP lacking them
			// (and Pi) still stops a turn here, never through a key on its pane.
			ops: typeof ctx.abort === "function" ? ["abort"] : [],
			endpoint: new Endpoint(this.#pi, (request, client) => this.handle(request, client)),
		};
		const missing = missingHooks(ctx);
		const socket = path.join(dir, `${base}.sock`);
		fs.rmSync(socket, { force: true });
		await published.endpoint.listen(socket);
		published.socket = socket;
		const sidecar = JSON.stringify({
			v: WIRE_VERSION,
			// Which copy of the extension wrote this; an additive field an older Herdline ignores.
			ext: EXTENSION_VERSION,
			sessionId,
			sessionFile,
			pid: this.#options.pid,
			nonce: published.nonce,
			...(missing.length > 0 ? { unsupported: missing } : {}),
			...(published.caps.length > 0 ? { caps: published.caps } : {}),
			// Ops beyond the first wire that this endpoint answers; an older one lists none.
			...(published.ops.length > 0 ? { ops: published.ops } : {}),
		});
		const tmp = path.join(dir, `.${base}.${randomBytes(6).toString("hex")}.tmp`);
		fs.writeFileSync(tmp, sidecar, { mode: 0o600, flag: "wx" });
		fs.renameSync(tmp, published.sidecar);
		this.#published = published;
		// The public bus belongs to this session; switching publishes a fresh
		// subscription after the old one has been removed.
		if (this.#pi.events) {
			this.#stopSubagents = [
				this.#pi.events.on("task:subagent:progress", data => {
					if (this.#published === published) this.#subagents.progress(data);
				}),
				this.#pi.events.on("task:subagent:lifecycle", data => {
					if (this.#published === published) this.#subagents.lifecycle(data);
				}),
			];
		}
	}

	/** Takes the sidecar down first, so nothing finds a socket about to close. */
	async unpublish(): Promise<void> {
		const published = this.#published;
		this.#published = undefined;
		for (const stop of this.#stopSubagents) stop();
		this.#stopSubagents = [];
		this.#subagents.clear();
		this.#live.clear();
		await this.#control.stopLive();
		if (!published) return;
		fs.rmSync(published.sidecar, { force: true });
		await published.endpoint.close();
		if (published.socket) fs.rmSync(published.socket, { force: true });
	}

	/**
	 * True when the published sidecar names another session than [given] now
	 * runs: OMP can roll into a child session (a compaction that starts a new
	 * file) without a session_switch event.
	 */
	stale(given: ExtensionContext): boolean {
		const published = this.#published;
		if (!published) return false;
		const ctx = this.#compat.ctx(given);
		return published.sessionFile !== ctx.sessionManager.getSessionFile() || published.sessionId !== ctx.sessionManager.getSessionId();
	}

	/** Answers one request line's JSON; undefined when it carries no id to answer to. [client] is the socket it came on. */
	async handle(request: unknown, client?: net.Socket): Promise<object | undefined> {
		const published = this.#published;
		if (!published || typeof request !== "object" || request === null) return undefined;
		const line = request as Line;
		const id = line.id;
		if (typeof id !== "string" || !UUID.test(id)) return undefined;
		const ctx = published.ctx;
		const sender = this.#sender;
		if (Control.handles(line.op)) return this.#control.answer(published, id, line);
		if (line.op === "live" && line.v === WIRE_VERSION && client) return this.#subscribe(published, id, client);
		if (line.op === "abort" && line.v === WIRE_VERSION && published.ops.includes("abort")) return this.#abort(published, id, line);
		if (line.op === "send_basic" || line.op === "status") {
			if (published.caps.includes("send_basic") && (line.op === "send_basic" || missingHooks(ctx).length > 0)) {
				return line.op === "send_basic" ? sender.send(published, id, line, "BASIC") : sender.status(ctx, id, "BASIC");
			}
		}
		if (missingHooks(ctx).length > 0) {
			// Send and its queue and dialogs need hooks this OMP lacks: nothing is sent, as with no endpoint.
			return line.op === undefined || line.op === "status" || line.op === "send_basic"
				? { id, outcome: "refused", reason: "unsupported" }
				: undefined;
		}
		if (line.v !== WIRE_VERSION) return { id, outcome: "uncertain", state: sender.state(ctx, "FULL") };
		if (line.op === "status") return sender.status(ctx, id, "FULL");
		if (line.op === "withdraw") {
			return { id, withdrawn: ctx.withdrawQueuedMessage(id), state: sender.state(ctx, "FULL") };
		}
		if (line.op === "dialogs") return { id, dialogs: openDialogs(ctx) };
		if (line.op === "dialog_submit") {
			// Only the dialog the user answered, by its exact id; OMP says whether it still was open.
			// An unusable request answers nothing: Herdline then knows it failed, never that it went.
			const dialogId = line.dialogId;
			const answer = line.answer;
			if (typeof dialogId !== "string" || dialogId === "" || typeof answer !== "object" || answer === null) {
				return undefined;
			}
			return { id, dialogId, result: await ctx.ui.submitDialog(dialogId, dialogAnswer(ctx, dialogId, answer)) };
		}
		if (line.op !== undefined) return { id, outcome: "uncertain", state: sender.state(ctx, "FULL") };
		return sender.send(published, id, line, "FULL");
	}

	/**
	 * Stops the running turn through OMP's own abort, for exactly this instance:
	 * `aborted` says whether a turn was running. Another instance gets no answer,
	 * so Herdline never takes it for a stop. OMP's abort leaves a waiting dialog
	 * open (a tool approval listens to no signal), so the turn would wait on it
	 * forever: each is closed first as its own Esc would, an approval denied and
	 * an intercepted question cancelled.
	 */
	#abort(published: Published, id: string, line: Line): object | undefined {
		const ctx = published.ctx;
		if (!this.#same(published, line.instance) || typeof ctx.abort !== "function") return undefined;
		const state = () => this.#sender.state(ctx, missingHooks(ctx).length > 0 ? "BASIC" : "FULL");
		if (ctx.isIdle()) return { id, aborted: false, state: state() };
		if (typeof ctx.ui.getOpenDialogs === "function") {
			for (const dialog of ctx.ui.getOpenDialogs()) {
				if (dialog.kind === "approve" && dialog.submittable) ctx.ui.submitDialog(dialog.dialogId, "deny");
			}
		}
		for (const dialog of [...this.#book.dialogs.values()]) {
			dialog.cancel();
			this.#book.dialogs.delete(dialog.id);
		}
		ctx.abort();
		return { id, aborted: true, state: state() };
	}

	/** OMP's queue changed: remembered for waiting sends and pushed to every client. */
	queueUpdated(snapshot: { steering: QueueEntry[]; followUp: QueueEntry[]; liveSteered: number }): void {
		for (const entry of [...snapshot.steering, ...snapshot.followUp]) {
			if (entry.requestId) this.#journal.queued(entry.requestId);
		}
		this.#published?.endpoint.push({
			queue: [
				...snapshot.steering.map(entry => queued(entry, "steering")),
				...snapshot.followUp.map(entry => queued(entry, "followUp")),
			],
			liveSteered: snapshot.liveSteered,
		});
	}

	/** A dialog opened or closed: every client gets OMP's whole open-dialog snapshot. */
	dialogsChanged(ctx: ExtensionContext): void {
		if (!this.#published || typeof ctx.ui.getOpenDialogs !== "function") return;
		this.#published.endpoint.push({ dialogs: openDialogs(ctx) });
	}

	/**
	 * [client] gets the live reply from now on: first whatever was pushed of the message being
	 * written, then each change. Read-only; an older copy answers this op as unknown.
	 */
	#subscribe(published: Live, id: string, client: net.Socket): object {
		const snapshot = this.#live.snapshot();
		if (snapshot && !client.destroyed) client.write(`${JSON.stringify({ live: snapshot })}\n`);
		published.endpoint.subscribe(client);
		return { id, live: 1 };
	}

	/** OMP's `message_update`: the assistant message so far. */
	messageUpdated(message: { role?: unknown }): void {
		if (this.#published) this.#live.update(message);
	}

	/** An assistant message reached message_end: complete, and in the session file next. */
	assistantEnded(message: { role?: unknown }): void {
		if (this.#published) this.#live.end(message);
	}

	/** OMP's `tool_execution_*` events: a call of the message just written running, its output, its end. */
	toolExecution(event: { type: string; toolCallId?: unknown; partialResult?: unknown; result?: unknown; isError?: unknown }): void {
		if (!this.#published) return;
		if (event.type === "tool_execution_start") this.#live.toolStarted(event.toolCallId);
		else if (event.type === "tool_execution_update") this.#live.toolUpdated(event.toolCallId, event.partialResult);
		else if (event.type === "tool_execution_end") this.#live.toolEnded(event.toolCallId, event.result, event.isError);
	}

	/** A user message reached message_end: the one Herdline sent with this id is in the session. */
	messageEnded(requestId: string): void {
		this.#journal.ended(requestId);
	}

	/** A user message with no request id reached message_end: the basic send of that text is in the session. */
	userMessageEnded(text: string): void {
		this.#sender.userMessageEnded(text);
	}
}

/**
 * The value OMP's `submitDialog` takes for Herdline's `answer`. The wire carries an object, so a tool
 * approval's answer (`"once"`, `"session"`, `"deny"` or a grant) travels as `{approval}` and is handed
 * over bare, only to an open `approve` dialog; every other answer passes as it came.
 */
function dialogAnswer(ctx: ExtensionContext, dialogId: string, answer: object): unknown {
	if (!("approval" in answer)) return answer;
	const open = ctx.ui.getOpenDialogs().find(dialog => dialog.dialogId === dialogId);
	return open?.kind === "approve" ? answer.approval : answer;
}

/**
 * OMP's open dialogs, each tool approval marked `approvalWire: 1`: this copy hands `{approval}` answers
 * over bare ([dialogAnswer]). Herdline answers an approval only where it sees the mark; an agent that
 * loaded an older copy has none, and its card sends the user to Terminal instead of a refused answer.
 */
function openDialogs(ctx: ExtensionContext): unknown[] {
	return ctx.ui.getOpenDialogs().map(dialog => (dialog.kind === "approve" ? { ...dialog, approvalWire: 1 } : dialog));
}

/** Registers the endpoint's lifecycle and events on [pi]. */
export function install(pi: ExtensionAPI, options: IngressOptions): Ingress {
	const ingress = new Ingress(pi, options);
	const publish = async (ctx: ExtensionContext) => {
		// One endpoint per terminal's session: a subagent in this process publishes none.
		if (isSubagent(ctx)) return;
		try {
			await ingress.publish(ctx);
		} catch (error) {
			pi.logger.warn("herdline-ingress: endpoint not published", { error: String(error) });
			await ingress.unpublish().catch(() => {});
		}
	};
	pi.on("session_start", (_event, ctx) => publish(ctx));
	// Another session in this process: its own endpoint, its own records.
	pi.on("session_switch", (_event, ctx) => publish(ctx));
	pi.on("session_shutdown", () => ingress.unpublish());
	// A session that changed without a switch event is caught at the next turn or compaction.
	const follow = (ctx: ExtensionContext) => (!isSubagent(ctx) && ingress.stale(ctx) ? publish(ctx) : undefined);
	pi.on("agent_start", (_event, ctx) => follow(ctx));
	pi.on("turn_start", (_event, ctx) => follow(ctx));
	pi.on("session_compact", (_event, ctx) => follow(ctx));
	pi.on("queue_update", event => ingress.queueUpdated(event));
	pi.on("input", event => ingress.inputSubmitted(event.text));
	pi.on("ui_dialog_open", (_event, ctx) => ingress.dialogsChanged(ctx));
	pi.on("ui_dialog_close", (_event, ctx) => ingress.dialogsChanged(ctx));
	pi.on("message_update", event => ingress.messageUpdated(event.message));
	pi.on("tool_execution_start", event => ingress.toolExecution(event));
	pi.on("tool_execution_update", event => ingress.toolExecution(event));
	pi.on("tool_execution_end", event => ingress.toolExecution(event));
	pi.on("message_end", event => {
		if (event.message.role === "assistant") ingress.assistantEnded(event.message);
		const message = event.message;
		if (message.role !== "user") return;
		if (typeof message.requestId === "string") ingress.messageEnded(message.requestId);
		else ingress.userMessageEnded(messageText(message.content));
	});
	return ingress;
}

export default function herdlineIngress(pi: ExtensionAPI): void {
	if (!ownsRole("ingress", import.meta.url)) return;
	install(pi, {
		runtimeDir: process.env.XDG_RUNTIME_DIR,
		stagingRoot: path.join(os.homedir(), ".cache", "herdline", "attachments"),
		pid: process.pid,
		owns: () => holdsRole("ingress", import.meta.url),
	});
}
