import { afterEach, describe, expect, test } from "bun:test";
import * as fs from "node:fs";
import * as net from "node:net";
import * as os from "node:os";
import * as path from "node:path";
import type { ExtensionContext } from "@oh-my-pi/pi-coding-agent";
import { CUSTOM_TYPE, DIR_NAME, install, ownsRole } from "./herdline-ingress";
import { ID, OTHER, PID, PromptDroppedError, cleanup, fakeOmp, recorded, setup } from "./test-fakes";

afterEach(async () => {
	for (const done of cleanup.splice(0)) await done();
});

test("a subagent session in the same process publishes no endpoint of its own", async () => {
	const s = await setup();
	const sub = {
		...s.ctx,
		agent: { kind: "sub", id: "0-Designer", name: "task", depth: 1 },
		sessionManager: { getSessionId: () => "s2", getSessionFile: () => "/home/u/.omp/sessions/s1/Designer.jsonl" },
	};
	await s.fire("session_start", {}, sub);
	expect(fs.readdirSync(path.join(s.runtimeDir, DIR_NAME)).filter(name => name.endsWith(".json"))).toEqual(["s1-4242.json"]);
	expect(s.sidecar.sessionId).toBe("s1");
});

describe("the refuse order", () => {
	test("a changed instance is refused before anything, even a known id", async () => {
		const s = await setup();
		expect((await s.send()).outcome).toBe("accepted");
		const reply = await s.send({ instance: { ...s.instance, nonce: "other" } });
		expect(reply).toMatchObject({ outcome: "refused", reason: "instance_changed" });
		expect(s.sent).toHaveLength(1);
	});

	test("an open dialog refuses before collab, and nothing is recorded or sent", async () => {
		const s = await setup();
		s.omp.dialogOpen = true;
		s.omp.collab = true;
		expect(await s.send()).toMatchObject({ outcome: "refused", reason: "dialog_open" });
		s.omp.dialogOpen = false;
		expect(await s.send()).toMatchObject({ outcome: "refused", reason: "collab" });
		expect(s.sent).toHaveLength(0);
		expect(recorded(s.entries)).toHaveLength(0);
	});

	test("a collab state OMP cannot tell refuses each request, never the whole endpoint", async () => {
		const s = await setup();
		s.omp.collab = "throw";
		expect(await s.send()).toMatchObject({ outcome: "refused", reason: "collab_state_unknown" });
		s.omp.collab = "missing";
		expect(await s.send()).toMatchObject({ outcome: "refused", reason: "collab_state_unknown" });
		expect(s.sidecar.unsupported).toBeUndefined();
		s.omp.collab = false;
		expect((await s.send()).outcome).toBe("accepted");
	});

	test("files that are not staged images, or nothing at all, are refused", async () => {
		const s = await setup();
		const outside = path.join(s.root, "outside.png");
		fs.writeFileSync(outside, "png");
		const link = path.join(s.stagingRoot, "link.png");
		fs.symlinkSync(outside, link);
		const pdf = path.join(s.stagingRoot, "a.pdf");
		fs.writeFileSync(pdf, "pdf");
		expect(await s.send({ attachments: [{ path: link, mimeType: "image/png" }] })).toMatchObject({
			outcome: "refused",
			reason: "unsupported_type",
		});
		expect(await s.send({ attachments: [{ path: pdf, mimeType: "application/pdf" }] })).toMatchObject({
			reason: "unsupported_type",
		});
		expect(await s.send({ text: "  " })).toMatchObject({ outcome: "refused", reason: "empty" });
		expect(s.sent).toHaveLength(0);
	});
});

describe("stop", () => {
	test("the sidecar offers abort, which stops only a running turn of this exact instance", async () => {
		const s = await setup();
		expect(s.sidecar.ops).toEqual(["abort"]);
		const abort = (instance: unknown) => s.ingress.handle({ v: 1, id: ID, op: "abort", instance }) as Promise<{ [key: string]: unknown } | undefined>;
		// Another instance gets no answer at all: never a stop, never "nothing running".
		expect(await abort({ ...s.instance, nonce: "other" })).toBeUndefined();
		expect(s.log).not.toContain("abort");
		expect(await abort(s.instance)).toMatchObject({ id: ID, aborted: true });
		expect(s.log.filter(entry => entry === "abort")).toHaveLength(1);
		// Idle now: nothing to stop, and OMP is not asked again.
		expect(await abort(s.instance)).toMatchObject({ id: ID, aborted: false });
		expect(s.log.filter(entry => entry === "abort")).toHaveLength(1);
	});

	test("a stop while a tool approval waits denies it first, so the turn is not left waiting on it", async () => {
		const s = await setup();
		s.omp.dialogs = [
			{ dialogId: "a1", kind: "approve", source: "ui", options: ["once", "deny"], submittable: true, createdAt: 1 },
			{ dialogId: "w1", kind: "wait", source: "session", submittable: false, createdAt: 2 },
		];
		s.ui.submitDialog = (dialogId: string, answer: unknown) => {
			s.omp.submits.push({ dialogId, answer });
			s.log.push(`submit:${dialogId}`);
			return "submitted";
		};
		expect(await s.ingress.handle({ v: 1, id: ID, op: "abort", instance: s.instance })).toMatchObject({ aborted: true });
		// Only the approval is answered, with OMP's own "deny", and before the abort.
		expect(s.omp.submits).toEqual([{ dialogId: "a1", answer: "deny" }]);
		expect(s.log.filter(entry => entry === "submit:a1" || entry === "abort")).toEqual(["submit:a1", "abort"]);
	});

	test("an OMP without the endpoint's hooks still stops through its own abort", async () => {
		const s = await setup({ hooks: false });
		expect(s.sidecar.ops).toEqual(["abort"]);
		expect(await s.ingress.handle({ v: 1, id: ID, op: "abort", instance: { ...s.instance, nonce: "other" } })).toBeUndefined();
		expect(s.log).not.toContain("abort");
		expect(await s.ingress.handle({ v: 1, id: ID, op: "abort", instance: s.instance })).toMatchObject({ id: ID, aborted: true, state: { queued: [] } });
		expect(s.log.filter(entry => entry === "abort")).toHaveLength(1);
	});
});

