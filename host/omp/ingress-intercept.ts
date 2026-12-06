/**
 * Dialog intercept: the dialogs of a plain TUI omp that wait on the user (the `ask` tool's forms, tool
 * approvals, MCP elicitations and an extension's `select`/`confirm`/`input`/`editor`), also open to an
 * answer from the socket. The dialogs OMP is waiting on are listed here by id; whichever answer comes
 * first, the terminal's or Herdline's, wins.
 */
import type { ExtensionAPI, ExtensionContext } from "@oh-my-pi/pi-coding-agent";
import {
	type AskDialogQuestion,
	type DialogAnswer,
	type DialogQuestion,
	type NativeDialog,
	NATIVE_DIALOG_MAX,
	acceptFormAnswer,
	approvalAnswer,
	approvalQuestions,
	approvalResult,
	approvalSnapshot,
	askQuestions,
	askResult,
	deckQuestions,
	deckResult,
	describeForm,
	formQuestions,
	formResult,
	isApprovalPrompt,
	loadOmpForms,
	parseDeck,
	parseForm,
} from "./herdline-dialogs";
import { OMP_DIALOGS, PI_DIALOGS } from "./pi-dialogs";
import { isRecord } from "./ingress-wire";

/** OMP's own form parser, loaded once: a form is then listed as OMP parsed it ([NativeDialog]). */
const OMP_FORMS = await loadOmpForms();

