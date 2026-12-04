/**
 * Pi (`@earendil-works/pi-coding-agent`, which OMP forked) runs the same
 * hook files. Its public extension API is a subset of OMP's, so the hook
 * asks what it was given, and this module fills in only what Pi can supply
 * from its own API; whatever it cannot is simply not offered (the sidecar
 * lists no cap for it):
 *
 * - no `pi.logger`: warnings go nowhere, as a pty owned by Pi's TUI has no
 *   place for them;
 * - `pi.sendUserMessage` returns nothing: its outcome is read from Pi's
 *   `input`, `message_end` and `agent_end` events instead of a promise;
 * - no `ctx.models`: the model registry and the current model stand in, and
 *   the thinking efforts follow Pi's own rule (`getSupportedThinkingLevels`);
 * - no queue list, withdraw, dialog snapshot or session flush: those stay
 *   missing hooks, so Send uses its basic profile.
 *
 * OMP is passed through untouched.
 */
import type { ExtensionAPI, ExtensionContext } from "@oh-my-pi/pi-coding-agent";
import { messageText } from "./ingress-wire";

export type Flavor = "omp" | "pi";

/** OMP's API carries a file `logger` (and `pi`, `typebox`); Pi's has none of them. */
export function flavorOf(pi: ExtensionAPI): Flavor {
	return "logger" in pi && typeof pi.logger === "object" && pi.logger !== null ? "omp" : "pi";
}

type Model = {
	provider: string;
	id: string;
	reasoning?: boolean;
	thinkingLevelMap?: { [level: string]: unknown };
	[key: string]: unknown;
};

/** The effort levels above `off` that [model] takes, by Pi's own rule. */
export function efforts(model: Model): string[] {
	if (!model.reasoning) return [];
	const map = model.thinkingLevelMap ?? {};
	return ["minimal", "low", "medium", "high", "xhigh", "max"].filter(level => {
		const mapped = map[level];
		if (mapped === null) return false;
		return level === "xhigh" || level === "max" ? mapped !== undefined : true;
	});
}

/** One send whose outcome Pi reports only through its events. */
interface Call {
	text: string;
	deliverAs: string | undefined;
	seen: boolean;
	ended: boolean;
	done: () => void;
}

/** Pi's event payloads, as far as this module reads them. */
type InputEvent = { text: string; source?: string; streamingBehavior?: string };
type MessageEvent = { message: { role: string; content?: unknown } };

export interface Compat {
	flavor: Flavor;
	/** The API the hook's modules use. */
	api: ExtensionAPI;
	/** [ctx] as the hook's modules see it. */
	ctx(ctx: ExtensionContext): ExtensionContext;
	/** Pi only: runs a line as the command it names; Pi has no composer to type it into. */
	command?: (text: string) => void;
}

const SAME: Compat["ctx"] = ctx => ctx;

export function adapt(pi: ExtensionAPI): Compat {
	if (flavorOf(pi) === "omp") return { flavor: "omp", api: pi, ctx: SAME };
	const calls = new Set<Call>();
	const on = pi.on.bind(pi) as (name: string, handler: (event: never, ctx: ExtensionContext) => unknown) => unknown;
	const settle = (match: (call: Call) => boolean) => {
		for (const call of [...calls]) if (match(call)) call.done();
	};
	const first = (match: (call: Call) => boolean) => [...calls].find(match);

	// Pi's `input` event comes before it queues or starts anything: the call is known to Pi from here on.
	on("input", ((event: InputEvent, ctx: ExtensionContext) => {
		if (event.source !== "extension") return;
		const call = first(c => !c.seen && c.text === event.text);
		if (!call) return;
		call.seen = true;
		// A steer or follow-up Pi queued: done once its count shows it (or it was already delivered).
		if (call.deliverAs === undefined || event.streamingBehavior === undefined) return;
		const look = (left: number) => {
			let pending = false;
			try {
				pending = ctx.hasPendingMessages();
			} catch {
				// The session was replaced meanwhile: the call stays unresolved and its sender times out.
				return;
			}
			if (call.ended || pending) call.done();
			else if (left > 0) setTimeout(() => look(left - 1), 10);
		};
		setTimeout(() => look(20), 0);
	}) as never);
	// The user message reached the session: a steer or follow-up is delivered, an idle prompt is under way.
	on("message_end", ((event: MessageEvent) => {
		if (event.message.role !== "user") return;
		const text = messageText(event.message.content).trim();
		const call = first(c => !c.ended && c.text.trim() === text);
		if (!call) return;
		call.ended = true;
		if (call.deliverAs !== undefined) call.done();
	}) as never);
	// Pi's prompt call returns with its turn, as OMP's does.
	on("agent_end", (() => settle(c => c.deliverAs === undefined && (c.seen || c.ended))) as never);
	on("session_shutdown", (() => settle(() => true)) as never);

	const names = () => new Set(pi.getCommands().map(command => command.name));
	const api = Object.create(pi, {
		logger: { value: { warn: () => {}, debug: () => {}, error: () => {} } },
		sendUserMessage: {
			value: (content: Parameters<ExtensionAPI["sendUserMessage"]>[0], options?: { deliverAs?: string }) => {
				const text = messageText(content);
				const { promise, resolve } = Promise.withResolvers<void>();
				const call: Call = { text, deliverAs: options?.deliverAs, seen: false, ended: false, done: () => {} };
				call.done = () => {
					calls.delete(call);
					resolve();
				};
				calls.add(call);
				// A slash command a Pi session knows runs as that command (otherwise it is plain text, as typed text would be).
				const command = text.startsWith("/") && names().has(text.slice(1).split(/\s/, 1)[0] ?? "");
				try {
					pi.sendUserMessage(content, {
						...(options?.deliverAs ? { deliverAs: options.deliverAs as "steer" | "followUp" } : {}),
						...(command ? { expandPromptTemplates: true } : {}),
					});
				} catch (error) {
					calls.delete(call);
					return Promise.reject(error);
				}
				return promise;
			},
		},
	}) as ExtensionAPI;

	const ctx = (base: ExtensionContext): ExtensionContext => {
		if ("models" in base) return base;
		const registry = base.modelRegistry;
		const scoped = () => base.scopedModels.map(entry => entry.model);
		const list = () => (base.scopedModels.length > 0 ? scoped() : registry.getAvailable());
		const models = {
			list,
			// Decorated for the control requests: what thinking levels the current model takes.
			current: () => {
				const model = base.model as Model | undefined;
				return model && { ...model, thinking: { efforts: efforts(model) } };
			},
		};
		return Object.create(base, { models: { value: models } }) as ExtensionContext;
	};
	// Pi expands a command in a user message only when told to: an extension command then runs at once.
	const command = (text: string) => void pi.sendUserMessage(text, { expandPromptTemplates: true } as never);
	return { flavor: "pi", api, ctx, command };
}
