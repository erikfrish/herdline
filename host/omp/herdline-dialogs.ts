/**
 * What the phone needs to answer OMP's `ask` dialogs, without OMP's own form
 * model (which no extension can reach): the questions of an html `<form>`
 * (what the `ask` tool hands `ui.formDialog`) or of a `ui.askDialog` call,
 * and the dialog result built from the phone's answers in exactly the shape
 * OMP's own dialog returns. OMP itself then turns that result into the
 * tool result, as it does for a TUI answer.
 *
 * The form reading follows OMP's html form parser for what a phone can
 * answer: named radio, checkbox, select, text, number and textarea inputs.
 * A form with anything else a user must answer (`<booldeck>` cards) is not
 * read: that dialog stays the terminal's.
 */

/** One option the phone may pick. */
export interface DialogOption {
	label: string;
	description?: string;
}

/** One question of a dialog, as the phone sees it. */
export interface DialogQuestion {
	id: string;
	question: string;
	header?: string;
	options: DialogOption[];
	/** Several options may be picked. */
	multi?: boolean;
	/** Free text may be given besides the options (the dialog's "Other"), or is the whole answer of a text field. */
	other?: boolean;
	/** A text field: its answer is `other`, there are no options. */
	text?: string;
	required?: boolean;
	/** The text before the field that is not its label (a form's paragraphs above it); none for an `ask` question. */
	description?: string;
	recommended?: number;
	/** A form's own starting answer, as OMP's dialog opens on it: the labels checked, or a text field's value. */
	initial?: { selected: string[]; text?: string };
}

/** One question's answer as Herdline sends it. */
export interface DialogAnswer {
	id: string;
	selected: string[];
	other?: string;
	note?: string;
}

interface FormOption {
	value: string;
	label: string;
	checked: boolean;
	disabled: boolean;
}

interface FormField {
	kind: "choice" | "text";
	name: string;
	label: string;
	required: boolean;
	/** The paragraphs before the field that did not become its label. */
	description?: string;
	// choice
	multi?: boolean;
	select?: boolean;
	other?: boolean;
	options: FormOption[];
	// text
	type?: string;
	value?: string;
	min?: number;
	max?: number;
	minLength?: number;
	maxLength?: number;
	pattern?: string;
}

export interface FormModel {
	fields: FormField[];
	hidden: [string, string][];
}

const tags = (names: string): Record<string, true> =>
	Object.assign(Object.create(null), Object.fromEntries(names.split(" ").map(name => [name, true as const])));
const SKIPPED = tags("script style title button head template noscript iframe");
const BREAKS = tags(
	"p div br hr li ul ol section article header footer main nav aside blockquote details summary h1 h2 h3 h4 h5 h6 table tr form dd dt dl",
);
const NO_VALUE_INPUTS = tags("button file image reset submit");