describe("a send", () => {
	test("is recorded on disk before the call and confirmed only once OMP's queue shows it", async () => {
		const s = await setup();
		const reply = await s.send();
		expect(reply.outcome).toBe("accepted");
		expect(s.log).toEqual(["append:pending", "disk", "flush", "send", "append:accepted", "disk", "flush"]);
		// A working agent takes auto as a steer, under the request's id.
		expect(s.sent[0].options).toEqual({ deliverAs: "steer", requestId: ID });
		expect(reply.state).toMatchObject({ idle: false, queued: [{ requestId: ID, text: "hello", queue: "steering" }] });
	});

	test("a call that resolves without the queue ever showing it is uncertain", async () => {
		const s = await setup();
		s.omp.onSend = () => Promise.resolve();
		expect((await s.send()).outcome).toBe("uncertain");
		expect(recorded(s.entries).map(r => r.outcome)).toEqual(["pending"]);
		expect((await s.ingress.handle({ v: 1, id: ID, op: "status" }) as { outcome: string }).outcome).toBe(
			"uncertain",
		);
	});

	test("an accepted send whose record cannot be written stays uncertain, also when asked again", async () => {
		const s = await setup();
		s.omp.onFlush = () => {
			if (s.log.includes("send")) throw new Error("disk full");
		};
		expect((await s.send()).outcome).toBe("uncertain");
		const status = (await s.ingress.handle({ v: 1, id: ID, op: "status" })) as { outcome: string };
		expect(status.outcome).toBe("uncertain");
		expect((await s.send()).outcome).toBe("uncertain");
		expect(s.sent).toHaveLength(1);
	});

	test("a dialog opening while the pending record is written refuses before the call", async () => {
		const s = await setup();
		s.omp.onFlush = () => {
			s.omp.dialogOpen = true;
		};
		expect(await s.send()).toMatchObject({ outcome: "refused", reason: "dialog_open" });
		expect(s.sent).toHaveLength(0);
	});

	test("a duplicate arriving while the first is in flight is never sent a second time", async () => {
		const s = await setup();
		const [first, second] = await Promise.all([s.send(), s.send()]);
		expect([first.outcome, second.outcome].sort()).toEqual(["accepted", "uncertain"]);
		expect((await s.send()).outcome).toBe("replayed");
		expect(s.sent).toHaveLength(1);
	});

	test("to an idle agent starts the turn and is admitted at its message_end, not at the turn's end", async () => {
		const s = await setup();
		s.omp.idle = true;
		s.omp.onSend = call => {
			queueMicrotask(() => s.fire("message_end", { message: { role: "user", requestId: call.options.requestId } }));
			return new Promise(() => {});
		};
		expect((await s.send()).outcome).toBe("admitted");
		expect(s.sent[0].options).toEqual({ requestId: ID });
	});

	test("dropped by OMP is refused, and stays refused when asked again", async () => {
		const s = await setup();
		s.omp.onSend = () => Promise.reject(new PromptDroppedError());
		expect(await s.send()).toMatchObject({ outcome: "refused", reason: "dropped" });
		expect(await s.send()).toMatchObject({ outcome: "refused", reason: "dropped" });
		expect(s.sent).toHaveLength(1);
	});

	test("any other failure of the call is uncertain", async () => {
		const s = await setup();
		s.omp.onSend = () => Promise.reject(new Error("boom"));
		expect((await s.send()).outcome).toBe("uncertain");
	});

	test("a photo with no text goes as images alone", async () => {
		const s = await setup();
		const photo = path.join(s.stagingRoot, "a.jpg");
		fs.writeFileSync(photo, "jpeg-bytes");
		await s.send({ text: "", attachments: [{ path: photo, mimeType: "image/jpeg" }] });
		expect(s.sent[0].content).toEqual([
			{ type: "image", data: Buffer.from("jpeg-bytes").toString("base64"), mimeType: "image/jpeg" },
		]);
	});
});

describe("a repeated id", () => {
	test("is answered from its record and never sent again", async () => {
		const s = await setup();
		await s.send();
		expect((await s.send()).outcome).toBe("replayed");
		// The same id with other content is not the same request.
		expect((await s.send({ text: "other" })).outcome).toBe("uncertain");
		expect(s.sent).toHaveLength(1);
	});

	test("after a restart, answers what the session file holds", async () => {
		const first = await setup();
		await first.send();
		const records = first.entries.filter(entry => entry.customType === CUSTOM_TYPE);
		const pending = { ...(records[0].data as object), id: OTHER };
		const s = await setup({
			entries: [...records, { type: "custom", customType: CUSTOM_TYPE, data: pending }],
		});
		expect((await s.send()).outcome).toBe("replayed");
		expect((await s.send({ id: OTHER })).outcome).toBe("uncertain");
		expect(s.sent).toHaveLength(0);
	});

	test("a status check answers durable outcomes and never sends", async () => {
		const s = await setup();
		await s.send();
		expect(await s.ingress.handle({ v: 1, id: ID, op: "status" })).toMatchObject({ id: ID, outcome: "accepted" });
		expect(await s.ingress.handle({ v: 1, id: OTHER, op: "status" })).toMatchObject({
			id: OTHER,
			outcome: "uncertain",
		});
		expect(s.sent).toHaveLength(1);
		expect(recorded(s.entries)).toHaveLength(2);
	});
});

test("withdraw takes the entry out of OMP's queue and says whether it was there", async () => {
	const s = await setup();
	await s.send();
	expect(await s.ingress.handle({ v: 1, id: ID, op: "withdraw" })).toMatchObject({ withdrawn: true });
	expect(await s.ingress.handle({ v: 1, id: ID, op: "withdraw" })).toMatchObject({ withdrawn: false });
});

describe("dialogs", () => {
	test("the snapshot passes through and a submit answers only the named dialog", async () => {
		const s = await setup();
		s.omp.dialogs = [{ dialogId: "d1", kind: "form", source: "ask", form: { fields: [] }, createdAt: 1 }];
		expect(await s.ingress.handle({ v: 1, id: ID, op: "dialogs" })).toEqual({ id: ID, dialogs: s.omp.dialogs });
		const answer = { data: { name: "x" } };
		expect(await s.ingress.handle({ v: 1, id: ID, op: "dialog_submit", dialogId: "d1", answer })).toEqual({
			id: ID,
			dialogId: "d1",
			result: "submitted",
		});
		expect(await s.ingress.handle({ v: 1, id: OTHER, op: "dialog_submit", dialogId: "d2", answer })).toMatchObject({
			result: "not_open",
		});
		// No dialog named: nothing is answered at all.
		expect(await s.ingress.handle({ v: 1, id: OTHER, op: "dialog_submit", answer })).toBeUndefined();
		expect(s.omp.submits).toEqual([
			{ dialogId: "d1", answer },
			{ dialogId: "d2", answer },
		]);
		expect(s.sent).toHaveLength(0);
	});

	test("a tool approval's answer reaches OMP bare; the same wrapper on any other dialog passes untouched", async () => {
		const s = await setup();
		s.omp.dialogs = [
			{ dialogId: "a1", kind: "approve", source: "ui", options: ["once", "session", "deny"], createdAt: 1 },
			{ dialogId: "f1", kind: "formDialog", source: "ui", createdAt: 2 },
		];
		// The snapshot marks the approval this copy answers; Herdline offers its buttons only where it sees that.
		const listed = (await s.ingress.handle({ v: 1, id: ID, op: "dialogs" })) as { dialogs: { [key: string]: unknown }[] };
		expect(listed.dialogs.map(dialog => dialog.approvalWire)).toEqual([1, undefined]);
		const grant = { grant: "folder", always: true };
		await s.ingress.handle({ v: 1, id: ID, op: "dialog_submit", dialogId: "a1", answer: { approval: "session" } });
		await s.ingress.handle({ v: 1, id: ID, op: "dialog_submit", dialogId: "a1", answer: { approval: grant } });
		await s.ingress.handle({ v: 1, id: ID, op: "dialog_submit", dialogId: "f1", answer: { approval: "deny" } });
		expect(s.omp.submits).toEqual([
			{ dialogId: "a1", answer: "session" },
			{ dialogId: "a1", answer: grant },
			{ dialogId: "f1", answer: { approval: "deny" } },
		]);
	});
});

