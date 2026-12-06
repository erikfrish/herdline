import { afterEach, describe, expect, test } from "bun:test";
import * as net from "node:net";
import { ARG_CHARS, LIVE_MS, type LiveTool, type LiveUpdate, LiveReply, OUT_CHARS, PUSH_CHARS, TOOLS_MAX } from "./live-reply";
import { cleanup, ID, setup } from "./test-fakes";

afterEach(async () => {
	while (cleanup.length > 0) await cleanup.pop()?.();
});

type Block = { [key: string]: unknown };

/** What a reader that applies every push in order holds, as the core does. */
function replay(updates: LiveUpdate[]): { ts?: number; blocks: Block[]; ended: boolean; tools: Record<string, LiveTool> } {
	let ts: number | undefined;
	let blocks: Block[] = [];
	let ended = false;
	let tools: Record<string, LiveTool> = {};
	for (const update of updates) {
		if (update.ts !== ts || update.reset) {
			ts = update.ts;
			blocks = [];
			ended = false;
			tools = {};
		}
		for (const part of update.parts ?? []) {
			if (part.type === "toolCall") blocks[part.i] = { type: "toolCall", id: part.id, name: part.name, arguments: part.args };
			else if (part.set !== undefined) blocks[part.i] = { type: part.type, [part.type]: part.set };
			else blocks[part.i] = { type: part.type, [part.type]: String(blocks[part.i]?.[part.type] ?? "") + part.add };
		}
		for (const tool of update.tools ?? []) tools[tool.id] = tool;
		if (update.end) ended = true;
	}
	return { ts, blocks, ended, tools };
}

const sleep = (ms: number) => new Promise(resolve => setTimeout(resolve, ms));

function assistant(ts: number, content: Block[]) {
	return { role: "assistant", timestamp: ts, content };
}
// The coalescing is a timer against the real clock; its intervals here are kept to tens of ms.

