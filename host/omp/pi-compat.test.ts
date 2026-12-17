import { afterEach, expect, test } from "bun:test";
import * as fs from "node:fs";
import * as os from "node:os";
import * as path from "node:path";
import type { ExtensionAPI, ExtensionContext } from "@oh-my-pi/pi-coding-agent";
import { install } from "./herdline-ingress";
import { messageText } from "./ingress-wire";
import { ID, OTHER } from "./test-fakes";

/** What Pi's extension API is, as far as Herdline reads it: no logger, no queue, no models, a void send. */
const MODELS = [
	{ provider: "mock", id: "fast", name: "Fast", contextWindow: 1000, reasoning: false, cost: { input: 1, output: 2 } },
	{ provider: "mock", id: "deep", name: "Deep", contextWindow: 9000, reasoning: true, thinkingLevelMap: { minimal: null, xhigh: "x" }, cost: { input: 3, output: 4 } },
];

type Handler = (event: unknown, ctx: unknown) => unknown;
const cleanup: (() => Promise<void>)[] = [];
afterEach(async () => {
	for (const done of cleanup.splice(0)) await done();
});

async function setup() {
	const root = fs.mkdtempSync(path.join(os.tmpdir(), "hp-"));
	fs.mkdirSync(path.join(root, "run"), { mode: 0o700 });
	fs.mkdirSync(path.join(root, "staging"));
	const handlers = new Map<string, Handler[]>();
	const fire = (name: string, event: unknown) => Promise.all((handlers.get(name) ?? []).map(h => h(event, ctx)));
	const entries: { type: string; customType?: string; data?: unknown }[] = [];
	const state = { idle: true, pending: 0, model: MODELS[0], thinking: "off", sent: [] as { content: unknown; options: unknown }[], aborts: 0 };
	// What Pi does with a call: by default it takes it as typed (an idle turn or a queued steer).
	const pi = {
		on: (name: string, handler: Handler) => handlers.set(name, [...(handlers.get(name) ?? []), handler]),
		appendEntry: (customType: string, data: unknown) => entries.push({ type: "custom", customType, data }),
		sendUserMessage: (content: unknown, options: { deliverAs?: string; expandPromptTemplates?: boolean } = {}) => {
			state.sent.push({ content, options });
			// A command Pi runs at once: no turn, no queue.
			if (options.expandPromptTemplates) return;
			const text = messageText(content);
			void (async () => {
				await fire("input", { text, source: "extension", streamingBehavior: state.idle ? undefined : options.deliverAs });
				if (state.idle) {
					state.idle = false;
					await fire("message_end", { message: { role: "user", content: typeof content === "string" ? [{ type: "text", text }] : content } });
				} else state.pending++;
			})();
		},
		getCommands: () => [
			{ name: "review", description: "Review", source: "prompt" },
			{ name: "hello", description: "Say hello", source: "extension" },
		],
		setModel: async (model: (typeof MODELS)[number]) => ((state.model = model), true),
		getThinkingLevel: () => state.thinking,
		setThinkingLevel: (level: string) => void (state.thinking = level),
	};
	const dialogs: { first: unknown; signal?: AbortSignal; finish: (value: unknown) => void }[] = [];
	const ui = {
		select: (title: string, options: string[], opts: { signal?: AbortSignal } = {}) =>
			new Promise(finish => {
				dialogs.push({ first: [title, options], signal: opts.signal, finish });
				opts.signal?.addEventListener("abort", () => finish(undefined));
			}),
	};
	const ctx = {
		hasUI: true,
		ui,
		sessionManager: { getSessionId: () => "s1", getSessionFile: () => "/home/u/.pi/agent/sessions/s1.jsonl", getEntries: () => entries },
		isIdle: () => state.idle,
		abort: () => ((state.aborts += 1), (state.idle = true)),
		hasPendingMessages: () => state.pending > 0,
		getContextUsage: () => ({ tokens: 10, contextWindow: 1000, percent: 1 }),
		get model() {
			return state.model;
		},
		scopedModels: [],
		modelRegistry: { getAvailable: () => MODELS },
	};
	const ingress = install(pi as unknown as ExtensionAPI, { runtimeDir: path.join(root, "run"), stagingRoot: path.join(root, "staging"), pid: 4242, observeMs: 200, admitMs: 300 });
	await ingress.publish(ctx as unknown as ExtensionContext);
	cleanup.push(async () => {
		await ingress.unpublish();
		fs.rmSync(root, { recursive: true, force: true });
	});
	const sidecar = JSON.parse(fs.readFileSync(ingress.sidecar as string, "utf8"));
	const instance = { sessionId: sidecar.sessionId, sessionFile: sidecar.sessionFile, pid: sidecar.pid, nonce: sidecar.nonce };
	const ask = (fields: { [key: string]: unknown }, id = OTHER) =>
		ingress.handle({ v: 1, id, instance, ...fields }) as Promise<{ [key: string]: unknown }>;
	const staging = path.join(root, "staging");
	return { ingress, state, staging, sidecar, instance, ask, fire, dialogs, ctx: ctx as unknown as ExtensionContext & typeof ctx };
}