describe("live voice", () => {
	const offer = { op: "live_start", sdpOffer: "v=0 offer" };
	test("caps list live_* only where OMP can start it", async () => {
		expect((await setup()).sidecar.caps).not.toContain("live_start");
		expect((await setup({ live: true })).sidecar.caps).toEqual(expect.arrayContaining(["live_start", "live_stop", "live_state"]));
	});

	test("start, phase, transcript, end and a refused second start", async () => {
		const s = await setup({ live: true });
		expect(await s.ask({ ...offer, voice: "cedar" })).toMatchObject({ id: OTHER, ok: true, sdpAnswer: "v=0 answer", voice: "cedar", token: expect.any(String) });
		expect(await s.ask({ ...offer })).toMatchObject({ ok: false, reason: "already_active" });
		const call = s.live.calls[0];
		call.onPhase("listening");
		call.onTranscript({ role: "user", text: "hi", turn: 1, final: false });
		expect(await s.ask({ op: "live_state" })).toEqual({
			id: OTHER,
			ok: true,
			live: {
				active: true,
				phase: "listening",
				voice: "cedar",
				transcript: { role: "user", text: "hi", turn: 1, final: false },
				error: null,
				seq: 1,
				transcripts: [{ role: "user", text: "hi", turn: 1, final: false, seq: 1 }],
			},
		});
		call.onTranscript({ role: "assistant", text: "yo", turn: 1, final: true });
		const since = (await s.ask({ op: "live_state", since: 1 })).live as { seq: number; transcripts: { seq: number }[] };
		expect([since.seq, since.transcripts.map(t => t.seq)]).toEqual([2, [2]]);
		call.onEnd(new Error("dropped"));
		expect(((await s.ask({ op: "live_state" })).live as { active: boolean; error: string })).toMatchObject({ active: false, error: "dropped" });
		expect(await s.ask({ ...offer })).toMatchObject({ ok: true });
	});

	test("bad requests and failures are refused with a bounded detail", async () => {
		const s = await setup({ live: true });
		expect(await s.ask({ op: "live_start", sdpOffer: "" })).toMatchObject({ reason: "bad_request" });
		expect(await s.ask({ ...offer, voice: "no good" })).toMatchObject({ reason: "bad_request" });
		s.live.fail = "x".repeat(500);
		const failed = await s.ask({ ...offer });
		expect(failed).toMatchObject({ ok: false, reason: "live_failed" });
		expect((failed.detail as string).length).toBe(300);
		s.live.fail = undefined;
		expect(await s.ask({ ...offer })).toMatchObject({ ok: true });
	});

	test("a stale token never stops the active session", async () => {
		const s = await setup({ live: true });
		const { token } = (await s.ask({ ...offer })) as { token: string };
		await s.ask({ op: "live_stop", token: "other" });
		expect(s.live.stops).toBe(0);
		await s.ask({ op: "live_stop", token });
		expect(s.live.stops).toBe(1);
	});

	test("a client token binds the session; a stop for an older generation never kills a newer one", async () => {
		const s = await setup({ live: true });
		const first = "gen-1-token-aaaa";
		const second = "gen-2-token-bbbb";
		// Generation 1 is cancelled before its start reaches the host: its stop arrives first.
		await s.ask({ op: "live_stop", token: first });
		expect(await s.ask({ ...offer, token: first })).toMatchObject({ ok: false, reason: "live_failed" });
		expect(s.live.calls.length).toBe(0);
		expect(await s.ask({ ...offer, token: second })).toMatchObject({ ok: true, token: second });
		// A late stop for generation 1 is a no-op for generation 2.
		await s.ask({ op: "live_stop", token: first });
		expect(s.live.stops).toBe(0);
		expect(((await s.ask({ op: "live_state" })).live as { active: boolean }).active).toBe(true);
		await s.ask({ op: "live_stop", token: second });
		expect(s.live.stops).toBe(1);
		expect(await s.ask({ ...offer, token: "bad token!" })).toMatchObject({ reason: "bad_request" });
	});

	test("stop is idempotent and swallows errors; unpublish stops a live session", async () => {
		const s = await setup({ live: true });
		expect(await s.ask({ op: "live_stop" })).toEqual({ id: OTHER, ok: true });
		expect(s.live.stops).toBe(0);
		await s.ask({ ...offer });
		s.live.stopFails = true;
		expect(await s.ask({ op: "live_stop" })).toEqual({ id: OTHER, ok: true });
		expect(s.live.stops).toBe(1);
		s.live.stopFails = false;
		await s.ask({ ...offer });
		await s.ingress.unpublish();
		expect(s.live.stops).toBe(2);
	});
});

describe("control requests", () => {
	test("commands: name, description, source and argument hint, unknown sources as extension", async () => {
		const s = await setup();
		expect(await s.ask({ op: "commands" })).toEqual({
			id: OTHER,
			ok: true,
			commands: [
				{ name: "review", description: "Review code", source: "prompt", args: "<files>" },
				{ name: "deploy", description: "", source: "extension" },
			],
		});
	});

	test("models: the current one, its thinking level and ladder, and the list", async () => {
		const s = await setup();
		expect(await s.ask({ op: "models" })).toEqual({
			id: OTHER,
			ok: true,
			current: { provider: "anthropic", id: "opus", name: "Opus" },
			thinking: "low",
			levels: ["off", "auto", "low", "high"],
			items: [
				{ provider: "anthropic", id: "opus", name: "Opus", contextWindow: 200000, reasoning: true, cost: { input: 15, output: 75 } },
				{ provider: "local", id: "tiny", name: "Tiny", contextWindow: 8000, reasoning: false, cost: null },
			],
			total: 2,
		});
		s.control.model = { ...s.control.model, ...{ provider: "local", id: "tiny", name: "Tiny", reasoning: false } };
		expect(await s.ask({ op: "models" })).toMatchObject({ levels: [] });
	});

	test("set_model switches to a listed model and refuses unknown ones or a missing key", async () => {
		const s = await setup();
		expect(await s.ask({ op: "set_model", provider: "local", model: "tiny" })).toEqual({ id: OTHER, ok: true });
		expect(s.control.model.id).toBe("tiny");
		expect(await s.ask({ op: "set_model", provider: "local", model: "nope" })).toEqual({ id: OTHER, ok: false, reason: "unknown_model" });
		expect(await s.ask({ op: "set_model", provider: "local" })).toMatchObject({ ok: false, reason: "unknown_model" });
		s.control.hasKey = false;
		expect(await s.ask({ op: "set_model", provider: "anthropic", model: "opus" })).toEqual({ id: OTHER, ok: false, reason: "no_key" });
		expect(s.control.model.id).toBe("tiny");
	});

	test("set_thinking takes OMP's levels only and answers the level now set", async () => {
		const s = await setup();
		expect(await s.ask({ op: "set_thinking", level: "high" })).toEqual({ id: OTHER, ok: true, thinking: "high" });
		expect(await s.ask({ op: "set_thinking", level: "ludicrous" })).toEqual({ id: OTHER, ok: false, reason: "bad_level" });
		// Only what the current model's efforts offer: "medium" was once hardcoded, "off" always goes.
		expect(await s.ask({ op: "set_thinking", level: "medium" })).toMatchObject({ ok: false, reason: "bad_level" });
		expect(await s.ask({ op: "set_thinking", level: "auto" })).toEqual({ id: OTHER, ok: true, thinking: "auto" });
		expect(await s.ask({ op: "set_thinking", level: "off" })).toEqual({ id: OTHER, ok: true, thinking: "off" });
		// A level OMP adds later is accepted without a change here.
		s.control.model = { ...s.control.model, thinking: { efforts: ["low", "ultra"] } };
		expect(await s.ask({ op: "set_thinking", level: "ultra" })).toEqual({ id: OTHER, ok: true, thinking: "ultra" });
		s.control.model = { ...s.control.model, reasoning: false };
		expect(await s.ask({ op: "set_thinking", level: "ultra" })).toMatchObject({ ok: false, reason: "bad_level" });
		s.control.thinking = "high";
		expect(await s.ask({ op: "set_thinking" })).toMatchObject({ ok: false, reason: "bad_level" });
		expect(s.control.thinking).toBe("high");
	});

	test("context is OMP's usage, or null when it does not know", async () => {
		const s = await setup();
		expect(await s.ask({ op: "context" })).toEqual({ id: OTHER, ok: true, context: { tokens: 1000, contextWindow: 200000, percent: 0.5 } });
		s.control.usage = undefined;
		expect(await s.ask({ op: "context" })).toEqual({ id: OTHER, ok: true, context: null });
	});

	test("a call that throws is refused as an error, never answered as success", async () => {
		const s = await setup();
		(s.pi as unknown as { setThinkingLevel: () => void }).setThinkingLevel = () => {
			throw new Error("not bound");
		};
		expect(await s.ask({ op: "set_thinking", level: "low" })).toEqual({ id: OTHER, ok: false, reason: "error" });
	});

	test("the instance fence and the version apply, and nothing changes behind a refusal", async () => {
		const s = await setup();
		expect(await s.ask({ op: "set_thinking", level: "high" }, { ...s.instance, nonce: "x" })).toEqual({
			id: OTHER,
			ok: false,
			reason: "instance_changed",
		});
		expect(await s.ask({ op: "models" }, null)).toMatchObject({ ok: false, reason: "instance_changed" });
		expect(await s.ask({ op: "models", v: 2 })).toMatchObject({ ok: false, reason: "version" });
		expect(s.control.thinking).toBe("low");
	});

	test("over the socket, beside a send's own answer", async () => {
		const s = await setup({ hooks: false });
		const client = net.createConnection(s.ingress.socket as string);
		cleanup.unshift(async () => {
			client.destroy();
		});
		client.setEncoding("utf8");
		let buffer = "";
		const { promise, resolve } = Promise.withResolvers<{ [key: string]: unknown }>();
		client.on("data", (chunk: string) => {
			buffer += chunk;
			if (buffer.includes("\n")) resolve(JSON.parse(buffer.split("\n")[0] as string));
		});
		client.write(`${JSON.stringify({ v: 1, id: OTHER, op: "models", instance: s.instance })}\n`);
		expect(await promise).toMatchObject({ id: OTHER, ok: true, current: { id: "opus" } });
	});
});

