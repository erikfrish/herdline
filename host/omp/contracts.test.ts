import { afterEach, expect, test } from "bun:test";
import * as fs from "node:fs";
import * as path from "node:path";
import { CONTROL_OPS, IMAGE_LIMIT, LINE_MAX, COMMANDS_MAX, MODELS_MAX, ownsRole } from "./herdline-ingress";
import { REASONS, EXTENSION_VERSION, IMAGE_TYPES } from "./ingress-wire";
import { holdsRole } from "./ingress-roles";
import constants from "./herdline-constants.json" with { type: "json" };
import { ID, cleanup, setup } from "./test-fakes";

afterEach(async () => {
	for (const done of cleanup.splice(0)) await done();
});

const here = import.meta.dir;
const FIXTURES = path.join(here, "..", "..", "contracts", "fixtures", "ingress");

/**
 * Golden file: what this extension answers, shared with the Rust and Kotlin
 * tests that read it. `UPDATE_FIXTURES=1 bun test host/omp` rewrites them.
 */
function golden(name: string, value: unknown): void {
	const file = path.join(FIXTURES, `${name}.json`);
	const text = `${JSON.stringify(value, null, 2)}\n`;
	if (process.env.UPDATE_FIXTURES === "1") {
		fs.mkdirSync(FIXTURES, { recursive: true });
		fs.writeFileSync(file, text);
		return;
	}
	expect(fs.readFileSync(file, "utf8")).toBe(text);
}

/** The one thing a sidecar draws at random. */
const NONCE = "fixture-nonce-0123456789abcdef";
const fixed = (sidecar: { [key: string]: unknown }) => ({ ...sidecar, nonce: NONCE });

test("the constants this host code reads are the contract's", () => {
	expect(CONTROL_OPS).toEqual(constants.wire_ops.control as never);
	expect(REASONS).toEqual(constants.refusal_reasons as never);
	expect(LINE_MAX).toBe(constants.limits.host_line_max);
	expect(IMAGE_LIMIT).toBe(constants.limits.image_bytes);
	expect(COMMANDS_MAX).toBe(constants.limits.commands_max);
	expect(MODELS_MAX).toBe(constants.limits.models_max);
	expect([...IMAGE_TYPES]).toEqual(constants.image_mime_types);
	expect(EXTENSION_VERSION).toBe(constants.extension.version);
});

test("every file the hook runs from is in the contract's list, and nothing else is", () => {
	const shipped = fs
		.readdirSync(here)
		.filter(name => (name.endsWith(".ts") && !name.endsWith(".test.ts") && name !== "test-fakes.ts") || name === "herdline-constants.json")
		.sort();
	expect(shipped).toEqual([...constants.hook_files].sort());
	for (const entry of constants.hook_entry_points) expect(constants.hook_files).toContain(entry);
});

test("the sidecar names the extension's version, additively", async () => {
	const s = await setup();
	expect(s.sidecar.ext).toBe(EXTENSION_VERSION);
	expect(s.sidecar.v).toBe(constants.ingress.wire_version);
});

test("a newer copy of the extension takes a role an older one holds, and the older one stands down", () => {
	const role = `test-${process.hrtime.bigint()}`;
	const older = "file:///run/user/1/herdline-chat/old/herdline-ingress.ts";
	const newer = "file:///home/u/.omp/agent/extensions/herdline-chat/herdline-ingress.ts";
	expect(ownsRole(role, older, 1)).toBe(true);
	expect(ownsRole(role, newer, 1)).toBe(false);
	expect(ownsRole(role, newer, 2)).toBe(true);
	expect(ownsRole(role, older, 1)).toBe(false);
	expect(holdsRole(role, older)).toBe(false);
	expect(holdsRole(role, newer)).toBe(true);
});

test("golden: the sidecars", async () => {
	const full = await setup();
	golden("sidecar-full", fixed(full.sidecar));
	const basic = await setup({ hooks: false });
	golden("sidecar-basic", fixed(basic.sidecar));
});

test("golden: send, status, state and control replies", async () => {
	const s = await setup();
	s.queue.steering.push({ text: "queued earlier", requestId: "2b3d4e5f-0f8e-4e5f-8a9b-0c1d2e3f4a5b" });
	s.queue.followUp.push({ text: "after the turn" });
	s.pi.events.emit("task:subagent:progress", {
		parentToolCallId: "call-1",
		progress: { id: "Parser", agent: "scout", status: "running", stage: "reading parser", requests: 3, recentOutput: ["latest", "earlier"] },
	});
	golden("status-uncertain", await s.ask({ op: "status" }));
	// Working: a steer is queued by OMP and accepted.
	golden("send-accepted", await s.send({ id: ID }));
	golden("status-accepted", await s.ask({ op: "status" }, s.instance, ID));
	golden("send-replayed", await s.send({ id: ID }));
	golden("send-uncertain", await s.send({ id: ID, text: "changed after the id was used" }));
	golden("send-refused-instance", await s.send({ id: "3c4d5e6f-1a2b-4a8b-9c0d-1e2f3a4b5c6d", instance: { ...s.instance, nonce: "other" } }));
	s.omp.dialogOpen = true;
	golden("send-refused-dialog", await s.send({ id: "4d5e6f1a-2b3c-4a8b-9c0d-1e2f3a4b5c6d" }));
	s.omp.dialogOpen = false;
	s.omp.idle = true;
	s.omp.onSend = call => {
		queueMicrotask(() => s.fire("message_end", { message: { role: "user", requestId: call.options.requestId } }));
		return new Promise(() => {});
	};
	golden("send-admitted", await s.send({ id: "5e6f1a2b-3c4d-4a8b-9c0d-1e2f3a4b5c6d" }));
	golden("withdraw", await s.ask({ op: "withdraw" }, s.instance, "2b3d4e5f-0f8e-4e5f-8a9b-0c1d2e3f4a5b"));
	s.omp.idle = false;
	golden("abort", await s.ask({ op: "abort", instance: s.instance }));
	s.omp.dialogs = [{ id: "d1", kind: "ask", questions: [{ id: "q", question: "Proceed?", options: [{ label: "Yes" }] }] }];
	golden("dialogs", await s.ask({ op: "dialogs" }));
	golden("dialog-submit", await s.ask({ op: "dialog_submit", dialogId: "d1", answer: { selected: ["Yes"] } }));
	golden("caps", await s.ask({ op: "caps" }));
	golden("commands", await s.ask({ op: "commands" }));
	golden("models", await s.ask({ op: "models" }));
	golden("context", await s.ask({ op: "context" }));
	golden("control-refused", await s.ask({ op: "set_thinking", level: "ultra" }));
});
