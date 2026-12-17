import * as fs from "node:fs";
import * as os from "node:os";
import * as path from "node:path";
import type { ExtensionAPI, ExtensionContext } from "@oh-my-pi/pi-coding-agent";
import { CUSTOM_TYPE, install } from "./herdline-ingress";

/** Test doubles for an OMP session as the ingress extension sees it. Not installed on hosts. */

export const PID = 4242;
export const ID = "0f8e7c1a-2b3d-4e5f-8a9b-0c1d2e3f4a5b";
export const OTHER = "1a2b3c4d-5e6f-4a8b-9c0d-1e2f3a4b5c6d";

export class PromptDroppedError extends Error {
	override name = "PromptDroppedError";
}

export type Entry = { type: string; customType?: string; data?: unknown };
type QueueEntry = { text: string; requestId?: string };
type Sent = { content: unknown; options: { deliverAs?: string; requestId?: string } };

/** An OMP session as the extension sees it through the public API, recording what it is asked. */
export function fakeOmp(options: { hooks?: boolean; control?: boolean; ask?: boolean; live?: boolean; entries?: Entry[] } = {}) {
	const handlers = new Map<string, ((event: unknown, ctx: unknown) => unknown)[]>();
	const bus = new Map<string, Set<(data: unknown) => void>>();
	const events = {
		on(channel: string, listener: (data: unknown) => void) {
			const listeners = bus.get(channel) ?? new Set<(data: unknown) => void>();
			bus.set(channel, listeners);
			listeners.add(listener);
			return () => { listeners.delete(listener); };
		},
		emit(channel: string, data: unknown) { for (const listener of bus.get(channel) ?? []) listener(data); },
	};
	const log: string[] = [];
	const entries: Entry[] = [...(options.entries ?? [])];
	const sent: Sent[] = [];
	const queue = { steering: [] as QueueEntry[], followUp: [] as QueueEntry[], liveSteered: 0 };
	const omp = {
		idle: false,
		dialogOpen: false,
		collab: false as boolean | "throw" | "missing",
		dialogs: [] as unknown[],
		// The composer's text, and what Enter does with it: OMP's input event, then its own dispatch.
		editor: "",
		pressed: [] as string[],
		// False: the Enter never reaches OMP's submit path.
		takesEnter: true,
		submitted: [] as string[],
		submits: [] as { dialogId: string; answer: unknown }[],
		// Runs inside each flush, after it logged: a test can fail it or change the world meanwhile.
		onFlush: (): void => {},
		// What sendUserMessage does with a call; by default OMP queues it and reports the queue.
		onSend: (call: Sent): Promise<void> => {
			const entry = { text: String(call.content), requestId: call.options.requestId };
			if (call.options.deliverAs === "followUp") queue.followUp.push(entry);
			else queue.steering.push(entry);
			fire("queue_update", { ...queue });
			return Promise.resolve();
		},
	};
	const fire = (name: string, event: unknown, as: unknown = ctx) =>
		Promise.all((handlers.get(name) ?? []).map(handler => handler(event, as)));
	const registeredCommands = new Map<string, (args: string, ctx: unknown) => unknown>();
	const pi = {
		events,
		on: (name: string, handler: (event: unknown, ctx: unknown) => unknown) => {
			handlers.set(name, [...(handlers.get(name) ?? []), handler]);
		},
		registerCommand: (name: string, spec: { handler: (args: string, ctx: unknown) => unknown }) => {
			registeredCommands.set(name, spec.handler);
		},
		appendEntry: (customType: string, data: unknown) => {
			log.push(`append:${(data as { outcome: string }).outcome}`);
			entries.push({ type: "custom", customType, data });
		},
		sendUserMessage: (content: unknown, options: Sent["options"]) => {
			log.push("send");
			const call = { content, options };
			sent.push(call);
			return omp.onSend(call);
		},
		logger: { warn: () => {}, debug: () => {} },
	} as { [key: string]: unknown };
	// The terminal's dialogs: each waits for `finish`, or for its signal, which closes it with no answer.
	const native: { call: string; first: unknown; signal?: AbortSignal; abandon?: () => void; finish: (r: unknown) => void }[] = [];
	const dialogCall = (call: string) => (first: unknown, o: { signal?: AbortSignal; onAbandon?: () => void } = {}) =>
		new Promise(resolve => {
			native.push({ call, first, signal: o.signal, abandon: o.onAbandon, finish: resolve });
			o.signal?.addEventListener("abort", () => resolve(undefined));
		});
	const MODELS = [
		{ provider: "anthropic", id: "opus", name: "Opus", contextWindow: 200000, reasoning: true, cost: { input: 15, output: 75 }, thinking: { efforts: ["low", "high"] } },
		{ provider: "local", id: "tiny", name: "Tiny", contextWindow: 8000, reasoning: false, cost: undefined },
	];
	const control = { model: MODELS[0], thinking: "low", usage: { tokens: 1000, contextWindow: 200000, percent: 0.5 } as unknown, hasKey: true };
	if (options.control !== false) {
		pi.getCommands = () => [
			{ name: "review", description: "Review code", source: "prompt", argumentHint: "<files>" },
			{ name: "deploy", source: "mystery" },
		];
		pi.setModel = async (model: (typeof MODELS)[number]) => {
			if (!control.hasKey) return false;
			control.model = model;
			return true;
		};
		pi.getThinkingLevel = () => control.thinking;
		pi.setThinkingLevel = (level: string) => {
			control.thinking = level;
		};
	}
	const ui: { [key: string]: unknown } = {
		hasOpenDialog: () => omp.dialogOpen,
		setEditorText: (text: string) => {
			omp.editor = text;
		},
		getEditorText: () => omp.editor,
	};
	const navigated: string[] = [];
	const press = (data: string) => {
		omp.pressed.push(data);
		if (data !== "\r" || !omp.takesEnter) return;
		const text = omp.editor;
		omp.editor = "";
		omp.submitted.push(text);
		queueMicrotask(() => {
			void fire("input", { type: "input", text, source: "interactive" });
			if (text.startsWith("/")) {
				const space = text.indexOf(" ");
				const name = space < 0 ? text.slice(1) : text.slice(1, space);
				const args = space < 0 ? "" : text.slice(space + 1);
				const handler = registeredCommands.get(name);
				if (handler) {
					void handler(args, {
						...ctx,
						navigateTree: async (entryId: string) => {
							navigated.push(entryId);
							return { cancelled: false };
						},
					});
				}
			}
		});
	};
	const sessionEntries = new Map<string, { type: string; id: string; message?: { role: string } }>([
		["u1", { type: "message", id: "u1", message: { role: "user" } }],
		["a1", { type: "message", id: "a1", message: { role: "assistant" } }],
	]);
	const sessionManager: { [key: string]: unknown } = {
		getSessionId: () => "s1",
		getSessionFile: () => "/home/u/.omp/sessions/s1.jsonl",
		getEntries: () => entries,
		getEntry: (id: string) => sessionEntries.get(id),
		ensureOnDisk: async () => {
			log.push("disk");
		},
	};
	const ctx: { [key: string]: unknown } = {
		sessionManager,
		isIdle: () => omp.idle,
		// OMP's own abort is older than the endpoint's hooks: every OMP has it.
		abort: () => {
			log.push("abort");
			omp.idle = true;
		},
	};
	// Opt-in: only an OMP with Live voice has `startLive`.
	const live = { calls: [] as { sdpOffer: string; voice?: string; onPhase(p: string): void; onTranscript(t: unknown): void; onEnd(e?: Error): void }[], stops: 0, fail: undefined as string | undefined, stopFails: false };
	if (options.live) {
		ctx.startLive = async (o: (typeof live.calls)[number]) => {
			if (live.fail) throw new Error(live.fail);
			live.calls.push(o);
			return {
				sdpAnswer: "v=0 answer",
				voice: o.voice ?? "marin",
				stop: async () => {
					live.stops++;
					if (live.stopFails) throw new Error("boom");
				},
			};
		};
	}
	// OMP's UI: the handler context sees it through a proxy of the one object the tools use.
	ctx.hasUI = true;
	ctx.mode = "tui";
	if (options.ask !== false) {
		Object.assign(ui, { formDialog: dialogCall("form"), askDialog: dialogCall("ask"), approve: dialogCall("approve"), declinableFormDialog: dialogCall("declinable") });
		// An extension's dialogs take their options third: (title, options | message | placeholder | prefill, options).
		for (const call of ["select", "confirm", "input", "editor"]) {
			ui[call] = (first: unknown, _second: unknown, o: { signal?: AbortSignal; onAbandon?: () => void } = {}) => dialogCall(call)(first, o);
		}
	} else if (options.ask === false) {
		// A UI whose dialogs are getters, as an RPC host's: nothing to wrap.
	}
	ctx.ui = new Proxy(Object.assign(Object.create(ui), { setWidget: () => {} }), {});
	if (options.control !== false) {
		ctx.models = { list: () => MODELS, current: () => control.model };
		ctx.getContextUsage = () => control.usage;
	}
	if (options.hooks !== false) {
		ctx.getQueuedMessages = () => ({ ...queue });
		ctx.withdrawQueuedMessage = (requestId: string) => {
			const before = queue.steering.length;
			queue.steering = queue.steering.filter(entry => entry.requestId !== requestId);
			return queue.steering.length < before;
		};
		ui.getOpenDialogs = () => omp.dialogs;
		ui.submitDialog = (dialogId: string, answer: unknown) => {
			omp.submits.push({ dialogId, answer });
			return dialogId === "d1" ? "submitted" : "not_open";
		};
		sessionManager.flush = async () => {
			log.push("flush");
			omp.onFlush();
		};
	}
	Object.defineProperty(ctx, "isCollabSession", {
		get: () => (omp.collab === "missing" || options.hooks === false ? undefined : () => {
			if (omp.collab === "throw") throw new Error("CollabStateUnknown");
			return omp.collab;
		}),
		enumerable: true,
		configurable: true,
	});
	return {
		omp,
		live,
		control,
		native,
		ui,
		press,
		navigated,
		pi: pi as unknown as ExtensionAPI,
		ctx: ctx as unknown as ExtensionContext,
		log,
		entries,
		sent,
		queue,
		fire,
	};
}