describe("the ask dialogs of a plain omp", () => {
	const FORM = '<form><fieldset><legend>Which colour do you prefer?</legend>' +
		'<label><input type="radio" name="colour" value="red"> Red</label>' +
		'<label><input type="radio" name="colour" value="green" checked> Green</label>' +
		'<label><input type="radio" name="colour" value="blue"> Blue</label></fieldset></form>';
	type S = Awaited<ReturnType<typeof setup>>;
	/** What the `ask` tool does: the session's UI object, read when called, not the handler's proxy. */
	const formDialog = (s: S, html: string, signal?: AbortSignal) =>
		(s.ui.formDialog as (h: string, o: unknown) => Promise<unknown>)(html, { signal, timeout: 5 });
	const askDialog = (s: S, questions: unknown, signal?: AbortSignal) =>
		(s.ui.askDialog as (q: unknown, o: unknown) => Promise<unknown>)(questions, { signal });
	const pending = async (s: S) => ((await s.ask({ op: "ask_dialogs" })) as { dialogs: { id: string; questions: unknown[] }[] }).dialogs;
	const answer = (s: S, answers: unknown, dialog = "d1") => s.ask({ op: "ask_answer", dialog, answers });

	test("the caps say so only where the UI's dialogs can be wrapped", async () => {
		const s = await setup();
		expect(s.sidecar.caps).toEqual(expect.arrayContaining(["ask_dialogs", "ask_answer", "ask_cancel"]));
		const plain = await setup({ ask: false });
		expect(plain.sidecar.caps).not.toContain("ask_dialogs");
		expect(await plain.ask({ op: "ask_dialogs" })).toEqual({ id: OTHER, ok: false, reason: "unsupported" });
		// A UI of getters, as an RPC host's, is left alone.
		const rpc = fakeOmp({ ask: false });
		Object.defineProperty(rpc.ui, "formDialog", { get: () => () => Promise.resolve(undefined), enumerable: true, configurable: true });
		const root = fs.mkdtempSync(path.join(os.tmpdir(), "hi-"));
		fs.mkdirSync(path.join(root, "run"), { mode: 0o700 });
		const ingress = install(rpc.pi, { runtimeDir: path.join(root, "run"), stagingRoot: root, pid: PID });
		cleanup.push(async () => {
			await ingress.unpublish();
			fs.rmSync(root, { recursive: true, force: true });
		});
		await ingress.publish(rpc.ctx);
		expect(JSON.parse(fs.readFileSync(ingress.sidecar as string, "utf8")).caps).not.toContain("ask_dialogs");
	});

	test("an answer from Herdline wins: the terminal dialog closes and the result is its own shape", async () => {
		const s = await setup();
		const running = formDialog(s, FORM);
		await Promise.resolve();
		expect(await pending(s)).toEqual([
			{
				id: "d1",
				at: expect.any(Number),
				timeout: 5,
				dialog: expect.objectContaining({ dialogId: "d1", kind: "formDialog", submittable: true }),
				questions: [
					{
						id: "colour",
						question: "Which colour do you prefer?",
						options: [{ label: "Red" }, { label: "Green" }, { label: "Blue" }],
						other: true,
						recommended: 1,
						initial: { selected: ["Green"] },
					},
				],
			},
		]);
		expect(await answer(s, [{ id: "colour", selected: ["Blue"] }])).toEqual({ id: OTHER, ok: true });
		expect(s.native[0]?.signal?.aborted).toBe(true);
		expect(await running).toEqual({ data: { colour: "blue" }, timedOut: false });
		expect(await pending(s)).toEqual([]);
		expect(await answer(s, [{ id: "colour", selected: ["Blue"] }])).toMatchObject({ ok: false, reason: "gone" });
	});

	test("a cancel from Herdline closes the terminal dialog and settles it as Esc does, unanswered", async () => {
		const s = await setup();
		const cancel = (dialog = "d1") => s.ask({ op: "ask_cancel", dialog });
		const form = formDialog(s, FORM);
		await Promise.resolve();
		expect(await cancel()).toEqual({ id: OTHER, ok: true });
		expect(s.native[0]?.signal?.aborted).toBe(true);
		expect(await form).toBeUndefined();
		expect(await pending(s)).toEqual([]);
		// Once: the dialog is gone for a second cancel and for an answer.
		expect(await cancel()).toMatchObject({ ok: false, reason: "gone" });
		expect(await answer(s, [{ id: "colour", selected: ["Blue"] }])).toMatchObject({ reason: "gone" });
		const ask = askDialog(s, [{ id: "a", question: "A?", options: [{ label: "x" }] }]);
		await Promise.resolve();
		expect(await cancel("d2")).toEqual({ id: OTHER, ok: true });
		expect(await ask).toBeUndefined();
		expect(await s.ask({ op: "ask_cancel" })).toMatchObject({ ok: false, reason: "gone" });
	});

	test("the terminal's own answer wins untouched and unlists the dialog", async () => {
		const s = await setup();
		const running = formDialog(s, FORM);
		await Promise.resolve();
		const native = { data: { colour: "red" }, timedOut: false };
		s.native[0]?.finish(native);
		expect(await running).toBe(native);
		expect(await pending(s)).toEqual([]);
		expect(await answer(s, [{ id: "colour", selected: ["Red"] }])).toMatchObject({ reason: "gone" });
	});

	test("a booldeck is answered from Herdline as OMP's own deck answers it: true, false, skipped left out", async () => {
		const s = await setup();
		const running = formDialog(
			s,
			'<form><booldeck yes="Fix" no="Ignore"><card name="a"><p>A?</p></card><card name="b"><p>B?</p></card><card name="c"><p>C?</p></card></booldeck></form>',
		);
		await Promise.resolve();
		expect((await pending(s))[0]?.questions).toMatchObject([
			{ id: "a", question: "A?", options: [{ label: "Fix" }, { label: "Ignore" }], card: { yes: "Fix", no: "Ignore" } },
			{ id: "b" },
			{ id: "c" },
		]);
		expect(await answer(s, [{ id: "a", selected: ["Fix"] }, { id: "c", selected: ["Ignore"] }])).toEqual({ id: OTHER, ok: true });
		expect(s.native[0]?.signal?.aborted).toBe(true);
		expect(await running).toEqual({ data: { a: true, c: false }, timedOut: false });
	});

	test("the tool's own abort reaches the terminal dialog and is its result", async () => {
		const s = await setup();
		const abort = new AbortController();
		const running = formDialog(s, FORM, abort.signal);
		await Promise.resolve();
		abort.abort();
		expect(await running).toBeUndefined();
		expect(s.native[0]?.signal?.aborted).toBe(true);
		expect(await pending(s)).toEqual([]);
	});

	test("a dialog the user abandons in the terminal, which never settles, is unlisted and the caller told", async () => {
		const s = await setup();
		let told = false;
		const running = (s.ui.formDialog as (h: string, o: unknown) => Promise<unknown>)(FORM, { onAbandon: () => (told = true) });
		await Promise.resolve();
		expect(await pending(s)).toHaveLength(1);
		s.native[0]?.abandon?.();
		expect(await running).toBeUndefined();
		expect(told).toBe(true);
		expect(await pending(s)).toEqual([]);
	});

	test("every kind of field: other text, a list, a select, text, number and the defaults of the rest", async () => {
		const s = await setup();
		const html =
			'<form><input type="hidden" name="token" value="t1">' +
			'<fieldset><legend>Tags</legend><label><input type="checkbox" name="tags" value="a"> A</label>' +
			'<label><input type="checkbox" name="tags" value="b" checked> B</label>' +
			'<label><input type="checkbox" name="tags" value="c"> C</label></fieldset>' +
			'<p>Pick a size</p><select name="size"><option value="s">Small</option><option value="l">Large</option></select>' +
			'<label>Your name <input type="text" name="who" required></label>' +
			'<label for="n">How many</label><input type="number" id="n" name="n" min="1" max="9" value="2">' +
			'<label>Why <textarea name="why">because</textarea></label></form>';
		const running = formDialog(s, html);
		await Promise.resolve();
		const [dialog] = await pending(s);
		expect(dialog?.questions).toEqual([
			{ id: "tags", question: "Tags", options: [{ label: "A" }, { label: "B" }, { label: "C" }], multi: true, other: true, recommended: undefined, initial: { selected: ["B"] } },
			{ id: "size", question: "Pick a size", options: [{ label: "Small" }, { label: "Large" }], recommended: 0, initial: { selected: ["Small"] } },
			{ id: "who", question: "Your name", options: [], text: "text", other: true, required: true },
			{ id: "n", question: "How many", options: [], text: "number", other: true, initial: { selected: [], text: "2" } },
			{ id: "why", question: "Why", options: [], text: "textarea", other: true, initial: { selected: [], text: "because" } },
		].map(q => JSON.parse(JSON.stringify(q))));
		// A required text field with no answer, and a number out of range, are not answers.
		expect(await answer(s, [{ id: "tags", selected: ["A"] }])).toMatchObject({ reason: "bad_answer" });
		expect(await answer(s, [{ id: "who", selected: [], other: "Ann" }, { id: "n", selected: [], other: "12" }])).toMatchObject({ reason: "bad_answer" });
		expect(
			await answer(s, [
				{ id: "tags", selected: ["A", "C"], other: "zz" },
				{ id: "size", selected: ["Large"] },
				{ id: "who", selected: [], other: "Ann" },
				{ id: "n", selected: [], other: "7" },
			]),
		).toEqual({ id: OTHER, ok: true });
		expect(await running).toEqual({
			data: { token: "t1", tags: ["a", "c", "zz"], size: "l", who: "Ann", n: 7, why: "because" },
			timedOut: false,
		});
	});

	test("an answer that does not fit the form is refused and the dialog stays open", async () => {
		const s = await setup();
		const running = formDialog(s, FORM);
		await Promise.resolve();
		for (const bad of [
			"x",
			[],
			[{ id: "nope", selected: ["Red"] }],
			[{ id: "colour", selected: ["Mauve"] }],
			[{ id: "colour", selected: ["Red", "Blue"] }],
			[{ id: "colour", selected: ["Red"] }, { id: "colour", selected: ["Blue"] }],
			[{ id: "colour", selected: ["Red"], other: "x" }],
			[{ id: "colour", selected: "Red" }],
			[{ id: "colour", selected: [], other: 5 }],
		]) {
			expect(await answer(s, bad)).toEqual({ id: OTHER, ok: false, reason: "bad_answer" });
		}
		expect(await pending(s)).toHaveLength(1);
		expect(s.native[0]?.signal?.aborted).toBe(false);
		expect(await answer(s, [{ id: "colour", selected: [], other: "teal" }], "d9")).toMatchObject({ reason: "gone" });
		expect(await answer(s, [{ id: "colour", selected: [], other: "teal" }])).toMatchObject({ ok: true });
		expect(await running).toEqual({ data: { colour: "teal" }, timedOut: false });
	});

	test("an askDialog's questions are answered with a submit result", async () => {
		const s = await setup();
		const questions = [
			{ id: "q1", question: "Pick", options: [{ label: "x", description: "d" }, { label: "y" }], recommended: 1 },
			{ id: "q2", question: "Tags", options: [{ label: "a" }, { label: "b" }], multi: true },
		];
		const running = askDialog(s, questions);
		await Promise.resolve();
		expect((await pending(s))[0]?.questions[0]).toEqual({
			id: "q1",
			question: "Pick",
			options: [{ label: "x", description: "d" }, { label: "y" }],
			other: true,
			recommended: 1,
		});
		expect(await answer(s, [{ id: "q1", selected: [] }, { id: "q2", selected: ["a"] }])).toMatchObject({ reason: "bad_answer" });
		await answer(s, [{ id: "q2", selected: ["a", "b"], note: "n" }, { id: "q1", selected: ["x"] }]);
		expect(await running).toEqual({
			kind: "submit",
			results: [
				{ id: "q1", question: "Pick", options: ["x", "y"], multi: false, selectedOptions: ["x"] },
				{ id: "q2", question: "Tags", options: ["a", "b"], multi: true, selectedOptions: ["a", "b"], note: "n" },
			],
		});
	});

	test("a deck with an unnamed card, or a form with none to answer, is the terminal's alone, and a second session wraps nothing twice", async () => {
		const s = await setup();
		for (const html of ["<form><booldeck><card>Q</card></booldeck></form>", "<p>nothing to fill</p>"]) {
			const running = formDialog(s, html);
			await Promise.resolve();
			expect(await pending(s)).toEqual([]);
			s.native.at(-1)?.finish("native");
			expect(await running).toBe("native");
		}
		await s.fire("session_start", {});
		const running = formDialog(s, FORM);
		await Promise.resolve();
		expect(s.native.filter(n => n.call === "form")).toHaveLength(3);
		// The session switch published afresh: its own nonce, one listed dialog, not two.
		const sidecar = JSON.parse(fs.readFileSync(s.ingress.sidecar as string, "utf8"));
		const listed = (await s.ingress.handle({
			v: 1,
			id: OTHER,
			op: "ask_dialogs",
			instance: { sessionId: sidecar.sessionId, sessionFile: sidecar.sessionFile, pid: sidecar.pid, nonce: sidecar.nonce },
		})) as { dialogs: unknown[] };
		expect(listed.dialogs).toHaveLength(1);
		s.native.at(-1)?.finish(1);
		await running;
	});
});

