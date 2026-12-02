/**
 * The durable side of a request: its record in the session, the ids in
 * flight, and what OMP's queue and message events have shown of each id.
 */
import type { ExtensionAPI, ExtensionContext } from "@oh-my-pi/pi-coding-agent";
import { CUSTOM_TYPE, type Published, type RequestRecord } from "./ingress-wire";

export class Journal {
	readonly #pi: ExtensionAPI;
	readonly #current: () => Published | undefined;
	readonly records = new Map<string, RequestRecord>();
	/** Request ids with a send or a late record in progress: one at a time per id. */
	readonly inFlight = new Set<string>();
	// Request ids seen in OMP's queue or at their message_end, for the sends waiting on them.
	readonly queuedSeen = new Set<string>();
	readonly endedSeen = new Set<string>();
	readonly #waiters = new Set<() => void>();

	constructor(pi: ExtensionAPI, current: () => Published | undefined) {
		this.#pi = pi;
		this.#current = current;
	}

	/**
	 * Appends [record] and fences it: `ensureOnDisk`, then `flush`, so the
	 * session file holds it if OMP crashes (not if the machine loses power:
	 * no fsync is claimed). Only then does it count here, so nothing is
	 * answered or sent on a record that may not be there.
	 */
	async store(ctx: ExtensionContext, record: RequestRecord): Promise<void> {
		this.#pi.appendEntry(CUSTOM_TYPE, record);
		// An OMP without the flush hook (public 19.4) appends the entry and persists it in its own time.
		await ctx.sessionManager.ensureOnDisk?.();
		await ctx.sessionManager.flush?.();
		this.records.set(record.id, record);
	}

	/** The records this session already holds: a restart answers from them, never by sending again. */
	rebuild(ctx: ExtensionContext): void {
		this.records.clear();
		for (const entry of ctx.sessionManager.getEntries()) {
			if (entry.type !== "custom" || entry.customType !== CUSTOM_TYPE) continue;
			const data = entry.data as Partial<RequestRecord> | undefined;
			if (typeof data?.id !== "string" || typeof data.digest !== "string") continue;
			if (data.outcome !== "pending" && data.outcome !== "accepted" && data.outcome !== "admitted" && data.outcome !== "refused") {
				continue;
			}
			this.records.set(data.id, {
				id: data.id,
				digest: data.digest,
				outcome: data.outcome,
				at: typeof data.at === "number" ? data.at : 0,
				...(typeof data.reason === "string" ? { reason: data.reason } : {}),
			});
		}
	}

	/** Wakes the sends waiting on a queue or message event. */
	wake(): void {
		for (const wake of this.#waiters) wake();
	}

	/** OMP's queue held [requestId]. */
	queued(requestId: string): void {
		this.#seen(this.queuedSeen, requestId, "accepted");
	}

	/** A user message with [requestId] reached message_end: the one Herdline sent with this id is in the session. */
	ended(requestId: string): void {
		this.#seen(this.endedSeen, requestId, "admitted");
	}

	#seen(set: Set<string>, requestId: string, late: "accepted" | "admitted"): void {
		set.add(requestId);
		this.wake();
		// A send that already answered uncertain becomes known here, for Check; held
		// like a send so no second upgrade or send runs beside it.
		const record = this.records.get(requestId);
		const published = this.#current();
		if (record?.outcome !== "pending" || this.inFlight.has(requestId) || !published) return;
		this.inFlight.add(requestId);
		this.store(published.ctx, { ...record, outcome: late, at: Date.now() })
			.catch((error: unknown) => {
				// Still pending, so still uncertain: a receipt is never upgraded without its record.
				this.#pi.logger.warn("herdline-ingress: late outcome not recorded", { requestId, error: String(error) });
			})
			.finally(() => this.inFlight.delete(requestId));
	}

	/** Waits until [done] holds, re-checked on every queue or message event, or [ms] passed. */
	until(done: () => boolean, ms: number): Promise<boolean> {
		if (done()) return Promise.resolve(true);
		const { promise, resolve } = Promise.withResolvers<boolean>();
		const wake = () => {
			if (done()) finish(true);
		};
		const finish = (value: boolean) => {
			clearTimeout(timer);
			this.#waiters.delete(wake);
			resolve(value);
		};
		const timer = setTimeout(() => finish(done()), ms);
		this.#waiters.add(wake);
		return promise;
	}
}
