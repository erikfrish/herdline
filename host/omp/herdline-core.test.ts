import { afterEach, expect, test } from "bun:test";
import * as fs from "node:fs";
import * as os from "node:os";
import * as path from "node:path";
import type { ExtensionAPI } from "@oh-my-pi/pi-coding-agent";
import herdlineCore from "./herdline-core";

type Handler = (event: unknown, ctx: unknown) => unknown;

const cleanup: (() => void)[] = [];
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
function copy(file: string) {
	const handlers = new Map<string, Handler>();
	const pi = { on: (name: string, handler: Handler) => handlers.set(name, handler), logger: { warn: () => {} } };
	herdlineCore(pi as unknown as ExtensionAPI);
	const ctx = { sessionManager: { getSessionFile: () => file, getSessionId: () => path.basename(file, ".jsonl") }, isIdle: () => true };
	return (name: string) => handlers.get(name)?.({}, ctx);
}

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