describe("publishing", () => {
	test("a private socket and sidecar name the session", async () => {
		const s = await setup();
		const dir = path.join(s.runtimeDir, DIR_NAME);
		expect(fs.statSync(dir).mode & 0o777).toBe(0o700);
		expect(s.ingress.sidecar).toBe(path.join(dir, `s1-${PID}.json`));
		expect(fs.statSync(s.ingress.sidecar as string).mode & 0o777).toBe(0o600);
		expect(fs.statSync(s.ingress.socket as string).mode & 0o777).toBe(0o600);
		expect(s.sidecar).toMatchObject({ v: 1, sessionId: "s1", sessionFile: "/home/u/.omp/sessions/s1.jsonl", pid: PID });
	});

	test("an OMP without the send hooks gets a sidecar saying so, and a socket for the control requests only", async () => {
		const s = await setup({ hooks: false });
		expect(s.sidecar.unsupported).toEqual([
			"getQueuedMessages",
			"withdrawQueuedMessage",
			"getOpenDialogs",
			"submitDialog",
			"flush",
		]);
		expect(s.sidecar.caps).toEqual(["send_basic", "steer_basic", "commands", "models", "set_model", "set_thinking", "context", "ask_dialogs", "ask_answer", "ask_cancel", "run_command", "rewind"]);
		expect(s.sidecar.ops).toEqual(["abort"]);
		expect(fs.statSync(s.ingress.socket as string).mode & 0o777).toBe(0o600);
		// What needs a missing hook is refused exactly as with no endpoint: nothing is sent.
		expect(await s.send()).toMatchObject({ id: ID, outcome: "refused", reason: "unsupported" });
		// A status check is answered from the records, with no queue to list.
		expect(await s.ask({ op: "status" })).toMatchObject({ outcome: "uncertain", state: { idle: false, queued: [] } });
		expect(await s.ask({ op: "dialogs" })).toBeUndefined();
		expect(await s.ask({ op: "withdraw" })).toBeUndefined();
		expect(s.sent).toHaveLength(0);
		expect(recorded(s.entries)).toHaveLength(0);
		expect(await s.ask({ op: "context" })).toMatchObject({ ok: true });
	});

	test("an OMP with none of the control calls lists no caps and answers each request unsupported", async () => {
		const s = await setup({ control: false, ask: false });
		expect(s.sidecar.caps).toEqual(["send_basic", "steer_basic"]);
		for (const op of ["commands", "models", "set_model", "set_thinking", "context", "ask_dialogs", "ask_answer", "ask_cancel", "run_command"]) {
			expect(await s.ask({ op })).toEqual({ id: OTHER, ok: false, reason: "unsupported" });
		}
		expect(await s.ask({ op: "caps" })).toEqual({ id: OTHER, ok: true, caps: ["send_basic", "steer_basic"] });
		// Send is untouched.
		expect((await s.send()).outcome).toBe("accepted");
	});

	test("a shared endpoint directory publishes nothing", async () => {
		const root = fs.mkdtempSync(path.join(os.tmpdir(), "hi-"));
		cleanup.push(async () => fs.rmSync(root, { recursive: true, force: true }));
		fs.mkdirSync(path.join(root, DIR_NAME), { mode: 0o755 });
		fs.chmodSync(path.join(root, DIR_NAME), 0o755);
		const fake = fakeOmp();
		const ingress = install(fake.pi, { runtimeDir: root, stagingRoot: root, pid: PID });
		await ingress.publish(fake.ctx);
		expect(ingress.sidecar).toBeUndefined();
	});

	test("shutdown takes the sidecar and socket down", async () => {
		const s = await setup();
		const sidecar = s.ingress.sidecar as string;
		const socket = s.ingress.socket as string;
		await s.ingress.unpublish();
		expect(fs.existsSync(sidecar)).toBe(false);
		expect(fs.existsSync(socket)).toBe(false);
	});

	test("a session OMP rolls into without a switch event gets its own sidecar at the next turn", async () => {
		const s = await setup();
		const child = { ...s.ctx, sessionManager: { ...s.ctx.sessionManager, getSessionId: () => "s2", getSessionFile: () => "/home/u/.omp/sessions/s2.jsonl" } };
		await s.fire("turn_start", {}, s.ctx);
		expect(s.sidecar.sessionId).toBe("s1");
		await s.fire("agent_start", {}, child);
		expect(fs.readdirSync(path.join(s.runtimeDir, DIR_NAME)).filter(name => name.endsWith(".json"))).toEqual(["s2-4242.json"]);
		expect(JSON.parse(fs.readFileSync(s.ingress.sidecar as string, "utf8"))).toMatchObject({ sessionId: "s2", sessionFile: "/home/u/.omp/sessions/s2.jsonl" });
	});
});

