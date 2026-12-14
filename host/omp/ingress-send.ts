/**
 * Send and status through `pi.sendUserMessage`, in one of two profiles.
 *
 * FULL is for an OMP with the queue and dialog hooks: it lists the queue,
 * refuses while a dialog is open, and takes `auto`, `steer` and `followUp`.
 * BASIC is for an OMP with the public API alone (op `send_basic`): it cannot
 * list OMP's queue, so it lists the steers it sent itself until each reaches
 * the session, watches only this process's own dialogs, and takes `auto`,
 * `steer` and `prompt`. Both keep the same fence, durable record and
 * repeated-id rule: nothing is ever sent twice, and a doubt is `uncertain`.
 */
import * as fs from "node:fs";
import * as path from "node:path";
import type { ExtensionAPI, ExtensionContext } from "@oh-my-pi/pi-coding-agent";
import type { DialogBook } from "./ingress-intercept";
import type { Journal } from "./ingress-records";
import {
	type Content,
	IMAGE_LIMIT,
	IMAGE_TYPES,
	type IngressOptions,
	type JobSnapshot,
	type Line,
	type Outcome,
	type Published,
	type Reason,
	type RequestRecord,
	type State,
	type Stored,
	collabRefusal,
	digestOf,
	isDropped,
	queued,
	sameInstance,
} from "./ingress-wire";
import type { LiveSubagents } from "./live-subagents";

export type SendProfile = "FULL" | "BASIC";
type Mode = "prompt" | "steer" | "followUp";
type Settled = Promise<"resolved" | "dropped" | "failed">;
type Result = "accepted" | "admitted" | "dropped" | "uncertain";
type Image = { type: "image"; data: string; mimeType: string };

const isMode = (value: string): value is Mode => value === "prompt" || value === "steer" || value === "followUp";

/** What differs between the profiles. */
interface Spec {
	/** The `deliverAs` values a request may carry. */
	deliverAs: readonly string[];
	/** The reason a send must not go now, or the mode it goes as. */
	gate(ctx: ExtensionContext, deliverAs: string): Reason | Mode;
	/** Why the world changed under a send whose first gate said [early], or undefined to go on. */
	stale(early: Reason | Mode, late: Reason | Mode): Reason | undefined;
}

export class Sender {
	readonly #pi: ExtensionAPI;
	readonly #options: IngressOptions;
	readonly #journal: Journal;
	readonly #book: DialogBook;
	readonly #subagents: LiveSubagents;
	readonly #current: () => Published | undefined;
	/** User messages that ended, by their text, for the basic sends waiting to see theirs reach the session. */
	readonly #basicWaiting = new Map<string, string>();
	/** Steers a basic send handed to OMP, by request id, with their text: the queue this profile can list. */
	readonly #basicSteers = new Map<string, string>();
	readonly #specs: Record<SendProfile, Spec>;

	constructor(
		pi: ExtensionAPI,
		options: IngressOptions,
		journal: Journal,
		book: DialogBook,
		subagents: LiveSubagents,
		current: () => Published | undefined,
	) {
		this.#pi = pi;
		this.#options = options;
		this.#journal = journal;
		this.#book = book;
		this.#subagents = subagents;
		this.#current = current;
		this.#specs = {
			FULL: {
				deliverAs: ["auto", "steer", "followUp"],
				gate: (ctx, deliverAs) => {
					if (ctx.ui.hasOpenDialog()) return "dialog_open";
					const collab = collabRefusal(ctx);
					if (collab) return collab;
					// auto: a working agent takes it as a steer; an idle one starts the turn the user asked for.
					return deliverAs === "auto" ? (ctx.isIdle() ? "prompt" : "steer") : (deliverAs as Mode);
				},
				stale: (_early, late) => (isMode(late) ? undefined : late),
			},
			BASIC: {
				deliverAs: ["auto", "steer", "prompt"],
				// What may go now, and as what: `auto` follows the agent, the others must match it.
				gate: (ctx, deliverAs) => {
					if (this.#book.dialogs.size > 0) return "dialog_open";
					const collab = typeof ctx.isCollabSession === "function" ? collabRefusal(ctx) : undefined;
					if (collab) return collab;
					const idle = ctx.isIdle();
					const mode = deliverAs === "auto" ? (idle ? "prompt" : "steer") : (deliverAs as Mode);
					if (mode === "prompt" && !idle) return "agent_working";
					if (mode === "steer" && idle) return "agent_idle";
					return mode;
				},
				stale: (early, late) => (late === early ? undefined : isMode(late) ? "agent_working" : late),
			},
		};
	}