export const cleanup: (() => Promise<void>)[] = [];

export async function setup(options: { hooks?: boolean; control?: boolean; ask?: boolean; live?: boolean; entries?: Entry[] } = {}) {
	const root = fs.mkdtempSync(path.join(os.tmpdir(), "hi-"));
	const runtimeDir = path.join(root, "run");
	const stagingRoot = path.join(root, "staging");
	fs.mkdirSync(runtimeDir, { mode: 0o700 });
	fs.mkdirSync(stagingRoot, { recursive: true });
	const fake = fakeOmp(options);
	const ingress = install(fake.pi, { runtimeDir, stagingRoot, pid: PID, observeMs: 50, admitMs: 200, press: fake.press, commandMs: 100 });
	await ingress.publish(fake.ctx);
	cleanup.push(async () => {
		await ingress.unpublish();
		fs.rmSync(root, { recursive: true, force: true });
	});
	const sidecar = ingress.sidecar ? JSON.parse(fs.readFileSync(ingress.sidecar, "utf8")) : undefined;
	const instance = sidecar && {
		sessionId: sidecar.sessionId,
		sessionFile: sidecar.sessionFile,
		pid: sidecar.pid,
		nonce: sidecar.nonce,
	};
	const send = (fields: { [key: string]: unknown } = {}) =>
		ingress.handle({ v: 1, id: ID, instance, text: "hello", deliverAs: "auto", ...fields }) as Promise<{
			[key: string]: unknown;
		}>;
	const ask = (fields: { [key: string]: unknown }, as: unknown = instance, id: string = OTHER) =>
		ingress.handle({ v: 1, id, instance: as, ...fields }) as Promise<{ [key: string]: unknown }>;
	return { ...fake, ingress, root, runtimeDir, stagingRoot, sidecar, instance, send, ask };
}

export function recorded(entries: Entry[]) {
	return entries.filter(entry => entry.customType === CUSTOM_TYPE).map(entry => entry.data as { [key: string]: unknown });
}

