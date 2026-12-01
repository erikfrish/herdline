import { afterEach, beforeEach, expect, test } from "bun:test";
import * as fs from "node:fs";
import * as os from "node:os";
import * as path from "node:path";
import type { ExtensionAPI } from "@oh-my-pi/pi-coding-agent";
import herdlineCore from "./herdline-core";

type Handler = (event: unknown, ctx: unknown) => unknown;

const cleanup: (() => void)[] = [];
// Run under an OMP with this hook, the runner inherits that OMP's mark: each test starts as the terminal's first OMP.
beforeEach(() => { delete process.env.HERDLINE_TERMINAL_OWNER; });
afterEach(() => { for (const done of cleanup.splice(0)) done(); });

/** A fake `herdr-core` on PATH that records each `label` call as one line. */
function fakeCore(): string {
	const dir = fs.mkdtempSync(path.join(os.tmpdir(), "hc-"));
	const log = path.join(dir, "labels.log");
	fs.writeFileSync(path.join(dir, "herdr-core"), `#!/bin/sh\nprintf '%s\\n' "$*" >> '${log}'\n`, { mode: 0o755 });
	const env = { PATH: process.env.PATH, HC_TERMINAL_ID: process.env.HC_TERMINAL_ID };
	process.env.PATH = `${dir}:${env.PATH}`;
	process.env.HC_TERMINAL_ID = "t9";
	cleanup.push(() => {
		process.env.PATH = env.PATH;
		process.env.HC_TERMINAL_ID = env.HC_TERMINAL_ID;
		fs.rmSync(dir, { recursive: true, force: true });
	});
	return log;
}

/** One loaded copy of the extension, as OMP loads it for a session. */
function copy(file: string, agent?: { kind: "main" | "sub" }) {
	const handlers = new Map<string, Handler>();
	const pi = { on: (name: string, handler: Handler) => handlers.set(name, handler), logger: { warn: () => {} } };
	herdlineCore(pi as unknown as ExtensionAPI);
	const ctx = { sessionManager: { getSessionFile: () => file, getSessionId: () => path.basename(file, ".jsonl") }, isIdle: () => true, agent };
	return (name: string) => handlers.get(name)?.({ messages: [] }, ctx);
}

test("a subagent in the same process leaves the terminal naming the main session", async () => {
	const log = fakeCore();
	const main = copy("/s/main.jsonl", { kind: "main" });
	await main("session_start");
	const sub = copy("/s/main/Designer.jsonl", { kind: "sub" });
	await sub("session_start");
	await sub("agent_start");
	await sub("session_shutdown");
	const calls = fs.readFileSync(log, "utf8").trim().split("\n");
	expect(calls).toHaveLength(1);
	expect(calls[0]).toContain("herdline.session_file=/s/main.jsonl");
});

test("an OMP another OMP started in the terminal leaves the terminal's labels alone", async () => {
	const log = fakeCore();
	// The terminal's own OMP, an ancestor of this process, marked the environment first.
	process.env.HERDLINE_TERMINAL_OWNER = String(process.ppid);
	try {
		const nested = copy("/s/nested.jsonl", { kind: "main" });
		await nested("session_start");
		await nested("agent_start");
		await nested("session_shutdown");
		expect(fs.existsSync(log)).toBe(false);
	} finally {
		delete process.env.HERDLINE_TERMINAL_OWNER;
	}
});

test("a handoff's old copy shutting down after the new one leaves the new session's labels", async () => {
	const log = fakeCore();
	const old = copy("/s/old.jsonl");
	await old("session_start");
	const next = copy("/s/new.jsonl");
	await next("session_start");
	await old("session_shutdown");
	const calls = fs.readFileSync(log, "utf8").trim().split("\n");
	expect(calls.at(-1)).toContain("herdline.session_file=/s/new.jsonl");
	// The process really ending still clears them.
	await next("session_shutdown");
	expect(fs.readFileSync(log, "utf8").trim().split("\n").at(-1)).toContain("herdline.session_file= ");
});