test("over the socket: an answer line per request, and queue and dialog pushes", async () => {
	const s = await setup();
	const client = net.createConnection(s.ingress.socket as string);
	cleanup.unshift(async () => {
		client.destroy();
	});
	const lines: { [key: string]: unknown }[] = [];
	let buffer = "";
	const { promise: answered, resolve } = Promise.withResolvers<void>();
	const { promise: dialogPushed, resolve: dialogSeen } = Promise.withResolvers<void>();
	client.setEncoding("utf8");
	client.on("data", (chunk: string) => {
		buffer += chunk;
		for (let at = buffer.indexOf("\n"); at >= 0; at = buffer.indexOf("\n")) {
			const line = buffer.slice(0, at);
			buffer = buffer.slice(at + 1);
			lines.push(JSON.parse(line));
			if (line.includes(`"id":"${ID}"`)) resolve();
			if (line.startsWith(`{"dialogs":`)) dialogSeen();
		}
	});
	client.write(`${JSON.stringify({ v: 1, id: ID, instance: s.instance, text: "hi", deliverAs: "steer" })}\n`);
	await answered;
	s.omp.dialogs = [{ dialogId: "d1", kind: "approve", source: "tool", createdAt: 2 }];
	s.fire("ui_dialog_open", {});
	await dialogPushed;
	expect(lines).toContainEqual({ queue: [{ requestId: ID, text: "hi", queue: "steering" }], liveSteered: 0 });
	expect(lines.find(line => line.id === ID)).toMatchObject({ outcome: "accepted" });
	expect(lines).toContainEqual({ dialogs: [{ ...s.omp.dialogs[0], approvalWire: 1 }] });
});