function decode(text: string): string {
	return text
		.replace(/&nbsp;|&#160;/g, " ")
		.replace(/&lt;/g, "<")
		.replace(/&gt;/g, ">")
		.replace(/&quot;/g, '"')
		.replace(/&#39;|&apos;/g, "'")
		.replace(/&#(\d+);/g, (_, n: string) => String.fromCodePoint(Number(n)))
		.replace(/&#x([0-9a-f]+);/gi, (_, n: string) => String.fromCodePoint(Number.parseInt(n, 16)))
		.replace(/&amp;/g, "&");
}

function clean(text: string): string {
	return decode(text).replace(/\s+/g, " ").trim();
}

function attrs(source: string): Map<string, string> {
	const found = new Map<string, string>();
	for (const m of source.matchAll(/([^\s=/"']+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+)))?/g)) {
		found.set((m[1] as string).toLowerCase(), decode(m[2] ?? m[3] ?? m[4] ?? ""));
	}
	return found;
}

function number(value: string | undefined): number | undefined {
	if (value === undefined || value.trim() === "") return undefined;
	const n = Number(value);
	return Number.isFinite(n) ? n : undefined;
}

type Token = { tag: string; close: boolean; attrs: Map<string, string> } | { text: string };

function tokens(html: string): Token[] {
	const out: Token[] = [];
	for (const m of html.matchAll(/<!--[\s\S]*?-->|<(\/?)([a-zA-Z][\w-]*)\b([^>]*)>|[^<]+|</g)) {
		if (m[0].startsWith("<!--")) continue;
		if (m[2] === undefined) {
			out.push({ text: m[0] });
			continue;
		}
		out.push({ tag: m[2].toLowerCase(), close: m[1] === "/", attrs: attrs(m[3] ?? "") });
	}
	return out;
}

/**
 * The form of [html] a phone can answer, or undefined when it holds
 * something it cannot (cards) or nothing to answer at all.
 */
export function parseForm(html: string): FormModel | undefined {
	const all = tokens(html);
	if (all.some(t => "tag" in t && (t.tag === "booldeck" || t.tag === "card"))) return undefined;
	// `<label for=…>` texts, found before the fields they name.
	const labelFor = new Map<string, string>();
	{
		let target: string | undefined;
		let text = "";
		for (const t of all) {
			if ("tag" in t && t.tag === "label") {
				if (!t.close) {
					target = t.attrs.get("for");
					text = "";
				} else {
					if (target) labelFor.set(target, clean(text));
					target = undefined;
				}
			} else if ("text" in t && target) text += t.text;
		}
	}
	const fields: FormField[] = [];
	const hidden: [string, string][] = [];
	const groups = new Map<string, FormField>();
	let flow = "";
	let fieldsets = 0;
	let legend: string | undefined;
	let inLegend = false;
	let legendText = "";
	// Inside a label: the text, and the fields waiting for it.
	let label: { text: string; waiting: { field: FormField; option?: FormOption }[] } | undefined;
	let skipping: string | undefined;
	let select: { field: FormField; option?: FormOption; text: string } | undefined;
	let textarea: { field: FormField; text: string } | undefined;
	const paragraphs = () => flow.split(/\n/).map(clean).filter(Boolean);
	const lastParagraph = () => paragraphs().at(-1) ?? "";
	// The paragraphs above a fieldset, handed to its first field (the flow restarts inside it).
	let carried = "";
	/** Gives [field] the paragraphs before it, but the last when that one is its label. */
	const describe = (field: FormField, usedLast: boolean) => {
		const own = paragraphs();
		if (usedLast) own.pop();
		const text = [carried, ...own].filter(Boolean).join("\n");
		carried = "";
		if (text) field.description = text;
	};
	const titled = (field: FormField, label: boolean) => {
		const fromFlow = !field.label && !label;
		if (fromFlow) field.label = lastParagraph();
		describe(field, fromFlow);
	};
	const humanize = (name: string) => name.replace(/[_-]+/g, " ");
	const place = (field: FormField, option: FormOption | undefined, own: string | undefined) => {
		if (own) {
			if (option) option.label = own;
			else field.label = own;
		}
	};
	for (const t of all) {
		if (skipping) {
			if ("tag" in t && t.close && t.tag === skipping) skipping = undefined;
			continue;
		}
		if ("text" in t) {
			if (textarea) textarea.text += t.text;
			else if (select?.option) select.text += t.text;
			else if (inLegend) legendText += t.text;
			else if (label) label.text += t.text;
			else flow += t.text;
			continue;
		}
		const { tag } = t;
		if (SKIPPED[tag]) {
			if (!t.close) skipping = tag;
			continue;
		}
		if (tag === "textarea") {
			if (!t.close) {
				const name = t.attrs.get("name") ?? "";
				const field: FormField = {
					kind: "text",
					name,
					label: "",
					required: t.attrs.has("required"),
					options: [],
					type: "textarea",
					value: "",
					minLength: number(t.attrs.get("minlength")),
					maxLength: number(t.attrs.get("maxlength")),
				};
				const id = t.attrs.get("id");
				field.label = (id ? labelFor.get(id) : undefined) || t.attrs.get("aria-label") || "";
				titled(field, label !== undefined);
				textarea = { field, text: "" };
				if (label) label.waiting.push({ field });
			} else if (textarea) {
				textarea.field.value = textarea.text.replace(/^\r?\n/, "");
				if (textarea.field.name) fields.push(textarea.field);
				textarea = undefined;
				flow = "";
			}
			continue;
		}
		if (tag === "select") {
			if (!t.close) {
				const field: FormField = {
					kind: "choice",
					name: t.attrs.get("name") ?? "",
					label: "",
					required: t.attrs.has("required"),
					multi: t.attrs.has("multiple"),
					select: true,
					other: false,
					options: [],
				};
				const id = t.attrs.get("id");
				field.label = (id ? labelFor.get(id) : undefined) || t.attrs.get("aria-label") || "";
				titled(field, label !== undefined);
				select = { field, text: "" };
				if (label) label.waiting.push({ field });
			} else if (select) {
				const { field } = select;
				if (!field.multi && !field.options.some(o => o.checked)) {
					const first = field.options.find(o => !o.disabled);
					if (first) first.checked = true;
				}
				if (field.name) fields.push(field);
				select = undefined;
				flow = "";
			}
			continue;
		}
		if (tag === "option" && select) {
			if (!t.close) {
				const option: FormOption = {
					value: t.attrs.get("value") ?? "",
					label: "",
					checked: t.attrs.has("selected"),
					disabled: t.attrs.has("disabled"),
				};
				select.option = option;
				select.text = "";
				select.field.options.push(option);
				(option as FormOption & { fallback?: boolean }).fallback = !t.attrs.has("value");
			} else if (select.option) {
				select.option.label = clean(select.text);
				if ((select.option as FormOption & { fallback?: boolean }).fallback) select.option.value = select.option.label;
				select.option = undefined;
			}
			continue;
		}
		if (tag === "input" && !t.close) {
			const type = (t.attrs.get("type") ?? "text").toLowerCase();
			const name = t.attrs.get("name") ?? "";
			if (NO_VALUE_INPUTS[type]) continue;
			if (type === "hidden") {
				if (name) hidden.push([name, t.attrs.get("value") ?? ""]);
				continue;
			}
			const id = t.attrs.get("id");
			const own = (id ? labelFor.get(id) : undefined) || t.attrs.get("aria-label") || t.attrs.get("title") || "";
			if (type === "radio" || type === "checkbox") {
				const option: FormOption = {
					value: t.attrs.get("value") ?? "on",
					label: own || t.attrs.get("value") || name,
					checked: t.attrs.has("checked"),
					disabled: t.attrs.has("disabled"),
				};
				const key = `${type}\0${name}`;
				let field = groups.get(key);
				if (field) {
					field.options.push(option);
					field.required ||= t.attrs.has("required");
				} else {
					field = {
						kind: "choice",
						name,
						label: legend ?? "",
						required: t.attrs.has("required"),
						multi: type === "checkbox",
						select: false,
						other: false,
						options: [option],
					};
					titled(field, label !== undefined);
					groups.set(key, field);
					fields.push(field);
				}
				if (label && !own) label.waiting.push({ field, option });
				flow = "";
				continue;
			}
			const field: FormField = {
				kind: "text",
				name,
				label: own,
				required: t.attrs.has("required"),
				options: [],
				type,
				value: t.attrs.get("value") ?? "",
				min: number(t.attrs.get("min")),
				max: number(t.attrs.get("max")),
				minLength: number(t.attrs.get("minlength")),
				maxLength: number(t.attrs.get("maxlength")),
				pattern: t.attrs.get("pattern"),
			};
			titled(field, label !== undefined);
			if (label) label.waiting.push({ field });
			if (name) fields.push(field);
			flow = "";
			continue;
		}
		if (tag === "label") {
			if (!t.close) label = { text: "", waiting: [] };
			else if (label) {
				const text = clean(label.text);
				for (const { field, option } of label.waiting) place(field, option, text);
				// A label without its own text names nothing: the field keeps what it had.
				label = undefined;
			}
			continue;
		}
		if (tag === "legend") {
			if (!t.close) {
				inLegend = true;
				legendText = "";
			} else {
				inLegend = false;
				legend = clean(legendText) || undefined;
			}
			continue;
		}
		if (tag === "fieldset") {
			if (!t.close) {
				if (fieldsets++ === 0) carried = paragraphs().join("\n");
				legend = undefined;
			} else {
				fieldsets--;
				if (fieldsets <= 0) {
					legend = undefined;
					carried = "";
				}
			}
			flow = "";
			continue;
		}
		if (BREAKS[tag]) flow += "\n";
	}
	for (const field of fields) {
		if (!field.label && field.kind === "choice" && field.options.length === 1) field.label = field.options[0]?.label ?? "";
		if (!field.label) field.label = humanize(field.name);
		if (field.kind === "choice" && !field.select && field.options.length >= 2) {
			field.other = !field.options.some(o => /^\s*other\b/i.test(o.label));
		}
	}
	const named = fields.filter(f => f.name);
	if (named.length === 0) return undefined;
	return { fields: named, hidden };
}

const multiList = (field: FormField) => field.multi === true && field.options.length > 1;

/** The questions of a form, in field order; each field's `name` is the id. */
export function formQuestions(form: FormModel): DialogQuestion[] {
	return form.fields.map(field => {
		if (field.kind === "text") {
			return {
				id: field.name,
				question: field.label,
				options: [],
				text: field.type ?? "text",
				other: true,
				...(field.required ? { required: true } : {}),
				...(field.description ? { description: field.description } : {}),
				...(field.value ? { initial: { selected: [], text: field.value } } : {}),
			};
		}
		const options = field.options.filter(o => !o.disabled).map(o => ({ label: o.label }));
		const checked = field.options.findIndex(o => o.checked && !o.disabled);
		const selected = field.options.filter(o => o.checked && !o.disabled).map(o => o.label);
		return {
			id: field.name,
			question: field.label,
			options,
			...(multiList(field) ? { multi: true } : {}),
			...(field.other ? { other: true } : {}),
			...(field.required ? { required: true } : {}),
			...(field.description ? { description: field.description } : {}),
			...(checked >= 0 && !multiList(field) ? { recommended: options.findIndex(o => o.label === field.options[checked]?.label) } : {}),
			...(selected.length > 0 ? { initial: { selected } } : {}),
		};
	});
}

/** What a field holds when nothing is answered: OMP's own defaults. */
function fieldValue(field: FormField, picked: Set<number>, other: string | undefined): unknown {
	if (field.kind === "text") return field.type === "number" || field.type === "range" ? asNumber(field.value ?? "") : (field.value ?? "");
	const extra = field.other ? other?.trim() : undefined;
	const values = field.options.flatMap((o, i) => (picked.has(i) && !o.disabled ? [o.value] : []));
	if (multiList(field)) return extra ? [...values, extra] : values;
	return extra || values[0];
}

function asNumber(text: string): string | number {
	if (text.trim() === "") return text;
	const n = Number(text);
	return Number.isFinite(n) ? n : text;
}

/** The defaults of [form], as OMP's dialog starts: hidden inputs and every field's initial value. */
function defaults(form: FormModel): { [name: string]: unknown } {
	const data: { [name: string]: unknown } = Object.create(null);
	for (const [name, value] of form.hidden) data[name] = value;
	for (const field of form.fields) {
		const picked = new Set(field.options.flatMap((o, i) => (o.checked ? [i] : [])));
		const value = fieldValue(field, picked, undefined);
		if (value !== undefined) data[field.name] = value;
	}
	return data;
}

function invalid(field: FormField, value: unknown): boolean {
	if (field.kind === "choice") {
		const empty = value === undefined || (Array.isArray(value) && value.length === 0);
		return field.required && empty;
	}
	const text = value === undefined ? "" : String(value);
	if (text.trim() === "") return field.required;
	if (field.type === "number" || field.type === "range") {
		const n = Number(text);
		if (!Number.isFinite(n) || (field.min !== undefined && n < field.min) || (field.max !== undefined && n > field.max)) return true;
	}
	if (field.minLength !== undefined && text.length < field.minLength) return true;
	if (field.maxLength !== undefined && text.length > field.maxLength) return true;
	if (field.type === "email" && !/^[^\s@]+@[^\s@]+$/.test(text)) return true;
	if (field.type === "url" && !URL.canParse(text)) return true;
	if (field.pattern) {
		try {
			if (!new RegExp(`^(?:${field.pattern})$`, "v").test(text)) return true;
		} catch {}
	}
	return false;
}

/**
 * The `formDialog` result for [answers], or undefined when they do not fit the
 * form: an answer names a field once and only its own options (one for a
 * single choice, any for a list, free text only where the field takes it), and
 * what OMP's own dialog would refuse as invalid stays invalid. A field with no
 * answer keeps its default. The result is `{data, timedOut: false}` as the
 * terminal dialog returns.
 */
export function formResult(form: FormModel, answers: DialogAnswer[]): { data: { [name: string]: unknown }; timedOut: false } | undefined {
	const data = defaults(form);
	const seen = new Set<string>();
	for (const answer of answers) {
		const field = form.fields.find(f => f.name === answer.id);
		if (!field || seen.has(answer.id)) return undefined;
		seen.add(answer.id);
		if (field.kind === "text") {
			if (answer.selected.length > 0 || answer.other === undefined) return undefined;
			data[field.name] = field.type === "number" || field.type === "range" ? asNumber(answer.other) : answer.other;
			continue;
		}
		const picked = new Set<number>();
		for (const label of answer.selected) {
			const at = field.options.findIndex((o, i) => o.label === label && !o.disabled && !picked.has(i));
			if (at < 0) return undefined;
			picked.add(at);
		}
		if (answer.other !== undefined && !field.other) return undefined;
		if (!multiList(field) && picked.size + (answer.other === undefined ? 0 : 1) > 1) return undefined;
		const value = fieldValue(field, picked, answer.other);
		if (value === undefined) delete data[field.name];
		else data[field.name] = value;
	}
	for (const field of form.fields) if (invalid(field, data[field.name])) return undefined;
	return { data, timedOut: false };
}

/** An `ask` question as OMP's `ui.askDialog` is given it. */
export interface AskDialogQuestion {
	id: string;
	question: string;
	header?: string;
	options: { label: string; description?: string; preview?: string }[];
	multi?: boolean;
	recommended?: number;
}

/** The phone's questions for the `questions` of an `askDialog` call. */
export function askQuestions(questions: AskDialogQuestion[]): DialogQuestion[] {
	return questions.map(q => ({
		id: q.id,
		question: q.question,
		...(q.header ? { header: q.header } : {}),
		options: q.options.map(o => ({ label: o.label, ...(o.description ? { description: o.description } : {}) })),
		...(q.multi === true ? { multi: true } : {}),
		other: true,
		...(typeof q.recommended === "number" ? { recommended: q.recommended } : {}),
	}));
}

/**
 * The `askDialog` result for [answers], one per question, or undefined when
 * they do not fit: only a question's own options, one for a single question,
 * and at least a choice or custom text for each.
 */
export function askResult(questions: AskDialogQuestion[], answers: DialogAnswer[]) {
	if (answers.length !== questions.length) return undefined;
	const results = [];
	for (const question of questions) {
		const matching = answers.filter(a => a.id === question.id);
		const answer = matching[0];
		if (matching.length !== 1 || !answer) return undefined;
		const labels = new Set(question.options.map(o => o.label));
		if (!answer.selected.every(l => labels.has(l)) || new Set(answer.selected).size !== answer.selected.length) return undefined;
		const count = answer.selected.length + (answer.other === undefined ? 0 : 1);
		if (question.multi ? count === 0 : count !== 1) return undefined;
		results.push({
			id: question.id,
			question: question.question,
			options: question.options.map(o => o.label),
			multi: question.multi ?? false,
			selectedOptions: answer.selected,
			...(answer.other === undefined ? {} : { customInput: answer.other }),
			...(answer.note ? { note: answer.note } : {}),
		});
	}
	return { kind: "submit" as const, results };
}