test("pi's sidecar offers exactly what its API supports", async () => {
	const s = await setup();
	expect(s.sidecar.caps).toEqual(["send_basic", "steer_basic", "commands", "models", "set_model", "set_thinking", "context", "ask_dialogs", "ask_answer", "ask_cancel", "run_command"]);
	expect(s.sidecar.ops).toEqual(["abort"]);
	expect(s.sidecar.unsupported).toContain("getQueuedMessages");
});

test("an idle send reaches pi without a request id, and is admitted once its message ended", async () => {
	const s = await setup();
	const reply = await s.ask({ op: "send_basic", text: "hello", deliverAs: "auto" }, ID);
	expect(reply).toMatchObject({ id: ID, outcome: "admitted" });
	expect(s.state.sent).toEqual([{ content: "hello", options: {} }]);
	// Asked again with the same id, it is answered from the record and never sent twice.
	expect(await s.ask({ op: "send_basic", text: "hello", deliverAs: "auto" }, ID)).toMatchObject({ outcome: "replayed" });
	expect(s.state.sent).toHaveLength(1);
});

test("a staged photo goes to pi as an image part with its text, and a photo alone is admitted too", async () => {
	const s = await setup();
	const photo = path.join(s.staging, "a.png");
	fs.writeFileSync(photo, "png-bytes");
	const image = { type: "image", data: Buffer.from("png-bytes").toString("base64"), mimeType: "image/png" };
	const attachments = [{ path: photo, mimeType: "image/png" }];
	expect(await s.ask({ op: "send_basic", text: "look", deliverAs: "auto", attachments }, ID)).toMatchObject({ outcome: "admitted" });
	expect(s.state.sent[0]).toEqual({ content: [{ type: "text", text: "look" }, image], options: {} });
	s.state.idle = true;
	expect(await s.ask({ op: "send_basic", text: "", deliverAs: "auto", attachments })).toMatchObject({ outcome: "admitted" });
	expect(s.state.sent[1]).toEqual({ content: [image], options: {} });
});

test("a photo outside Herdline's staging root is refused and never reaches pi", async () => {
	const s = await setup();
	const outside = path.join(os.tmpdir(), `hp-outside-${process.pid}.png`);
	fs.writeFileSync(outside, "x");
	cleanup.push(async () => fs.rmSync(outside, { force: true }));
	const reply = await s.ask({ op: "send_basic", text: "x", deliverAs: "auto", attachments: [{ path: outside, mimeType: "image/png" }] });
	expect(reply).toMatchObject({ outcome: "refused", reason: "unsupported_type" });
	expect(s.state.sent).toEqual([]);
});

test("a send while pi works is a steer, accepted once pi shows it pending", async () => {
	const s = await setup();
	s.state.idle = false;
	const reply = await s.ask({ op: "send_basic", text: "steer me", deliverAs: "steer" }, ID);
	// The basic profile lists the steers it sent itself until pi shows them in the session.
	expect(reply).toMatchObject({ id: ID, outcome: "accepted", state: { idle: false, queued: [{ requestId: ID, text: "steer me", queue: "steering" }] } });
	expect(s.state.sent).toEqual([{ content: "steer me", options: { deliverAs: "steer" } }]);
	// A prompt into a working agent is refused, as the basic profile says.
	expect(await s.ask({ op: "send_basic", text: "x", deliverAs: "prompt" })).toMatchObject({ outcome: "refused", reason: "agent_working" });
});

test("a steer pi never reports is uncertain, not accepted", async () => {
	const s = await setup();
	s.state.idle = false;
	s.ctx.hasPendingMessages = () => false;
	s.ctx.isIdle = () => false;
	expect(await s.ask({ op: "send_basic", text: "lost", deliverAs: "steer" })).toMatchObject({ outcome: "uncertain" });
});

test("stop goes through pi's own abort for this instance only, and the full queue ops stay unsupported", async () => {
	const s = await setup();
	s.state.idle = false;
	expect(await s.ingress.handle({ v: 1, id: ID, op: "abort", instance: { ...s.instance, nonce: "other" } })).toBeUndefined();
	expect(s.state.aborts).toBe(0);
	expect(await s.ask({ op: "abort" })).toMatchObject({ aborted: true, state: { queued: [] } });
	expect(s.state.aborts).toBe(1);
	expect(await s.ask({ op: "abort" })).toMatchObject({ aborted: false });
	expect(await s.ask({ op: "withdraw" })).toBeUndefined();
	expect(await s.ask({ op: "dialogs" })).toBeUndefined();
});