test("live children keep exact call identity and close only from lifecycle, then clear on session publication", async () => {
	const s = await setup();
	s.pi.events.emit("task:subagent:progress", { parentToolCallId: "call-1", progress: {
		id: "Parser", agent: "scout", status: "running", stage: "reading parser", requests: 3, recentOutput: ["latest", "earlier"],
	} });
	let reply = await s.send({ op: "status" });
	expect(reply.state).toMatchObject({ subagents: [{ id: "Parser", parentCallId: "call-1", agent: "Parser", type: "scout", status: "running", stage: "reading parser", output: "earlier\nlatest", requests: 3 }] });
	s.pi.events.emit("task:subagent:lifecycle", { id: "Parser", parentToolCallId: "call-1", agent: "scout", status: "failed" });
	s.pi.events.emit("task:subagent:progress", { parentToolCallId: "call-1", progress: { id: "Parser", status: "running" } });
	reply = await s.send({ op: "status" });
	expect(reply.state).toMatchObject({ subagents: [{ id: "Parser", status: "failed" }] });
	expect(s.sent).toHaveLength(0);
	await s.ingress.publish(s.ctx);
	reply = await s.send({ op: "status" });
	expect(reply.state).toMatchObject({ subagents: [] });
});

test("one copy per process keeps a role: the discovered one and the -e one never both act", () => {
	const role = `test-${process.hrtime.bigint()}`;
	const discovered = "file:///home/u/.omp/agent/extensions/herdline-chat/herdline-ingress.ts";
	const staged = "file:///run/user/1/herdline-omp/herdline-ingress.ts";
	expect(ownsRole(role, discovered)).toBe(true);
	expect(ownsRole(role, staged)).toBe(false);
	// The same file bound again, as by a subagent or a cache-busting re-import, keeps it.
	expect(ownsRole(role, discovered)).toBe(true);
	expect(ownsRole(role, `${discovered}?mtime=123`)).toBe(true);
	// Roles are separate: the staged core is free to act.
	expect(ownsRole(`${role}-core`, staged)).toBe(true);
});

describe("a basic send, for an OMP without the queue and dialog hooks", () => {
	/** `sendUserMessage` of an idle agent: the user message reaches message_end, the call ends with the turn. */
	const startsTurn = (s: Awaited<ReturnType<typeof setup>>) => {
		s.omp.onSend = call => {
			s.omp.idle = false;
			void s.fire("message_end", { message: { role: "user", content: String(call.content) } });
			return new Promise<void>(() => {});
		};
	};
	const basic = (s: Awaited<ReturnType<typeof setup>>, fields: { [key: string]: unknown } = {}) =>
		s.ingress.handle({ v: 1, id: ID, op: "send_basic", instance: s.instance, text: "hello", deliverAs: "auto", ...fields }) as Promise<{
			[key: string]: unknown;
		}>;

	test("to an idle agent starts a turn and is admitted at its user message; the same id is never sent again", async () => {
		const s = await setup({ hooks: false });
		s.omp.idle = true;
		startsTurn(s);
		expect(await basic(s)).toMatchObject({ id: ID, outcome: "admitted", state: { idle: false, queued: [] } });
		expect(s.sent).toEqual([{ content: "hello", options: { requestId: ID } }]);
		expect(recorded(s.entries).map(r => r.outcome)).toEqual(["pending", "admitted"]);
		expect(await basic(s)).toMatchObject({ outcome: "replayed" });
		expect(await basic(s, { text: "other" })).toMatchObject({ outcome: "uncertain" });
		expect(s.sent).toHaveLength(1);
		expect(await s.ask({ op: "status" })).toMatchObject({ outcome: "uncertain" });
		expect(await s.ingress.handle({ v: 1, id: ID, op: "status", instance: s.instance })).toMatchObject({ outcome: "admitted" });
	});

	test("to a working agent is a steer, accepted once OMP queued it", async () => {
		const s = await setup({ hooks: false });
		s.omp.idle = false;
		s.omp.onSend = () => Promise.resolve();
		expect(await basic(s)).toMatchObject({ outcome: "accepted" });
		expect(s.sent).toEqual([{ content: "hello", options: { deliverAs: "steer", requestId: ID } }]);
		expect(await basic(s)).toMatchObject({ outcome: "replayed" });
		expect(s.sent).toHaveLength(1);
	});

	test("its steer is listed as waiting until its user message reaches the session, and never once the agent is idle", async () => {
		const s = await setup({ hooks: false });
		s.omp.idle = false;
		s.omp.onSend = () => Promise.resolve();
		const waiting = { queued: [{ requestId: ID, text: "hello", queue: "steering" }] };
		expect(await basic(s)).toMatchObject({ outcome: "accepted", state: waiting });
		expect(await s.ask({ op: "status" })).toMatchObject({ state: waiting });
		await s.fire("message_end", { message: { role: "user", content: "hello" } });
		expect(await s.ask({ op: "status" })).toMatchObject({ state: { idle: false, queued: [] } });
		// One OMP took with its id, and one a finished turn left behind, wait no longer either.
		expect(await basic(s, { id: "2f8e7c1a-2b3d-4e5f-8a9b-0c1d2e3f4a5b", text: "two" })).toMatchObject({ state: { queued: [{ requestId: "2f8e7c1a-2b3d-4e5f-8a9b-0c1d2e3f4a5b" }] } });
		await s.fire("message_end", { message: { role: "user", content: "two", requestId: "2f8e7c1a-2b3d-4e5f-8a9b-0c1d2e3f4a5b" } });
		expect(await basic(s, { id: "3f8e7c1a-2b3d-4e5f-8a9b-0c1d2e3f4a5b", text: "three" })).toMatchObject({ state: { queued: [{ requestId: "3f8e7c1a-2b3d-4e5f-8a9b-0c1d2e3f4a5b" }] } });
		s.omp.idle = true;
		expect(await s.ask({ op: "status" })).toMatchObject({ state: { idle: true, queued: [] } });
	});

	test("never goes into the wrong state: a prompt to a working agent, a steer to an idle one, an open dialog", async () => {
		const s = await setup({ hooks: false });
		s.omp.idle = false;
		expect(await basic(s, { deliverAs: "prompt" })).toMatchObject({ outcome: "refused", reason: "agent_working" });
		s.omp.idle = true;
		expect(await basic(s, { deliverAs: "steer" })).toMatchObject({ outcome: "refused", reason: "agent_idle" });
		const form = '<form><label><input type="radio" name="a" value="1"> One</label><label><input type="radio" name="a" value="2"> Two</label></form>';
		const dialog = (s.ui.formDialog as (h: string, o: unknown) => Promise<unknown>)(form, {});
		await Promise.resolve();
		expect(await basic(s)).toMatchObject({ outcome: "refused", reason: "dialog_open" });
		s.native[0]?.finish(undefined);
		await dialog;
		expect(s.sent).toHaveLength(0);
		expect(recorded(s.entries)).toHaveLength(0);
		expect(await basic(s, { instance: { ...s.instance, nonce: "x" } })).toMatchObject({ reason: "instance_changed" });
		expect(await basic(s, { text: "  " })).toMatchObject({ reason: "empty" });
	});

	test("a send OMP drops is refused, and stays refused", async () => {
		const s = await setup({ hooks: false });
		s.omp.idle = true;
		s.omp.onSend = () => Promise.reject(new PromptDroppedError());
		expect(await basic(s)).toMatchObject({ outcome: "refused", reason: "dropped" });
		expect(await basic(s)).toMatchObject({ outcome: "refused", reason: "dropped" });
		expect(s.sent).toHaveLength(1);
	});

	test("a prompt whose user message never shows is uncertain, not accepted", async () => {
		const s = await setup({ hooks: false });
		s.omp.idle = true;
		s.omp.onSend = () => new Promise<void>(() => {});
		expect(await basic(s)).toMatchObject({ outcome: "uncertain" });
		expect(await basic(s)).toMatchObject({ outcome: "uncertain" });
		expect(s.sent).toHaveLength(1);
	});
});

