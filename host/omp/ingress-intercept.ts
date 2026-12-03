/**
 * Dialog intercept: the `ask` tool's dialogs of a plain TUI omp, also open to
 * an answer from the socket. The dialogs OMP is waiting on are listed here by
 * id; whichever answer comes first, the terminal's or Herdline's, wins.
 */
import type { ExtensionAPI, ExtensionContext } from "@oh-my-pi/pi-coding-agent";
import {
	type AskDialogQuestion,
	type DialogAnswer,
	type DialogQuestion,
	askQuestions,
	askResult,
	formQuestions,
	formResult,
	parseForm,
} from "./herdline-dialogs";
import { PI_DIALOGS } from "./pi-dialogs";

/** A dialog of OMP's waiting for its answer: from its own terminal dialog or from the socket. */
export interface PendingDialog {
	id: string;
	questions: DialogQuestion[];
	at: number;
	/** Resolves the dialog with Herdline's answers; false when they do not fit its questions. */
	answer: (answers: DialogAnswer[]) => boolean;
	/** Closes the dialog as Esc does in the terminal: no result. */
	cancel: () => void;
}

/** The object in [object]'s prototype chain that has [name] of its own. */
function ownerOf(object: object, name: string): object | undefined {
	for (let at: object | null = object; at; at = Object.getPrototypeOf(at)) {
		if (Object.hasOwn(at, name)) return at;
	}
	return undefined;
}

/** The options of a `ui` dialog call that matter here: its signal. */
interface DialogOptions {
	signal?: AbortSignal;
	[key: string]: unknown;
}
type DialogCall = (this: unknown, ...args: unknown[]) => Promise<unknown>;
/** The dialog wrappers this module made, so a second session in the process wraps nothing twice. */
const WRAPPED = new WeakSet<object>();

export class DialogBook {
	readonly #pi: ExtensionAPI;
	/** Pi, which has no `ask` tool: the dialogs its extensions open with `select`, `confirm` and `input`. */
	readonly #piDialogs: boolean;
	/** Dialogs of OMP's waiting for an answer, by id. */
	readonly dialogs = new Map<string, PendingDialog>();
	#count = 0;
	/** Whether this process's dialogs go through us: set once the UI's dialog calls are wrapped. */
	#intercepting = false;

	constructor(pi: ExtensionAPI, piDialogs = false) {
		this.#pi = pi;
		this.#piDialogs = piDialogs;
	}

	/**
	 * Wraps the `formDialog` and `askDialog` of [ctx]'s UI, which the `ask` tool calls, so that
	 * each dialog is also open to an answer from the socket. The handler context's `ui` is a
	 * proxy of a per-extension object whose prototype is the session's one UI object, which the
	 * tool's context reads on every call: redefining the call on that object is what the tool
	 * then sees. OMP builds the tool
	 * result from the dialog's result as for a terminal answer. Only where the UI has such
	 * writable calls (not a UI-less or RPC host); true once at least one is wrapped.
	 */
	intercept(ctx: ExtensionContext): boolean {
		const ui = ctx.ui as unknown as { [name: string]: unknown };
		if (!ctx.hasUI || typeof ui !== "object" || ui === null) return this.#intercepting;
		const names = this.#piDialogs ? Object.keys(PI_DIALOGS) : ["formDialog", "askDialog"];
		for (const name of names) {
			try {
				const owner = ownerOf(ui, name);
				const found = owner && Object.getOwnPropertyDescriptor(owner, name);
				const original = found?.value as ((...args: unknown[]) => Promise<unknown>) | undefined;
				if (!owner || !found || typeof original !== "function" || !found.writable || !found.configurable) continue;
				if (WRAPPED.has(original)) {
					this.#intercepting = true;
					continue;
				}
				const wrapper = (...args: unknown[]) =>
					this.#piDialogs
						? this.#piDialog(original, ui, name, args)
						: name === "formDialog"
							? this.#formDialog(original, ui, args[0] as string, args[1] as DialogOptions | undefined)
							: this.#askDialog(original, ui, args[0] as AskDialogQuestion[], args[1] as DialogOptions | undefined);
				WRAPPED.add(wrapper);
				Object.defineProperty(owner, name, { ...found, value: wrapper });
				this.#intercepting = true;
			} catch (error) {
				this.#pi.logger.warn("herdline-ingress: dialog not wrapped", { name, error: String(error) });
			}
		}
		return this.#intercepting;
	}

