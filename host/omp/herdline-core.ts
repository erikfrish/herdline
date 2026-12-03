/** Opt-in OMP (or Pi) identity and status for Herdline's herdr-core backend.
 * Loaded with `omp -e /path/to/herdline-core.ts` inside an hc terminal, or
 * from OMP's own discovery once the user installed it there
 * (host/py/herdr/omp_discovery.py); one copy per process acts.
 * No prompts or configuration changes are performed.
 */
import { spawn } from "node:child_process";
import { accessSync, constants } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";
import type { ExtensionAPI, ExtensionContext } from "@oh-my-pi/pi-coding-agent";
import { holdsRole, inheritedTerminal, isSubagent, ownsRole } from "./ingress-roles";
import { adapt } from "./pi-compat";

/**
 * `herdline.parent` is this process's parent: behind Herdr's `flock` restore
 * it is the terminal's foreground, which proves the labels come from the
 * agent flock runs even after it switched session.
 */
const KEYS = ["herdline.agent", "herdline.session_file", "herdline.session_id", "herdline.pid", "herdline.parent"] as const;

/**
 * One label queue and one owner per process. A handoff or new session loads
 * this extension again in the same process: the newest copy owns the labels,
 * and an older copy shutting down after it must not clear them.
 */
type Shared = { pending: Promise<void>; owner?: object };
const SHARED = Symbol.for("herdline.core.labels");
function shared(): Shared {
	const slots = globalThis as unknown as Record<symbol, Shared | undefined>;
	return (slots[SHARED] ??= { pending: Promise.resolve() });
}

export default function herdlineCore(raw: ExtensionAPI): void {
	// OMP, or Pi (the same labels under its own name; its status is not drawn here).
	const { api: pi, flavor } = adapt(raw);
	const terminal = process.env.HC_TERMINAL_ID;
	if (!terminal || !ownsRole("core", import.meta.url) || inheritedTerminal()) return;
	const command = [...(process.env.PATH ?? "").split(":"), join(homedir(), ".local", "bin")]
		.map(dir => join(dir, "herdr-core"))
		.find(file => { try { accessSync(file, constants.X_OK); return true; } catch { return false; } });
	if (!command) { pi.logger.warn("herdline-core: herdr-core executable not found"); return; }
	const queue = shared();
	const me = {};
	let epoch = 0;
	let stopped = false;
	const label = (values: string[], version: number) => {
		queue.pending = queue.pending.then(() => new Promise<void>(resolve => {
			// Only this copy's latest call, and only while it still owns the labels.
			if (version !== epoch || queue.owner !== me) return resolve();
			const child = spawn(command, ["label", terminal, ...KEYS.map((key, i) => `${key}=${values[i] ?? ""}`)], {
				stdio: "ignore", timeout: 5000,
			});
			child.once("error", error => {
				pi.logger.warn("herdline-core: identity not published", { error: String(error) });
				resolve();
			});
			child.once("close", code => {
				if (code !== 0) pi.logger.warn("herdline-core: identity command failed", { code });
				resolve();
			});
		}));
		return queue.pending;
	};
	const publish = (ctx: ExtensionContext) => {
		if (stopped || !holdsRole("core", import.meta.url)) return queue.pending;
		queue.owner = me;
		const version = ++epoch;
		const file = ctx.sessionManager.getSessionFile();
		const id = ctx.sessionManager.getSessionId();
		return label(file && id ? [flavor, file, id, String(process.pid), String(process.ppid)] : [], version);
	};
	const status = (word: "idle" | "working" | "done" | "error") => {
		if (!stopped && flavor === "omp" && process.stdout.isTTY) process.stdout.write(`\x1b]7501;state=${word}:app=omp\x1b\\`);
	};
	// A subagent's own turns and start are not the terminal's state.
	pi.on("session_start", async (_event, ctx) => { if (isSubagent(ctx)) return; await publish(ctx); status("idle"); });
	pi.on("session_switch", async (_event, ctx) => { if (isSubagent(ctx)) return; await publish(ctx); status(ctx.isIdle() ? "idle" : "working"); });
	// Each turn says again who runs here, so labels lost elsewhere come back by the next prompt.
	pi.on("agent_start", (_event, ctx) => { if (isSubagent(ctx)) return; status("working"); void publish(ctx); });
	pi.on("agent_end", (event, ctx) => {
		if (isSubagent(ctx)) return;
		if (event.willContinue || event.awaitingAsyncWork) { status("working"); return; }
		const last = [...event.messages].reverse().find(message => message.role === "assistant");
		const reason = last && "stopReason" in last ? last.stopReason : undefined;
		status(reason === "error" ? "error" : reason === "aborted" ? "idle" : "done");
	});
	pi.on("session_shutdown", async () => {
		stopped = true;
		// A newer copy in this process took over: its labels stay.
		if (queue.owner !== me) return;
		await label([], ++epoch);
		queue.owner = undefined;
	});
}