describe("run_command", () => {
	const run = (s: Awaited<ReturnType<typeof setup>>, name: unknown, args?: unknown) => s.ask({ op: "run_command", name, args });

	test("a built-in or an extension command goes through OMP's own submit path, as typed, and is answered once taken", async () => {
		const s = await setup();
		s.omp.idle = true;
		expect(s.sidecar.caps).toContain("run_command");
		expect(await run(s, "new")).toEqual({ id: OTHER, ok: true });
		expect(await run(s, "compact", "  keep the plan ")).toEqual({ id: OTHER, ok: true });
		expect(s.omp.submitted).toEqual(["/new", "/compact keep the plan"]);
		expect(s.omp.pressed).toEqual(["\r", "\r"]);
		expect(s.omp.editor).toBe("");
		// Nothing went to the model as a message.
		expect(s.sent).toHaveLength(0);
	});

	test("a skill is named skill:<name>; a prompt or extension command by its listed name", async () => {
		const s = await setup();
		s.omp.idle = true;
		const commands = [
			{ name: "review", source: "prompt" },
			{ name: "deploy", source: "extension" },
			{ name: "tdd", source: "skill" },
		];
		(s.pi as unknown as { getCommands: () => unknown }).getCommands = () => commands;
		expect(await run(s, "skill:tdd", "go")).toEqual({ id: OTHER, ok: true });
		expect(await run(s, "tdd")).toMatchObject({ ok: false, reason: "unknown_command" });
		expect(await run(s, "deploy", "prod")).toEqual({ id: OTHER, ok: true });
		expect(s.omp.submitted).toEqual(["/skill:tdd go", "/deploy prod"]);
	});

	test("a name no list knows is never typed: it would reach the model as a message", async () => {
		const s = await setup();
		s.omp.idle = true;
		for (const name of ["nope", "", "new now", undefined, 5, "../x"]) {
			expect(await run(s, name)).toMatchObject({ ok: false, reason: "unknown_command" });
		}
		expect(s.omp.pressed).toEqual([]);
	});

	test("what needs the terminal itself is refused, in words the app can say", async () => {
		const s = await setup();
		s.omp.idle = true;
		for (const name of ["exit", "quit", "restart", "settings", "tree"]) {
			expect(await run(s, name)).toEqual({ id: OTHER, ok: false, reason: "terminal_only" });
		}
		expect(s.omp.pressed).toEqual([]);
	});

	test("arguments are one plain line: a newline would submit early", async () => {
		const s = await setup();
		s.omp.idle = true;
		expect(await run(s, "compact", "a\nb")).toMatchObject({ ok: false, reason: "bad_args" });
		expect(await run(s, "compact", "\u001b[A")).toMatchObject({ ok: false, reason: "bad_args" });
		expect(await run(s, "compact", 7)).toMatchObject({ ok: false, reason: "bad_args" });
		expect(await run(s, "compact", "x".repeat(8193))).toMatchObject({ ok: false, reason: "bad_args" });
		expect(s.omp.pressed).toEqual([]);
	});

	test("only a quiet composer takes it: no draft, no dialog, and an idle agent unless the command is the extension's own", async () => {
		const s = await setup();
		(s.pi as unknown as { getCommands: () => unknown }).getCommands = () => [{ name: "deploy", source: "extension" }];
		s.omp.idle = false;
		expect(await run(s, "new")).toEqual({ id: OTHER, ok: false, reason: "agent_working" });
		// An extension command runs at any time, as typed into the TUI.
		expect(await run(s, "deploy")).toEqual({ id: OTHER, ok: true });
		s.omp.idle = true;
		s.omp.editor = "half a thought";
		expect(await run(s, "new")).toEqual({ id: OTHER, ok: false, reason: "composer_busy" });
		expect(s.omp.editor).toBe("half a thought");
		s.omp.editor = "";
		s.omp.dialogOpen = true;
		expect(await run(s, "new")).toEqual({ id: OTHER, ok: false, reason: "dialog_open" });
		s.omp.dialogOpen = false;
		expect(s.omp.submitted).toEqual(["/deploy"]);
	});

	test("an Enter OMP never submitted is not 'ran': the line is taken back out of the composer", async () => {
		const s = await setup();
		s.omp.idle = true;
		s.omp.takesEnter = false;
		expect(await run(s, "new")).toEqual({ id: OTHER, ok: false, reason: "not_submitted" });
		expect(s.omp.editor).toBe("");
		// And a second one is free to go.
		s.omp.takesEnter = true;
		expect(await run(s, "new")).toEqual({ id: OTHER, ok: true });
	});

	test("one command at a time", async () => {
		const s = await setup();
		s.omp.idle = true;
		s.omp.takesEnter = false;
		const first = run(s, "new");
		expect(await run(s, "compact")).toMatchObject({ ok: false, reason: "composer_busy" });
		expect(await first).toMatchObject({ reason: "not_submitted" });
	});

	test("another instance is refused, and an OMP with no composer to type into offers no such cap", async () => {
		const s = await setup();
		s.omp.idle = true;
		expect(await s.ask({ op: "run_command", name: "new" }, { ...s.instance, nonce: "other" })).toEqual({ id: OTHER, ok: false, reason: "instance_changed" });
		expect(s.omp.pressed).toEqual([]);
	});
});

test("state reports running bash/eval watcher jobs from getAsyncJobSnapshot and skips task subagents", async () => {
	const s = await setup();
	(s.ctx as unknown as { getAsyncJobSnapshot?: () => unknown }).getAsyncJobSnapshot = () => ({
		running: [
			{ id: "bg_1", type: "bash", status: "running", label: "tail -f /var/log/app.log", intent: "Watching app logs", caption: "24 lines", startTime: 1700000000000 },
			{ id: "task_1", type: "task", status: "running", label: "Subagent", startTime: 1700000001000 },
			{ id: "eval_1", type: "eval", status: "running", label: "bench.py", startTime: 1700000002000 },
		],
		recent: [],
	});
	const reply = (await s.ask({ op: "state" })) as { state: { jobs?: unknown[] } };
	expect(reply.state.jobs).toEqual([
		{ id: "bg_1", type: "bash", status: "running", label: "tail -f /var/log/app.log", intent: "Watching app logs", caption: "24 lines", startTime: 1700000000000 },
		{ id: "eval_1", type: "eval", status: "running", label: "bench.py", startTime: 1700000002000 },
	]);
});

describe("rewind", () => {
	test("rewinds an idle OMP session to a user entry via navigateTree and persists the leaf", async () => {
		const s = await setup();
		s.omp.idle = true;
		expect(s.sidecar.caps).toContain("rewind");
		expect(await s.ask({ op: "rewind", entry: "u1" })).toEqual({ id: OTHER, ok: true });
		expect(s.navigated).toEqual(["u1"]);
		expect(s.omp.editor).toBe("");
		expect(s.entries.some(e => e.type === "custom" && (e.data as { rewind?: string })?.rewind === "u1")).toBe(true);
	});

	test("refuses rewind while working, for non-user entries, or missing entries", async () => {
		const s = await setup();
		s.omp.idle = false;
		expect(await s.ask({ op: "rewind", entry: "u1" })).toEqual({ id: OTHER, ok: false, reason: "agent_working" });
		s.omp.idle = true;
		expect(await s.ask({ op: "rewind", entry: "a1" })).toEqual({ id: OTHER, ok: false, reason: "not_found" });
		expect(await s.ask({ op: "rewind", entry: "missing" })).toEqual({ id: OTHER, ok: false, reason: "not_found" });
		expect(s.navigated).toEqual([]);
	});
});