describe("the live reply", () => {
	test("a burst of deltas is one push per interval, the first at once, and appends rebuild the text", async () => {
		const pushed: LiveUpdate[] = [];
		const live = new LiveReply(update => pushed.push(update), 40);
		const message = assistant(7, [{ type: "text", text: "" }]);
		let text = "";
		message.content[0].text = (text += "He");
		live.update(message);
		await sleep(5);
		// The first push goes at once, not after an interval.
		expect(pushed).toHaveLength(1);
		expect(pushed[0]).toEqual({ ts: 7, reset: true, parts: [{ i: 0, type: "text", set: "He" }] });
		for (const token of ["llo", ", ", "wor", "ld", "!"]) {
			message.content[0].text = (text += token);
			live.update(message);
		}
		await sleep(5);
		expect(pushed).toHaveLength(1);
		await sleep(60);
		expect(pushed).toHaveLength(2);
		expect(pushed[1]).toEqual({ ts: 7, parts: [{ i: 0, type: "text", add: "llo, world!" }] });
		expect(replay(pushed).blocks).toEqual([{ type: "text", text: "Hello, world!" }]);
		// Nothing changed: no push.
		live.update(message);
		await sleep(60);
		expect(pushed).toHaveLength(2);
		live.clear();
	});

	test("thinking, a rewritten block and a tool call keep their indexes; the tool call goes only when it changes", () => {
		const pushed: LiveUpdate[] = [];
		const live = new LiveReply(update => pushed.push(update), 0);
		const message = assistant(9, [{ type: "thinking", thinking: "Let me" }, { type: "text", text: "Plan: a" }]);
		live.update(message);
		live.flush();
		message.content[0].thinking = "Let me look";
		// Rewritten, not appended: it goes whole.
		message.content[1].text = "Plan: b";
		message.content.push({ type: "toolCall", id: "c1", name: "write", arguments: { path: "a.md", content: "x".repeat(ARG_CHARS + 10) } });
		live.update(message);
		live.flush();
		const last = pushed.at(-1) as LiveUpdate;
		expect(last.parts?.[0]).toEqual({ i: 0, type: "thinking", add: " look" });
		expect(last.parts?.[1]).toEqual({ i: 1, type: "text", set: "Plan: b" });
		const call = last.parts?.[2] as { args: { content: string } };
		expect(call.args.content).toHaveLength(ARG_CHARS);
		const count = pushed.length;
		live.update(message);
		live.flush();
		expect(pushed).toHaveLength(count);
		expect(replay(pushed).blocks.map(block => block.type)).toEqual(["thinking", "text", "toolCall"]);
		live.clear();
	});

	test("a long text goes in bounded pushes, never split inside a surrogate pair", async () => {
		const pushed: LiveUpdate[] = [];
		const live = new LiveReply(update => pushed.push(update), 1);
		const text = `${"a".repeat(PUSH_CHARS - 1)}😀${"b".repeat(100)}`;
		live.update(assistant(3, [{ type: "text", text }]));
		await sleep(40);
		expect(pushed.length).toBeGreaterThan(1);
		for (const update of pushed) {
			for (const part of update.parts ?? []) {
				const chunk = part.type === "toolCall" ? "" : (part.add ?? part.set ?? "");
				expect(chunk.length).toBeLessThanOrEqual(PUSH_CHARS);
				expect(/[\ud800-\udbff]$/.test(chunk)).toBe(false);
			}
		}
		expect(replay(pushed).blocks[0].text).toBe(text);
		live.clear();
	});

	test("message_end sends what is left and the end; a new message starts afresh; a late reader gets the whole", () => {
		const pushed: LiveUpdate[] = [];
		const live = new LiveReply(update => pushed.push(update), 1000);
		const message = assistant(5, [{ type: "text", text: "Hi" }]);
		live.update(message);
		live.flush();
		message.content[0].text = "Hi there";
		live.update(message);
		live.end(message);
		expect(replay(pushed)).toEqual({ ts: 5, blocks: [{ type: "text", text: "Hi there" }], ended: true, tools: {} });
		expect(live.snapshot()).toEqual({ ts: 5, reset: true, parts: [{ i: 0, type: "text", set: "Hi there" }], end: true });
		live.update(assistant(6, [{ type: "text", text: "Next" }]));
		live.flush();
		expect(replay(pushed)).toEqual({ ts: 6, blocks: [{ type: "text", text: "Next" }], ended: false, tools: {} });
		// Only assistant messages with a timestamp.
		live.update({ role: "user", timestamp: 8, content: [{ type: "text", text: "no" }] });
		live.flush();
		expect(replay(pushed).ts).toBe(6);
		live.clear();
		expect(live.snapshot()).toBeUndefined();
	});

	test("a tool call runs live: started, its output as it grows, then done with its duration; a late reader gets it", async () => {
		const pushed: LiveUpdate[] = [];
		const live = new LiveReply(update => pushed.push(update), 1000);
		const call = { type: "toolCall", id: "c1", name: "bash", arguments: { command: "seq 3" } };
		live.end(assistant(5, [{ type: "text", text: "Run it" }, call]));
		const before = pushed.length;
		live.toolStarted("c1");
		live.flush();
		expect(pushed.slice(before)).toEqual([{ ts: 5, tools: [{ id: "c1", state: "running", out: "" }] }]);
		live.toolUpdated("c1", { content: [{ type: "text", text: "1\n" }] });
		live.toolUpdated("c1", { content: [{ type: "text", text: "1\n2\n" }] });
		live.flush();
		expect(pushed.at(-1)).toEqual({ ts: 5, tools: [{ id: "c1", state: "running", out: "1\n2\n" }] });
		await sleep(2);
		live.toolEnded("c1", { content: [{ type: "text", text: "1\n2\n3\n" }] }, false);
		live.flush();
		const ended = pushed.at(-1)?.tools?.[0] as LiveTool;
		expect(ended).toMatchObject({ id: "c1", state: "done", out: "1\n2\n3\n" });
		expect(ended.ms).toBeGreaterThanOrEqual(2);
		// After its end nothing more of it goes.
		live.toolUpdated("c1", { content: [{ type: "text", text: "late" }] });
		const count = pushed.length;
		live.flush();
		expect(pushed).toHaveLength(count);
		expect(replay(pushed).tools).toEqual({ c1: ended });
		expect(live.snapshot()?.tools).toEqual([ended]);
		expect(live.snapshot()?.end).toBe(true);
		// A failed call says so; a call with no id is no call.
		live.toolStarted("c2");
		live.toolEnded("c2", { content: [{ type: "text", text: "boom" }] }, true);
		live.toolStarted("");
		live.flush();
		expect(pushed.at(-1)?.tools).toEqual([expect.objectContaining({ id: "c2", state: "error", out: "boom" })]);
		// The next message forgets the calls of this one.
		live.update(assistant(6, [{ type: "text", text: "After" }]));
		live.flush();
		expect(replay(pushed).tools).toEqual({});
		expect(live.snapshot()?.tools).toBeUndefined();
		// With no message held, a call belongs to none.
		live.clear();
		live.toolStarted("c3");
		live.flush();
		expect(live.snapshot()).toBeUndefined();
	});

	test("a tool's output is its last characters, without terminal escapes or half a surrogate pair; calls are bounded", () => {
		const pushed: LiveUpdate[] = [];
		const live = new LiveReply(update => pushed.push(update), 1000);
		live.end(assistant(5, [{ type: "text", text: "Go" }]));
		const long = `${"x".repeat(OUT_CHARS * 3)}\u001b[31m😀${"y".repeat(OUT_CHARS - 2)}\u001b[0m\n`;
		live.toolUpdated("c1", { content: [{ type: "text", text: "head" }, { type: "image", data: "…" }, { type: "text", text: long }] });
		live.flush();
		const out = (pushed.at(-1)?.tools?.[0] as LiveTool).out;
		expect(out.length).toBeLessThanOrEqual(OUT_CHARS);
		expect(out.endsWith(`${"y".repeat(OUT_CHARS - 2)}\n`)).toBe(true);
		expect(out).not.toContain("\u001b");
		expect(/^[\udc00-\udfff]/.test(out)).toBe(false);
		for (let i = 0; i < TOOLS_MAX + 5; i++) live.toolStarted(`t${i}`);
		live.flush();
		expect(Object.keys(replay(pushed).tools)).toHaveLength(TOOLS_MAX);
		live.clear();
	});

	test("a tool's output in bursts is one push per interval, read as it is when the push goes", async () => {
		const pushed: LiveUpdate[] = [];
		const live = new LiveReply(update => pushed.push(update), 40);
		live.end(assistant(5, [{ type: "text", text: "Go" }]));
		await sleep(50);
		const before = pushed.length;
		live.toolStarted("c1");
		let text = "";
		for (let i = 0; i < 20; i++) live.toolUpdated("c1", { content: [{ type: "text", text: (text += `line ${i}\n`) }] });
		await sleep(5);
		// The first goes at once (a timer of no wait), with all that came before it.
		expect(pushed.slice(before)).toEqual([{ ts: 5, tools: [{ id: "c1", state: "running", out: text }] }]);
		for (let i = 20; i < 40; i++) live.toolUpdated("c1", { content: [{ type: "text", text: (text += `line ${i}\n`) }] });
		await sleep(5);
		expect(pushed).toHaveLength(before + 1);
		await sleep(60);
		expect(pushed.slice(before + 1)).toEqual([{ ts: 5, tools: [{ id: "c1", state: "running", out: text }] }]);
		live.clear();
	});
});