	/**
	 * The state a FULL endpoint tells; a BASIC one lists only its own steers still
	 * waiting, as OMP exposes no queue: an idle agent holds none.
	 */
	state(ctx: ExtensionContext, profile: SendProfile): State {
		const jobs = asyncJobs(ctx);
		if (profile === "BASIC") {
			const idle = ctx.isIdle();
			for (const id of this.#basicSteers.keys()) if (idle || this.#journal.endedSeen.has(id)) this.#basicSteers.delete(id);
			const queued = [...this.#basicSteers].map(([requestId, text]) => ({ requestId, text, queue: "steering" as const }));
			return jobs.length > 0 ? { idle, queued, subagents: this.#subagents.snapshot(), jobs } : { idle, queued, subagents: this.#subagents.snapshot() };
		}
		const snapshot = ctx.getQueuedMessages();
		// Entries already steered into the running turn wait no longer, and cannot be withdrawn.
		const base: State = {
			idle: ctx.isIdle(),
			queued: [
				...snapshot.steering.slice(snapshot.liveSteered).map(entry => queued(entry, "steering")),
				...snapshot.followUp.map(entry => queued(entry, "followUp")),
			],
			subagents: this.#subagents.snapshot(),
		};
		return jobs.length > 0 ? { ...base, jobs } : base;
	}

	/** The stored outcome of [id] and the state; asks nothing of OMP and never sends. */
	status(ctx: ExtensionContext, id: string, profile: SendProfile): object {
		const record = this.#journal.records.get(id);
		const state = this.state(ctx, profile);
		switch (record?.outcome) {
			case "accepted":
			case "admitted":
				return { id, outcome: record.outcome, state };
			case "refused":
				return { id, outcome: "refused", reason: record.reason ?? "dropped", state };
			default:
				return { id, outcome: "uncertain", state };
		}
	}

	/** A user message with no request id reached message_end: the basic send of that text is in the session. */
	userMessageEnded(text: string): void {
		const key = text.trim();
		for (const [id, steer] of this.#basicSteers) {
			if (steer.trim() !== key) continue;
			this.#basicSteers.delete(id);
			break;
		}
		const id = this.#basicWaiting.get(key);
		if (id === undefined) return;
		this.#basicWaiting.delete(key);
		this.#journal.ended(id);
	}

	/**
	 * One send, fenced to exactly this instance. An idle agent takes the text as a new
	 * turn, admitted once the user message is in the session; a working one takes a
	 * steer or follow-up, accepted once OMP queued it. Nothing is sent while a dialog is
	 * open, or into the wrong state.
	 */
	async send(published: Published, id: string, line: Line, profile: SendProfile): Promise<object> {
		const ctx = published.ctx;
		const spec = this.#specs[profile];
		const journal = this.#journal;
		const state = () => this.state(ctx, profile);
		const refuse = (reason: Reason) => ({ id, outcome: "refused" as Outcome, reason, state: state() });
		const uncertain = () => ({ id, outcome: "uncertain" as Outcome, state: state() });
		const same = () => line.v === 1 && sameInstance(this.#current(), published, line.instance, this.#options.pid);
		if (!same()) return refuse("instance_changed");
		const text = typeof line.text === "string" ? line.text : undefined;
		const deliverAs = line.deliverAs;
		if (text === undefined || typeof deliverAs !== "string" || !spec.deliverAs.includes(deliverAs)) return uncertain();
		const digest = digestOf(text, line.attachments);
		// A repeated id is answered from its record and never sent again; one still in
		// progress is not known yet, so it is uncertain.
		const stored = journal.records.get(id);
		if (stored) {
			if (stored.digest !== digest || stored.outcome === "pending") return uncertain();
			if (stored.outcome === "refused") return refuse(stored.reason ?? "dropped");
			return { id, outcome: "replayed" as Outcome, state: state() };
		}
		if (journal.inFlight.has(id)) return uncertain();
		// Reserved before the first await: a concurrent duplicate meets it above.
		journal.inFlight.add(id);
		try {
			const early = spec.gate(ctx, deliverAs);
			if (!isMode(early)) return refuse(early);
			const images = await this.#images(line.attachments);
			if (typeof images === "string") return refuse(images);
			if (text.trim() === "" && images.length === 0) return refuse("empty");

			const record: RequestRecord = { id, digest, outcome: "pending", at: Date.now() };
			// Pending in memory at once: whatever the write does, this id is never sent again here.
			journal.records.set(id, record);
			try {
				await journal.store(ctx, record);
			} catch {
				// The pending record may or may not be on disk: nothing is sent, and the id stays unknown.
				return uncertain();
			}
			// A dialog, collab or another session may have come during the awaits above.
			const late = same() ? spec.gate(ctx, deliverAs) : "instance_changed";
			const stale = spec.stale(early, late);
			if (stale || !isMode(late)) {
				const reason = stale ?? (late as Reason);
				// Nothing was sent, so it is refused even if its record cannot be written.
				await journal.store(ctx, { ...record, outcome: "refused", reason, at: Date.now() }).catch(() => {});
				return refuse(reason);
			}
			const mode: Mode = late;
			const content: Content =
				images.length === 0 ? text : [...(text === "" ? [] : [{ type: "text" as const, text }]), ...images];
			const waits = profile === "BASIC" && mode === "prompt";
			if (waits) this.#basicWaiting.set(text.trim(), id);
			const settled: Settled = this.#pi
				.sendUserMessage(content, mode === "prompt" ? { requestId: id } : { deliverAs: mode, requestId: id })
				.then(
					() => "resolved" as const,
					(error: unknown) => (isDropped(error) ? ("dropped" as const) : ("failed" as const)),
				);
			let result: Result;
			if (mode === "prompt") {
				result = await this.#promptResult(id, settled);
				if (waits) this.#basicWaiting.delete(text.trim());
			} else if (profile === "BASIC") {
				// The call resolves once OMP queued the steer, and not before.
				const how = await Promise.race([settled, new Promise<"timeout">(r => setTimeout(() => r("timeout"), this.#options.observeMs ?? 2_000))]);
				result = how === "resolved" ? "accepted" : how === "dropped" ? "dropped" : "uncertain";
				if (result === "accepted") this.#basicSteers.set(id, text);
			} else {
				result = await this.#queuedResult(ctx, id, settled);
			}
			if (result === "uncertain") return uncertain();
			const outcome: Stored = result === "dropped" ? "refused" : result;
			const final: RequestRecord = {
				...record,
				outcome,
				at: Date.now(),
				...(result === "dropped" ? { reason: "dropped" as Reason } : {}),
			};
			try {
				await journal.store(ctx, final);
			} catch {
				// The record stays pending: status says uncertain, never an unrecorded accepted.
				return uncertain();
			}
			return result === "dropped" ? refuse("dropped") : { id, outcome: result as Outcome, state: state() };
		} finally {
			journal.inFlight.delete(id);
		}
	}

	/** A steer or follow-up: accepted once the call resolved and OMP's queue (or the turn) shows the id. */
	async #queuedResult(ctx: ExtensionContext, id: string, settled: Settled): Promise<"accepted" | "dropped" | "uncertain"> {
		const how = await settled;
		if (how !== "resolved") return how === "dropped" ? "dropped" : "uncertain";
		const journal = this.#journal;
		const inQueue = () =>
			journal.queuedSeen.has(id) ||
			journal.endedSeen.has(id) ||
			[...ctx.getQueuedMessages().steering, ...ctx.getQueuedMessages().followUp].some(e => e.requestId === id);
		return (await journal.until(inQueue, this.#options.observeMs ?? 2_000)) ? "accepted" : "uncertain";
	}

	/**
	 * An idle send starts a turn, and its call returns only with that turn:
	 * admitted once the user message reached message_end, accepted if a turn
	 * started meanwhile and it was queued instead.
	 */
	async #promptResult(id: string, settled: Settled): Promise<Result> {
		const journal = this.#journal;
		let how: "resolved" | "dropped" | "failed" | undefined;
		void settled.then(value => {
			how = value;
			journal.wake();
		});
		await journal.until(
			() => journal.endedSeen.has(id) || journal.queuedSeen.has(id) || how !== undefined,
			this.#options.admitMs ?? 12_000,
		);
		if (journal.endedSeen.has(id)) return "admitted";
		if (journal.queuedSeen.has(id)) return "accepted";
		return how === "dropped" ? "dropped" : "uncertain";
	}

	/** Images from Herdline's staging root only, by their real path, within the staging cap. */
	async #images(attachments: unknown): Promise<Image[] | Reason> {
		if (attachments === undefined) return [];
		if (!Array.isArray(attachments)) return "unsupported_type";
		let root: string;
		try {
			root = await fs.promises.realpath(this.#options.stagingRoot);
		} catch {
			return "unsupported_type";
		}
		const images: Image[] = [];
		for (const item of attachments) {
			const { path: file, mimeType } = (item ?? {}) as { path?: unknown; mimeType?: unknown };
			if (typeof file !== "string" || typeof mimeType !== "string" || !IMAGE_TYPES.has(mimeType)) {
				return "unsupported_type";
			}
			let real: string;
			try {
				real = await fs.promises.realpath(file);
			} catch {
				return "unsupported_type";
			}
			if (!real.startsWith(`${root}${path.sep}`)) return "unsupported_type";
			const stat = await fs.promises.stat(real);
			if (!stat.isFile()) return "unsupported_type";
			if (stat.size > IMAGE_LIMIT) return "too_large";
			images.push({ type: "image", data: (await fs.promises.readFile(real)).toString("base64"), mimeType });
		}
		return images;
	}
}

const MAX_JOBS = 32;
const JOB_STATES: Record<string, true> = { running: true, completed: true, failed: true, cancelled: true };

/** Running background jobs (bash/eval/watchers; subagent tasks are already in `subagents[]`). */
function asyncJobs(ctx: ExtensionContext): JobSnapshot[] {
	const fn = (ctx as { getAsyncJobSnapshot?: () => { running?: unknown[] } | null }).getAsyncJobSnapshot;
	if (typeof fn !== "function") return [];
	let snapshot: { running?: unknown[] } | null | undefined;
	try { snapshot = fn.call(ctx); } catch { return []; }
	const running = Array.isArray(snapshot?.running) ? snapshot.running : [];
	const out: JobSnapshot[] = [];
	for (const raw of running) {
		if (out.length >= MAX_JOBS) break;
		if (!raw || typeof raw !== "object") continue;
		const row = raw as Record<string, unknown>;
		const id = typeof row.id === "string" && row.id.trim() !== "" && row.id.length <= 256 ? row.id : undefined;
		const type = typeof row.type === "string" && row.type.trim() !== "" && row.type.length <= 64 ? row.type : undefined;
		const status = typeof row.status === "string" && Object.hasOwn(JOB_STATES, row.status) ? row.status : undefined;
		const label = typeof row.label === "string" ? row.label.slice(0, 256) : undefined;
		const startTime = typeof row.startTime === "number" && Number.isSafeInteger(row.startTime) && row.startTime >= 0 ? row.startTime : undefined;
		if (!id || !type || !status || label === undefined || startTime === undefined) continue;
		// Task subagents are already tracked via `subagents[]` with richer progress; keep bash/eval/watchers here.
		if (type === "task") continue;
		const item: JobSnapshot = { id, type, status, label, startTime };
		if (typeof row.intent === "string" && row.intent.trim() !== "") item.intent = row.intent.slice(0, 256);
		if (typeof row.caption === "string" && row.caption.trim() !== "") item.caption = row.caption.slice(0, 256);
		if (typeof row.endTime === "number" && Number.isSafeInteger(row.endTime) && row.endTime >= 0) item.endTime = row.endTime;
		out.push(item);
	}
	return out;
}
