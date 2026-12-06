import { afterEach, describe, expect, test } from "bun:test";
import * as net from "node:net";
import { ARG_CHARS, LIVE_MS, type LiveUpdate, LiveReply, PUSH_CHARS } from "./live-reply";
import { cleanup, ID, setup } from "./test-fakes";

afterEach(async () => {
	while (cleanup.length > 0) await cleanup.pop()?.();
});

type Block = { [key: string]: unknown };

/** What a reader that applies every push in order holds, as the core does. */
function replay(updates: LiveUpdate[]): { ts?: number; blocks: Block[]; ended: boolean } {
	let ts: number | undefined;
	let blocks: Block[] = [];
	let ended = false;
	for (const update of updates) {
		if (update.ts !== ts || update.reset) {
			ts = update.ts;
			blocks = [];
			ended = false;
		}
		for (const part of update.parts ?? []) {
			if (part.type === "toolCall") blocks[part.i] = { type: "toolCall", id: part.id, name: part.name, arguments: part.args };
			else if (part.set !== undefined) blocks[part.i] = { type: part.type, [part.type]: part.set };
			else blocks[part.i] = { type: part.type, [part.type]: String(blocks[part.i]?.[part.type] ?? "") + part.add };
		}
		if (update.end) ended = true;
	}
	return { ts, blocks, ended };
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
		expect(replay(pushed)).toEqual({ ts: 5, blocks: [{ type: "text", text: "Hi there" }], ended: true });
		expect(live.snapshot()).toEqual({ ts: 5, reset: true, parts: [{ i: 0, type: "text", set: "Hi there" }], end: true });
		live.update(assistant(6, [{ type: "text", text: "Next" }]));
		live.flush();
		expect(replay(pushed)).toEqual({ ts: 6, blocks: [{ type: "text", text: "Next" }], ended: false });
		// Only assistant messages with a timestamp.
		live.update({ role: "user", timestamp: 8, content: [{ type: "text", text: "no" }] });
		live.flush();
		expect(replay(pushed).ts).toBe(6);
		live.clear();
		expect(live.snapshot()).toBeUndefined();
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
});