	/** A Pi `select`, `confirm` or `input`: its signal is the third argument. */
	#piDialog(original: DialogCall, ui: unknown, name: string, args: unknown[]): Promise<unknown> {
		const dialog = PI_DIALOGS[name] as (typeof PI_DIALOGS)[string];
		const options = args[2] as DialogOptions | undefined;
		return this.#race(
			(signal, onAbandon) => original.call(ui, args[0], args[1], { ...options, signal, onAbandon }),
			dialog.questions(args),
			answers => dialog.result(args, answers),
			options,
		);
	}

	#formDialog(original: DialogCall, ui: unknown, html: string, options: DialogOptions | undefined): Promise<unknown> {
		const form = typeof html === "string" ? parseForm(html) : undefined;
		if (!form) return original.call(ui, html, options);
		return this.#race(
			(signal, onAbandon) => original.call(ui, html, { ...options, signal, onAbandon }),
			formQuestions(form),
			answers => formResult(form, answers),
			options,
		);
	}

	#askDialog(original: DialogCall, ui: unknown, questions: AskDialogQuestion[], options: DialogOptions | undefined): Promise<unknown> {
		return this.#race(
			(signal, onAbandon) => original.call(ui, questions, { ...options, signal, onAbandon }),
			askQuestions(questions),
			answers => askResult(questions, answers),
			options,
		);
	}

	/**
	 * Lists a dialog for the socket and runs OMP's own beside it: the first answer wins. A
	 * phone answer that fits closes the terminal's dialog (an abort) and is the dialog's result;
	 * the terminal's own answer, abort or failure is passed on untouched. Either way the
	 * dialog is no longer listed.
	 */
	async #race(
		run: (signal: AbortSignal, onAbandon: () => void) => Promise<unknown>,
		questions: DialogQuestion[],
		build: (answers: DialogAnswer[]) => unknown,
		options: DialogOptions | undefined,
	): Promise<unknown> {
		const id = `d${++this.#count}`;
		const ours = new AbortController();
		const signal = options?.signal ? AbortSignal.any([options.signal, ours.signal]) : ours.signal;
		const { promise: phone, resolve } = Promise.withResolvers<unknown>();
		this.dialogs.set(id, {
			id,
			questions,
			at: Date.now(),
			answer: answers => {
				const result = build(answers);
				if (result === undefined) return false;
				resolve(result);
				return true;
			},
			// OMP's dialogs settle with `undefined` when dismissed; the `ask` tool turns that into
			// its cancelled tool result.
			cancel: () => resolve(undefined),
		});
		// The terminal closes its dialog without settling it when the user abandons it (Esc, a
		// message typed over it) or the caller's signal aborts: either way it is over, unanswered.
		const over = Promise.withResolvers<{ terminal: undefined }>();
		const terminal = run(signal, () => {
			over.resolve({ terminal: undefined });
			(options?.onAbandon as (() => void) | undefined)?.();
		}).then(
			result => ({ terminal: result }) as const,
			(error: unknown) => ({ failed: error }) as const,
		);
		if (options?.signal?.aborted) over.resolve({ terminal: undefined });
		else options?.signal?.addEventListener("abort", () => over.resolve({ terminal: undefined }), { once: true });
		try {
			const first = await Promise.race([terminal, over.promise, phone.then(result => ({ phone: result }) as const)]);
			if ("phone" in first) {
				ours.abort();
				// The terminal's dialog closes on the abort; what it returns is of no use.
				await terminal;
				return first.phone;
			}
			if ("failed" in first) throw first.failed;
			return first.terminal;
		} finally {
			this.dialogs.delete(id);
		}
	}
}