/** A dialog of OMP's waiting for its answer: from its own terminal dialog or from the socket. */
export interface PendingDialog {
	id: string;
	questions: DialogQuestion[];
	at: number;
	/** The dialog's deadline after [at] (OMP's `ask.timeout`), when it has one: it then closes on its own. */
	timeout?: number;
	/** The dialog as OMP's `getOpenDialogs` lists it (a form as OMP parsed it, an approval's answers), when known. */
	native?: NativeDialog;
	/** Resolves the dialog with Herdline's answers; false when they do not fit its questions. */
	answer: (answers: DialogAnswer[]) => boolean;
	/** Resolves the dialog with an answer in the shape OMP's dialog returns ([native]'s); false when it does not fit. */
	answerNative?: (answer: unknown) => boolean;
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

/** The options of a `ui` dialog call that matter here: its signal and deadline. */
interface DialogOptions {
	signal?: AbortSignal;
	timeout?: number;
	[key: string]: unknown;
}
type DialogCall = (this: unknown, ...args: unknown[]) => Promise<unknown>;
/** The dialog wrappers this module made, so a second session in the process wraps nothing twice. */
const WRAPPED = new WeakSet<object>();

/** How a dialog is listed and answered besides its questions. */
interface Listing {
	native?: NativeDialog;
	/** The dialog's result for a native answer, or undefined when it does not fit. */
	accept?: (answer: unknown) => unknown;
	/** The dialog's result when it is closed unanswered. */
	cancelled?: unknown;
}

/** The `ui` dialogs of an OMP: the `ask` tool's, MCP's declinable form, tool approvals, and an extension's. */
const OMP_CALLS = ["formDialog", "askDialog", "declinableFormDialog", "approve", ...Object.keys(OMP_DIALOGS)];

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
	 * Wraps the dialog calls of [ctx]'s UI ([OMP_CALLS]; Pi's [PI_DIALOGS]), which the tools and
	 * extensions call, so that each dialog is also open to an answer from the socket. The handler
	 * context's `ui` is a proxy of a per-extension object whose prototype is the session's one UI
	 * object, which the tool's context reads on every call: redefining the call on that object is
	 * what the tool then sees. OMP builds the tool result from the dialog's result as for a
	 * terminal answer. Only where the UI has such writable calls (not a UI-less or RPC host); true
	 * once at least one is wrapped.
	 */
	intercept(ctx: ExtensionContext): boolean {
		const ui = ctx.ui as unknown as { [name: string]: unknown };
		if (!ctx.hasUI || typeof ui !== "object" || ui === null) return this.#intercepting;
		const names = this.#piDialogs ? Object.keys(PI_DIALOGS) : OMP_CALLS;
		for (const name of names) {
			try {
				const owner = ownerOf(ui, name);
				const found = owner && Object.getOwnPropertyDescriptor(owner, name);
				const original = found?.value as DialogCall | undefined;
				if (!owner || !found || typeof original !== "function" || !found.writable || !found.configurable) continue;
				if (WRAPPED.has(original)) {
					this.#intercepting = true;
					continue;
				}
				const wrapper = (...args: unknown[]) => this.#dialog(original, ui, name, args);
				WRAPPED.add(wrapper);
				Object.defineProperty(owner, name, { ...found, value: wrapper });
				this.#intercepting = true;
			} catch (error) {
				this.#pi.logger.warn("herdline-ingress: dialog not wrapped", { name, error: String(error) });
			}
		}
		return this.#intercepting;
	}

	#dialog(original: DialogCall, ui: unknown, name: string, args: unknown[]): Promise<unknown> {
		switch (name) {
			case "formDialog":
			case "declinableFormDialog":
				return this.#formDialog(original, ui, args[0], args[1] as DialogOptions | undefined, name === "declinableFormDialog");
			case "askDialog":
				return this.#askDialog(original, ui, args[0] as AskDialogQuestion[], args[1] as DialogOptions | undefined);
			case "approve":
				return this.#approve(original, ui, args[0], args[1] as DialogOptions | undefined);
			default:
				return this.#uiDialog(original, ui, name, args);
		}
	}

	/** A `select`, `confirm`, `input` or (OMP) `editor`: its options are the third argument; an editor's own options follow. */
	#uiDialog(original: DialogCall, ui: unknown, name: string, args: unknown[]): Promise<unknown> {
		const dialog = (this.#piDialogs ? PI_DIALOGS : OMP_DIALOGS)[name] as (typeof PI_DIALOGS)[string];
		const options = args[2] as DialogOptions | undefined;
		return this.#race(
			(signal, onAbandon) => original.call(ui, args[0], args[1], { ...options, signal, onAbandon }, ...args.slice(3)),
			dialog.questions(args),
			answers => dialog.result(args, answers),
			options,
			{ cancelled: dialog.cancelled },
		);
	}

	/**
	 * An `ask` form, or (MCP) a declinable one, whose Decline resolves `"decline"` and whose Esc `"cancel"`. A form a
	 * phone can answer is listed with its questions and, where OMP's parser is at hand, as OMP parsed it; a deck is
	 * read as its cards. Anything else is the terminal's alone.
	 */
	#formDialog(original: DialogCall, ui: unknown, html: unknown, options: DialogOptions | undefined, declinable: boolean): Promise<unknown> {
		const form = typeof html === "string" ? parseForm(html) : undefined;
		const deck = form || typeof html !== "string" || declinable ? undefined : parseDeck(html);
		const run = (signal: AbortSignal, onAbandon: () => void) => original.call(ui, html, { ...options, signal, onAbandon });
		if (deck) return this.#race(run, deckQuestions(deck), answers => deckResult(deck, answers), options);
		if (!form || typeof html !== "string") return original.call(ui, html, options);
		const omp = OMP_FORMS?.parseHtmlForm(html);
		const forms = OMP_FORMS;
		const listing: Listing = { cancelled: declinable ? "cancel" : undefined };
		if (forms && omp && omp.cards.length === 0) {
			listing.native = { kind: "formDialog", form: describeForm(forms, omp), ...(declinable ? { declinable: true } : {}) };
			listing.accept = answer =>
				declinable && isRecord(answer) && answer.decline === true
					? "decline"
					: acceptFormAnswer(forms, omp, answer);
		}
		return this.#race(run, formQuestions(form), answers => formResult(form, answers), options, listing);
	}

	#askDialog(original: DialogCall, ui: unknown, questions: AskDialogQuestion[], options: DialogOptions | undefined): Promise<unknown> {
		return this.#race(
			(signal, onAbandon) => original.call(ui, questions, { ...options, signal, onAbandon }),
			askQuestions(questions),
			answers => askResult(questions, answers),
			options,
		);
	}

	/** A tool approval: listed as OMP lists one, answered with one of its answers; closed unanswered it is denied, as OMP does. */
	#approve(original: DialogCall, ui: unknown, prompt: unknown, options: DialogOptions | undefined): Promise<unknown> {
		if (!isApprovalPrompt(prompt)) return original.call(ui, prompt, options);
		return this.#race(
			(signal, onAbandon) => original.call(ui, prompt, { ...options, signal, onAbandon }),
			approvalQuestions(prompt),
			answers => approvalResult(prompt, answers),
			options,
			{ native: approvalSnapshot(prompt), accept: answer => approvalAnswer(prompt, answer), cancelled: "deny" },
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
		listing: Listing = {},
	): Promise<unknown> {
		const id = `d${++this.#count}`;
		const at = Date.now();
		const ours = new AbortController();
		const signal = options?.signal ? AbortSignal.any([options.signal, ours.signal]) : ours.signal;
		const { promise: phone, resolve } = Promise.withResolvers<unknown>();
		const settle = (result: unknown) => {
			if (result === undefined) return false;
			resolve(result);
			return true;
		};
		const timeout = typeof options?.timeout === "number" && options.timeout > 0 ? options.timeout : undefined;
		const native = listing.native && { dialogId: id, source: "ui", submittable: true, cancellable: true, createdAt: at, ...listing.native };
		// A snapshot too large for one reply line (inline pictures) is left out: the questions still answer it.
		const listed = native && JSON.stringify(native).length <= NATIVE_DIALOG_MAX ? native : undefined;
		const accept = listing.accept;
		this.dialogs.set(id, {
			id,
			questions,
			at,
			...(timeout ? { timeout } : {}),
			...(listed && accept ? { native: listed, answerNative: answer => settle(accept(answer)) } : {}),
			answer: answers => settle(build(answers)),
			// OMP's dialogs settle with `undefined` when dismissed (an approval with `deny`, a confirm with `false`);
			// the `ask` tool turns that into its cancelled tool result.
			cancel: () => resolve(listing.cancelled),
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