test("over the socket: only a subscribed client gets live pushes, first the reply so far", async () => {
	const s = await setup();
	const open = () => {
		const client = net.createConnection(s.ingress.socket as string);
		cleanup.unshift(async () => {
			client.destroy();
		});
		const lines: { [key: string]: unknown }[] = [];
		let buffer = "";
		client.setEncoding("utf8");
		client.on("data", (chunk: string) => {
			buffer += chunk;
			for (let at = buffer.indexOf("\n"); at >= 0; at = buffer.indexOf("\n")) {
				lines.push(JSON.parse(buffer.slice(0, at)));
				buffer = buffer.slice(at + 1);
			}
		});
		return { client, lines };
	};
	const message = { role: "assistant", timestamp: 11, content: [{ type: "text", text: "Wri" }] };
	await s.fire("message_update", { type: "message_update", message });
	await sleep(LIVE_MS + 20);
	const plain = open();
	const reader = open();
	reader.client.write(`${JSON.stringify({ v: 1, id: ID, op: "live" })}\n`);
	await sleep(50);
	expect(reader.lines).toEqual([
		{ live: { ts: 11, reset: true, parts: [{ i: 0, type: "text", set: "Wri" }] } },
		{ id: ID, live: 1 },
	]);
	message.content[0].text = "Writing";
	await s.fire("message_update", { type: "message_update", message });
	await s.fire("message_end", { type: "message_end", message });
	await sleep(50);
	expect(reader.lines.slice(2)).toEqual([
		{ live: { ts: 11, parts: [{ i: 0, type: "text", add: "ting" }] } },
		{ live: { ts: 11, end: true } },
	]);
	expect(plain.lines).toEqual([]);
	await s.fire("tool_execution_start", { type: "tool_execution_start", toolCallId: "c1", toolName: "bash", args: {} });
	await s.fire("tool_execution_update", { type: "tool_execution_update", toolCallId: "c1", toolName: "bash", args: {}, partialResult: { content: [{ type: "text", text: "line 1" }] } });
	await sleep(LIVE_MS + 30);
	expect(reader.lines.slice(4)).toEqual([{ live: { ts: 11, tools: [{ id: "c1", state: "running", out: "line 1" }] } }]);
});
