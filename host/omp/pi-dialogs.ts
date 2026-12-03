/**
 * The blocking dialogs a Pi extension opens through `ctx.ui` (`select`,
 * `confirm`, `input`), as questions the phone can answer, and the value each
 * call returns for an answer. Pi has no `ask` tool of its own; these are the
 * only questions its agent can be waiting on. `editor` and `custom` take no
 * abort signal and stay the terminal's.
 */
import type { DialogAnswer, DialogQuestion } from "./herdline-dialogs";

export interface PiDialog {
	questions(args: unknown[]): DialogQuestion[];
	/** What the call returns for [answers], or undefined when they do not fit. */
	result(args: unknown[], answers: DialogAnswer[]): unknown;
}

const text = (value: unknown): string => (typeof value === "string" ? value : "");
const YES = "Yes";
const NO = "No";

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
				options: (Array.isArray(options) ? options : []).map(label => ({ label: text(label) })),
			},
		],
		result: ([, options], answers) => {
			const answer = only(answers);
			if (!answer || answer.other !== undefined || answer.selected.length !== 1) return undefined;
			return Array.isArray(options) && options.includes(answer.selected[0]) ? answer.selected[0] : undefined;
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
	},
	input: {
		questions: ([title, placeholder]) => [
			{
				id: "q",
				question: text(title),
				options: [],
				text: "text",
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
