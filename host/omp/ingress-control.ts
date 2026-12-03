/**
 * `caps` and the control requests (slash commands, models, thinking, context,
 * the `ask` dialogs), fenced to this exact instance like a send. Nothing here
 * sends a prompt.
 */
import type { ExtensionAPI, ExtensionContext } from "@oh-my-pi/pi-coding-agent";
import type { DialogBook } from "./ingress-intercept";
import { COMMANDS_MAX, CONTROL_OPS, type ControlOp, type Line, MODELS_MAX, type Published, parseAnswers } from "./ingress-wire";

const COMMAND_SOURCES = ["builtin", "skill", "prompt", "extension"];

export class Control {
	readonly #pi: ExtensionAPI;
	readonly #book: DialogBook;
	readonly #same: (published: Published, given: unknown) => boolean;

	constructor(pi: ExtensionAPI, book: DialogBook, same: (published: Published, given: unknown) => boolean) {
		this.#pi = pi;
		this.#book = book;
		this.#same = same;
	}

	/** Whether [op] is one of the requests this module answers. */
	static handles(op: unknown): boolean {
		return op === "caps" || CONTROL_OPS.includes(op as ControlOp);
	}

	/** Answers `{id, ok: true, ...}` or `{id, ok: false, reason}`. */
	async answer(published: Published, id: string, line: Line): Promise<object> {
		const refuse = (reason: string) => ({ id, ok: false, reason });
		if (line.v !== 1) return refuse("version");
		if (!this.#same(published, line.instance)) return refuse("instance_changed");
		const { ctx, caps } = published;
		const op = line.op as string;
		if (op === "caps") return { id, ok: true, caps };
		if (!caps.includes(op as ControlOp)) return refuse("unsupported");
		const dialogs = this.#book.dialogs;
		try {
			switch (op as ControlOp) {
				case "commands":
					return { id, ok: true, commands: this.#commands() };
				case "models":
					return { id, ok: true, ...this.#models(ctx) };
				case "context": {
					const usage = ctx.getContextUsage();
					return {
						id,
						ok: true,
						context: usage
							? { tokens: usage.tokens ?? null, contextWindow: usage.contextWindow ?? null, percent: usage.percent ?? null }
							: null,
					};
				}
				case "ask_dialogs":
					return {
						id,
						ok: true,
						dialogs: [...dialogs.values()].map(d => ({ id: d.id, questions: d.questions, at: d.at })),
					};
				case "ask_answer": {
					const dialog = typeof line.dialog === "string" ? dialogs.get(line.dialog) : undefined;
					if (!dialog) return refuse("gone");
					const answers = parseAnswers(line.answers);
					// One answer per dialog: the first that fits resolves it and unlists it.
					if (!answers || !dialog.answer(answers)) return refuse("bad_answer");
					dialogs.delete(dialog.id);
					return { id, ok: true };
				}
				case "ask_cancel": {
					const dialog = typeof line.dialog === "string" ? dialogs.get(line.dialog) : undefined;
					if (!dialog) return refuse("gone");
					dialog.cancel();
					dialogs.delete(dialog.id);
					return { id, ok: true };
				}
				case "set_model": {
					// `id` names the request, so the model's own id travels as `model`.
					const { provider, model: modelId } = line as { provider?: unknown; model?: unknown };
					const model = ctx.models.list().find(m => m.provider === provider && m.id === modelId);
					if (!model) return refuse("unknown_model");
					return (await this.#pi.setModel(model)) ? { id, ok: true } : refuse("no_key");
				}
				case "set_thinking": {
					const level = line.level;
					if (typeof level !== "string" || !this.#levels(ctx).includes(level)) return refuse("bad_level");
					this.#pi.setThinkingLevel(level as Parameters<ExtensionAPI["setThinkingLevel"]>[0]);
					return { id, ok: true, thinking: this.#pi.getThinkingLevel() ?? null };
				}
			}
		} catch (error) {
			this.#pi.logger.warn("herdline-ingress: control request failed", { op, error: String(error) });
			return refuse("error");
		}
	}

	#commands(): object[] {
		return this.#pi.getCommands().slice(0, COMMANDS_MAX).map(command => {
			const extra = command as { argumentHint?: unknown };
			return {
				name: command.name,
				description: command.description ?? "",
				source: COMMAND_SOURCES.includes(command.source) ? command.source : "extension",
				...(typeof extra.argumentHint === "string" && extra.argumentHint !== "" ? { args: extra.argumentHint } : {}),
			};
		});
	}

	/** The thinking levels the current model takes, as OMP reports them: `off` and its efforts. */
	#levels(ctx: ExtensionContext): string[] {
		const current = ctx.models.current();
		const efforts: string[] = current?.reasoning ? (current.thinking?.efforts ?? []) : [];
		return efforts.length > 0 ? ["off", ...efforts] : [];
	}

	#models(ctx: ExtensionContext): object {
		const describe = (m: ReturnType<ExtensionContext["models"]["list"]>[number]) => ({
			provider: m.provider,
			id: m.id,
			name: m.name,
			contextWindow: m.contextWindow ?? null,
			reasoning: m.reasoning === true,
			cost: m.cost && typeof m.cost.input === "number" ? { input: m.cost.input, output: m.cost.output ?? null } : null,
		});
		const current = ctx.models.current();
		const all = ctx.models.list();
		let items = all.slice(0, MODELS_MAX);
		// The one in use is always there to pick the list's position by.
		if (current && !items.some(m => m.provider === current.provider && m.id === current.id)) items = [current, ...items.slice(1)];
		return {
			current: current ? { provider: current.provider, id: current.id, name: current.name } : null,
			thinking: typeof this.#pi.getThinkingLevel === "function" ? (this.#pi.getThinkingLevel() ?? null) : null,
			levels: this.#levels(ctx),
			items: items.map(describe),
			total: all.length,
		};
	}
}