test("models, thinking and context come from pi's registry, current model and levels", async () => {
	const s = await setup();
	expect(await s.ask({ op: "models" })).toMatchObject({
		ok: true,
		current: { provider: "mock", id: "fast" },
		levels: [],
		total: 2,
		items: [{ id: "fast", contextWindow: 1000 }, { id: "deep", reasoning: true, cost: { input: 3, output: 4 } }],
	});
	expect(await s.ask({ op: "set_model", provider: "mock", model: "deep" })).toEqual({ id: OTHER, ok: true });
	// Pi's own rule: minimal is masked out of this model, xhigh is mapped in.
	expect(await s.ask({ op: "models" })).toMatchObject({ current: { id: "deep" }, levels: ["off", "auto", "low", "medium", "high", "xhigh"] });
	expect(await s.ask({ op: "set_thinking", level: "xhigh" })).toMatchObject({ ok: true, thinking: "xhigh" });
	expect(await s.ask({ op: "set_thinking", level: "minimal" })).toMatchObject({ ok: false, reason: "bad_level" });
	expect(await s.ask({ op: "context" })).toMatchObject({ ok: true, context: { tokens: 10, contextWindow: 1000 } });
	expect(await s.ask({ op: "commands" })).toMatchObject({ ok: true, commands: [{ name: "review", source: "prompt" }, { name: "hello", source: "extension" }] });
});

test("run_command: pi runs an extension command through its own expansion, and leaves the rest to the pane", async () => {
	const s = await setup();
	expect(await s.ask({ op: "run_command", name: "hello", args: "there" })).toEqual({ id: OTHER, ok: true });
	expect(s.state.sent).toEqual([{ content: "/hello there", options: { expandPromptTemplates: true } }]);
	// A prompt command or a built-in is not Pi's to run from here: the pane takes it, as with an older hook.
	expect(await s.ask({ op: "run_command", name: "review" })).toEqual({ id: OTHER, ok: false, reason: "unsupported" });
	expect(await s.ask({ op: "run_command", name: "compact" })).toEqual({ id: OTHER, ok: false, reason: "unsupported" });
	expect(await s.ask({ op: "run_command", name: "nothing" })).toEqual({ id: OTHER, ok: false, reason: "unknown_command" });
	expect(s.state.sent).toHaveLength(1);
});

test("a select dialog an extension opens is answered from the phone, and closes the terminal's", async () => {
	const s = await setup();
	const open = s.ctx.ui.select("Allow rm?", ["Yes", "No"], {}) as Promise<unknown>;
	const listed = await s.ask({ op: "ask_dialogs" });
	expect(listed).toMatchObject({ ok: true, dialogs: [{ questions: [{ id: "q", question: "Allow rm?", options: [{ label: "Yes" }, { label: "No" }] }] }] });
	// A send waits while it is open: the answer is the dialog's, not a prompt.
	expect(await s.ask({ op: "send_basic", text: "hi", deliverAs: "auto" })).toMatchObject({ outcome: "refused", reason: "dialog_open" });
	const dialog = (listed.dialogs as { id: string }[])[0]?.id;
	expect(await s.ask({ op: "ask_answer", dialog, answers: [{ id: "q", selected: ["Maybe"] }] })).toMatchObject({ ok: false, reason: "bad_answer" });
	expect(await s.ask({ op: "ask_answer", dialog, answers: [{ id: "q", selected: ["No"] }] })).toEqual({ id: OTHER, ok: true });
	expect(await open).toBe("No");
	expect(s.dialogs[0]?.signal?.aborted).toBe(true);
});

test("the identity hook labels a pi terminal as pi, and draws no OMP status", async () => {
	const dir = fs.mkdtempSync(path.join(os.tmpdir(), "hc-"));
	const log = path.join(dir, "labels.log");
	fs.writeFileSync(path.join(dir, "herdr-core"), `#!/bin/sh\nprintf '%s\\n' "$*" >> '${log}'\n`, { mode: 0o755 });
	const env = { PATH: process.env.PATH, HC_TERMINAL_ID: process.env.HC_TERMINAL_ID, OWNER: process.env.HERDLINE_TERMINAL_OWNER };
	process.env.PATH = `${dir}:${env.PATH}`;
	process.env.HC_TERMINAL_ID = "t9";
	delete process.env.HERDLINE_TERMINAL_OWNER;
	cleanup.push(async () => {
		process.env.PATH = env.PATH;
		if (env.HC_TERMINAL_ID === undefined) delete process.env.HC_TERMINAL_ID;
		else process.env.HC_TERMINAL_ID = env.HC_TERMINAL_ID;
		if (env.OWNER === undefined) delete process.env.HERDLINE_TERMINAL_OWNER;
		else process.env.HERDLINE_TERMINAL_OWNER = env.OWNER;
		fs.rmSync(dir, { recursive: true, force: true });
	});
	const handlers = new Map<string, Handler>();
	// Pi's API: no logger.
	const { default: herdlineCore } = await import("./herdline-core");
	herdlineCore({ on: (name: string, handler: Handler) => handlers.set(name, handler) } as unknown as ExtensionAPI);
	const ctx = { sessionManager: { getSessionFile: () => "/h/.pi/agent/sessions/p.jsonl", getSessionId: () => "p" }, isIdle: () => true };
	await handlers.get("session_start")?.({}, ctx);
	expect(fs.readFileSync(log, "utf8")).toContain("herdline.agent=pi herdline.session_file=/h/.pi/agent/sessions/p.jsonl");
	await handlers.get("session_shutdown")?.({}, ctx);
});
