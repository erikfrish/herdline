/**
 * The blocking dialogs an extension opens through `ctx.ui` (`select`,
 * `confirm`, `input` and, on OMP, `editor`), as questions the phone can
 * answer, and the value each call returns for an answer. Pi has no `ask`
 * tool of its own: these are the only questions its agent can be waiting
 * on; its `editor` and `custom` take no abort signal and stay the
 * terminal's. OMP's `editor` does take one.
 */
import type { DialogAnswer, DialogQuestion } from "./herdline-dialogs";

export interface PiDialog {
	questions(args: unknown[]): DialogQuestion[];
	/** What the call returns for [answers], or undefined when they do not fit. */
	result(args: unknown[], answers: DialogAnswer[]): unknown;
	/** What the call returns when it is closed unanswered, as Esc does. */
	cancelled?: unknown;
}

const text = (value: unknown): string => (typeof value === "string" ? value : "");
const YES = "Yes";
const NO = "No";

/** A select item: a bare label, or (OMP) `{label, description?}`. */
function item(value: unknown): { label: string; description?: string } {
	if (typeof value === "string") return { label: value };
	if (typeof value !== "object" || value === null) return { label: "" };
	const { label, description } = value as { label?: unknown; description?: unknown };
	return { label: text(label), ...(text(description) ? { description: text(description) } : {}) };
}

/** The one answer: a single option's label, or the free text of a text question. */
function only(answers: DialogAnswer[]): DialogAnswer | undefined {
	return answers.length === 1 && answers[0]?.id === "q" ? answers[0] : undefined;
}

export const PI_DIALOGS: { [call: string]: PiDialog } = {
	select: {
		questions: ([title, options]) => [
			{
				id: "q",
				question: text(title),
				options: (Array.isArray(options) ? options : []).map(item).filter(o => o.label !== ""),
			},
		],
		result: ([, options], answers) => {
			const answer = only(answers);
			if (!answer || answer.other !== undefined || answer.selected.length !== 1) return undefined;
			const labels = (Array.isArray(options) ? options : []).map(o => item(o).label);
			return labels.includes(answer.selected[0] as string) ? answer.selected[0] : undefined;
		},
	},
	confirm: {
		questions: ([title, message]) => [
			{
				id: "q",
				question: text(message) || text(title),
				...(text(message) ? { header: text(title) } : {}),
				options: [{ label: YES }, { label: NO }],
			},
		],
		result: (_args, answers) => {
			const answer = only(answers);
			if (!answer || answer.other !== undefined || answer.selected.length !== 1) return undefined;
			return answer.selected[0] === YES ? true : answer.selected[0] === NO ? false : undefined;
		},
		cancelled: false,
	},
	input: {
		questions: ([title, placeholder, options]) => [
			{
				id: "q",
				question: text(title),
				options: [],
				// A secret input (OMP's `secret`) is a password field: masked, and never kept by the phone.
				text: typeof options === "object" && options !== null && "secret" in options && options.secret === true ? "password" : "text",
				other: true,
				...(text(placeholder) ? { description: text(placeholder) } : {}),
			},
		],
		result: (_args, answers) => {
			const answer = only(answers);
			return answer && answer.selected.length === 0 ? answer.other : undefined;
		},
	},
};

/** OMP's dialogs: Pi's, and its `editor` (title, prefill), which takes an abort signal. */
export const OMP_DIALOGS: { [call: string]: PiDialog } = {
	...PI_DIALOGS,
	editor: {
		questions: ([title, prefill]) => [
			{
				id: "q",
				question: text(title),
				options: [],
				text: "textarea",
				other: true,
				...(text(prefill) ? { initial: { selected: [], text: text(prefill) } } : {}),
			},
		],
		result: (args, answers) => PI_DIALOGS.input?.result(args, answers),
	},
};
