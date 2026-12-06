/**
 * The endpoint's socket: a private directory, a 0600 unix socket, and
 * newline-delimited JSON lines answered in order per client.
 */
import * as fs from "node:fs";
import * as net from "node:net";
import type { ExtensionAPI } from "@oh-my-pi/pi-coding-agent";
import { LINE_MAX, UUID } from "./ingress-wire";

/** [dir] made 0700 if missing, and only used when it is a real directory of this user's, 0700. */
export function privateDir(dir: string): boolean {
	try {
		fs.mkdirSync(dir, { mode: 0o700 });
	} catch (error) {
		if ((error as NodeJS.ErrnoException).code !== "EEXIST") return false;
	}
	const stat = fs.lstatSync(dir);
	return (
		stat.isDirectory() &&
		!stat.isSymbolicLink() &&
		stat.uid === process.getuid?.() &&
		(stat.mode & 0o777) === 0o700
	);
}

/** Bytes a live subscriber may leave unread before it is dropped. */
export const LIVE_BACKLOG = 1024 * 1024;

export class Endpoint {
	readonly #pi: ExtensionAPI;
	readonly #handle: (request: unknown, client: net.Socket) => Promise<object | undefined>;
	readonly #clients = new Set<net.Socket>();
	/** The clients that asked for the live reply ([pushLive]). */
	readonly #live = new Set<net.Socket>();
	#server: net.Server | undefined;

	constructor(pi: ExtensionAPI, handle: (request: unknown, client: net.Socket) => Promise<object | undefined>) {
		this.#pi = pi;
		this.#handle = handle;
	}

	/** Listens on [socket], created 0600 from the start, never briefly open. */
	listen(socket: string): Promise<void> {
		const server = net.createServer(client => this.#serve(client));
		const { promise, resolve, reject } = Promise.withResolvers<void>();
		const umask = process.umask(0o077);
		server.once("error", error => {
			process.umask(umask);
			reject(error);
		});
		server.listen(socket, () => {
			process.umask(umask);
			fs.chmodSync(socket, 0o600);
			this.#server = server;
			resolve();
		});
		return promise;
	}

	/** Sends [message] as one line to every connected client. */
	push(message: object): void {
		const line = `${JSON.stringify(message)}\n`;
		for (const client of this.#clients) if (!client.destroyed) client.write(line);
	}

	/** [client] gets every [pushLive] from now on, until it closes. */
	subscribe(client: net.Socket): void {
		if (!client.destroyed) this.#live.add(client);
	}

	/**
	 * Sends [message] as one line to every subscribed client. A client that stopped reading
	 * ({@link LIVE_BACKLOG} unsent) is dropped rather than buffered for: it subscribes again
	 * and starts from a whole snapshot.
	 */
	pushLive(message: object): void {
		if (this.#live.size === 0) return;
		const line = `${JSON.stringify(message)}\n`;
		for (const client of this.#live) {
			if (client.destroyed) this.#live.delete(client);
			else if (client.writableLength > LIVE_BACKLOG) client.destroy();
			else client.write(line);
		}
	}

	/** Disconnects every client and stops listening. */
	async close(): Promise<void> {
		for (const client of this.#clients) client.destroy();
		this.#clients.clear();
		this.#live.clear();
		const server = this.#server;
		this.#server = undefined;
		if (!server) return;
		const { promise, resolve } = Promise.withResolvers<void>();
		server.close(() => resolve());
		await promise;
	}

	/** One client: lines answered in order. The socket is never ended first; the client closes it. */
	#serve(client: net.Socket): void {
		this.#clients.add(client);
		client.setEncoding("utf8");
		let buffer = "";
		let chain = Promise.resolve();
		client.on("data", (chunk: string) => {
			buffer += chunk;
			if (buffer.length > LINE_MAX && !buffer.includes("\n")) {
				client.destroy();
				return;
			}
			let at = buffer.indexOf("\n");
			while (at >= 0) {
				const line = buffer.slice(0, at);
				buffer = buffer.slice(at + 1);
				chain = chain.then(() => this.#answer(client, line));
				at = buffer.indexOf("\n");
			}
		});
		client.on("error", () => {});
		client.on("close", () => {
			this.#clients.delete(client);
			this.#live.delete(client);
		});
	}

	async #answer(client: net.Socket, line: string): Promise<void> {
		if (line.length > LINE_MAX) return;
		let request: unknown;
		try {
			request = JSON.parse(line);
		} catch {
			return;
		}
		let reply: object | undefined;
		try {
			reply = await this.#handle(request, client);
		} catch (error) {
			this.#pi.logger.warn("herdline-ingress: request failed", { error: String(error) });
			const id = (request as { id?: unknown }).id;
			// Whatever happened, nothing here may read as refused: the request may have gone.
			reply = typeof id === "string" && UUID.test(id) ? { id, outcome: "uncertain" } : undefined;
		}
		// Compact JSON: Herdline finds its answer by the literal `"id":"<uuid>"`.
		if (reply && !client.destroyed) client.write(`${JSON.stringify(reply)}\n`);
	}
}
