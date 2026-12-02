/** Which copy of the extension acts in a process, and whether a session is the terminal's own. */
import type { ExtensionContext } from "@oh-my-pi/pi-coding-agent";
import { EXTENSION_VERSION } from "./ingress-wire";

/** A subagent session (task tool, eval agent(), /tan clone) in the same process; an older OMP says nothing: main. */
export function isSubagent(ctx: ExtensionContext): boolean {
	const agent: unknown = "agent" in ctx ? ctx.agent : undefined;
	return typeof agent === "object" && agent !== null && "kind" in agent && agent.kind === "sub";
}

/** What a process holds for a role: the copy's file, and its version (an older copy stored the bare file). */
interface Holder {
	file: string;
	version: number;
}

function holder(role: string): { roles: Record<symbol, string | Holder | undefined>; key: symbol; held: Holder | undefined } {
	const key = Symbol.for(`herdline.chat.${role}`);
	const roles = globalThis as unknown as Record<symbol, string | Holder | undefined>;
	const value = roles[key];
	return { roles, key, held: typeof value === "string" ? { file: value, version: 0 } : value };
}

/**
 * Whether the copy at [url] (its `import.meta.url`) is this process's one
 * [role]. With the Chat integration installed in OMP's discovery and the
 * app's own `-e` launch, OMP loads two copies from two paths, so two
 * modules; the first one bound keeps the role unless a later copy is of a
 * newer [version], which takes it. The same file bound again (a subagent's
 * rebinding, a re-import with a cache-busting query) keeps it.
 */
export function ownsRole(role: string, url: string, version: number = EXTENSION_VERSION): boolean {
	const { roles, key, held } = holder(role);
	const file = url.split("?")[0];
	if (!held || version > held.version) roles[key] = { file, version };
	return (roles[key] as Holder).file === file;
}

/** Whether the copy at [url] holds [role] now, claiming nothing: a copy a newer one displaced stands down. */
export function holdsRole(role: string, url: string): boolean {
	const { held } = holder(role);
	return held === undefined || held.file === url.split("?")[0];
}

const TERMINAL_OWNER = "HERDLINE_TERMINAL_OWNER";

/**
 * Whether this process only inherited its hc terminal: an OMP that another
 * OMP in the terminal started (a bash tool's `omp -p`, an isolated task)
 * carries the same HC_TERMINAL_ID, and must not label the terminal as its
 * own. The first OMP in a terminal marks the environment with its pid, so
 * every process it starts sees the terminal is taken; the same process
 * asking again (a handoff, a reload) still owns it.
 */
export function inheritedTerminal(): boolean {
	const owner = process.env[TERMINAL_OWNER];
	if (owner && owner !== String(process.pid)) return true;
	process.env[TERMINAL_OWNER] = String(process.pid);
	return false;
}
