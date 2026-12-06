import { afterEach, describe, expect, test } from "bun:test";
import { NATIVE_DIALOG_MAX } from "./herdline-dialogs";
import { OTHER, cleanup, setup } from "./test-fakes";

afterEach(async () => {
	for (const done of cleanup.splice(0)) await done();
});

type S = Awaited<ReturnType<typeof setup>>;
type Listed = { id: string; questions: { [key: string]: unknown }[]; timeout?: number; dialog?: { [key: string]: unknown } };
const call = (s: S, name: string, ...args: unknown[]) => (s.ui[name] as (...a: unknown[]) => Promise<unknown>)(...args);
const listed = async (s: S) => ((await s.ask({ op: "ask_dialogs" })) as { dialogs: Listed[] }).dialogs;
/** An answer in the shape OMP's own dialog returns, as Herdline sends it: the one item `{answer}`. */
const native = (s: S, answer: unknown, dialog = "d1") => s.ask({ op: "ask_answer", dialog, answers: [{ answer }] });
const byLabel = (s: S, selected: string[], other?: string, dialog = "d1") =>
	s.ask({ op: "ask_answer", dialog, answers: [{ id: "q", selected, ...(other === undefined ? {} : { other }) }] });

describe("a form listed as OMP parsed it", () => {
	const FORM =
		'<form><input type="hidden" name="token" value="t1">' +
		"<fieldset><legend>Release</legend><p>What ships:</p><ul><li>the app</li><li>the host</li></ul>" +
		"<table><tr><th>Build</th><th>Size</th></tr><tr><td>qa</td><td>12 MB</td></tr></table>" +
		'<pre class="mermaid">flowchart LR\n  a --> b</pre><pre>make all</pre>' +
		'<img src="data:image/png;base64,AA" alt="Icon"><svg aria-label="Dot"><circle r="1"/></svg>' +
		'<label>Channel <select name="channel"><option value="beta">Beta</option><option value="stable" selected>Stable</option></select></label>' +
		'<label>Targets <select name="targets" multiple><option>arm64</option><option>x86</option></select></label>' +
		"</fieldset>" +
		'<p>Which colour?</p><label><input type="radio" name="colour" value="red">Red</label><label><input type="radio" name="colour" value="blue" checked>Blue</label>' +
		'<label>Copies <input type="number" name="copies" min="1" max="9" placeholder="1-9" required></label>' +
		'<label>Tag <input type="text" name="tag" pattern="v[0-9]+"></label>' +
		'<label>When <input type="date" name="when"></label>' +
		'<label>Mail <input type="email" name="mail"></label>' +
		'<label>Notes <textarea name="notes" rows="6" maxlength="20"></textarea></label></form>';

	test("every block, field and hint is in the snapshot, with OMP's defaults and the deadline", async () => {
		const s = await setup();
		const running = call(s, "formDialog", FORM, { timeout: 30000 });
		await Promise.resolve();
		const [dialog] = await listed(s);
		expect(dialog?.timeout).toBe(30000);
		const form = dialog?.dialog?.form as {
			sections: { title: { text: string }[]; blocks: { kind: string; [key: string]: unknown }[] }[];
			fields: { name: string; [key: string]: unknown }[];
			hidden: [string, string][];
			defaults: { [key: string]: unknown };
			questions: { [key: string]: string };
		};
		expect(dialog?.dialog).toMatchObject({ dialogId: "d1", kind: "formDialog", submittable: true, cancellable: true });
		expect(form.sections[0]?.title).toEqual([{ text: "Release" }]);
		expect(form.sections[0]?.blocks.map(b => b.kind)).toEqual(["text", "list", "table", "mermaid", "pre", "image", "svg", "field", "field"]);
		expect(form.sections[0]?.blocks[3]).toEqual({ kind: "mermaid", source: "flowchart LR\n  a --> b" });
		expect(form.sections[0]?.blocks[6]).toMatchObject({ kind: "svg", alt: "Dot" });
		const field = (name: string) => form.fields.find(f => f.name === name);
		expect(field("copies")).toMatchObject({ kind: "text", type: "number", min: 1, max: 9, placeholder: "1-9", required: true });
		expect(field("tag")).toMatchObject({ pattern: "v[0-9]+" });
		expect(field("when")).toMatchObject({ type: "date" });
		expect(field("notes")).toMatchObject({ multiline: true, rows: 6, maxLength: 20 });
		expect(field("targets")).toMatchObject({ kind: "choice", select: true, multi: true });
		expect(field("colour")).toMatchObject({ other: true });
		expect(form.hidden).toEqual([["token", "t1"]]);
		expect(form.defaults).toMatchObject({ token: "t1", channel: "stable", colour: "blue", targets: [] });
		expect(form.questions.colour).toBe("Which colour?");
		s.native[0]?.finish(undefined);
		await running;
	});

	test("an answer OMP's own checks refuse leaves the form open; a fitting one is its result", async () => {
		const s = await setup();
		const running = call(s, "formDialog", FORM, {});
		await Promise.resolve();
		const good = { channel: "beta", targets: ["x86"], colour: "red", copies: "3", tag: "v2", when: "2026-12-24", mail: "a@b", notes: "ok" };
		for (const data of [
			{ ...good, copies: "12" },
			{ ...good, copies: "" },
			{ ...good, tag: "2" },
			{ ...good, mail: "nobody" },
			{ ...good, notes: "x".repeat(21) },
			{ ...good, channel: "nightly" },
			{ ...good, targets: "x86" },
			{ ...good, colour: ["red"] },
			{ ...good, extra: 1 },
		]) {
			expect(await native(s, { data })).toEqual({ id: OTHER, ok: false, reason: "bad_answer" });
		}
		expect(await native(s, "x")).toMatchObject({ reason: "bad_answer" });
		expect(await listed(s)).toHaveLength(1);
		// A radio's Other text stands in for its value; hidden inputs keep the form's value; a note goes with its option.
		const note = { name: "colour", question: "Which colour?", option: "Other", value: "teal", text: "the darker one" };
		expect(await native(s, { data: { ...good, colour: " teal ", token: "forged" }, notes: [note] })).toEqual({ id: OTHER, ok: true });
		expect(await running).toEqual({
			data: { token: "t1", channel: "beta", targets: ["x86"], colour: "teal", copies: 3, tag: "v2", when: "2026-12-24", mail: "a@b", notes: "ok" },
			notes: [note],
			timedOut: false,
		});
		expect(s.native[0]?.signal?.aborted).toBe(true);
	});

	test("a form too large for one reply is answered by its questions alone", async () => {
		const s = await setup();
		const big = `<form><img src="data:image/png;base64,${"A".repeat(NATIVE_DIALOG_MAX)}"><label>Ok? <input type="checkbox" name="ok"></label></form>`;
		const running = call(s, "formDialog", big, {});
		await Promise.resolve();
		const [dialog] = await listed(s);
		expect(dialog?.dialog).toBeUndefined();
		expect(dialog?.questions).toHaveLength(1);
		expect(await native(s, { data: {} })).toMatchObject({ reason: "bad_answer" });
		s.native[0]?.finish(undefined);
		await running;
	});

	test("an MCP elicitation declines from the phone, and its Esc is a cancel", async () => {
		const s = await setup();
		const html = '<form><label>Token <input name="token" required></label></form>';
		const first = call(s, "declinableFormDialog", html, {});
		await Promise.resolve();
		expect((await listed(s))[0]?.dialog).toMatchObject({ kind: "formDialog", declinable: true });
		expect(await native(s, { decline: true })).toEqual({ id: OTHER, ok: true });
		expect(await first).toBe("decline");
		const second = call(s, "declinableFormDialog", html, {});
		await Promise.resolve();
		expect(await s.ask({ op: "ask_cancel", dialog: "d2" })).toEqual({ id: OTHER, ok: true });
		expect(await second).toBe("cancel");
		// A plain ask form takes no decline.
		const ask = call(s, "formDialog", html, {});
		await Promise.resolve();
		expect(await native(s, { decline: true }, "d3")).toMatchObject({ reason: "bad_answer" });
		expect(await native(s, { data: { token: "abc" } }, "d3")).toMatchObject({ ok: true });
		expect(await ask).toEqual({ data: { token: "abc" }, timedOut: false });
	});
});

describe("a tool approval", () => {
	const PROMPT = {
		full: "Allow tool: bash\nrm -rf build/",
		compact: "bash: rm -rf build/",
		session: "Approve for this session",
		grants: [{ scope: "folder", label: "Approve Directory: ~/src", alwaysLabel: "Always Approve Directory: ~/src" }],
	};

	test("is listed as OMP lists one and takes exactly the answers it offers", async () => {
		const s = await setup();
		const running = call(s, "approve", PROMPT, {});
		await Promise.resolve();
		const [dialog] = await listed(s);
		expect(dialog?.dialog).toMatchObject({
			dialogId: "d1",
			kind: "approve",
			title: "bash: rm -rf build/",
			message: "Allow tool: bash\nrm -rf build/",
			options: ["once", "session", "deny"],
			grants: PROMPT.grants,
			approvalWire: 1,
			submittable: true,
		});
		expect(dialog?.questions[0]).toMatchObject({
			question: "Allow tool: bash",
			description: "rm -rf build/",
			options: [
				{ label: "Approve once" },
				{ label: "Approve for this session" },
				{ label: "Approve Directory: ~/src" },
				{ label: "Always Approve Directory: ~/src" },
				{ label: "Deny" },
			],
		});
		for (const bad of [{ approval: "always" }, { approval: { grant: "target", always: true } }, { approval: { grant: "folder" } }, "once"]) {
			expect(await native(s, bad)).toMatchObject({ reason: "bad_answer" });
		}
		expect(await native(s, { approval: { grant: "folder", always: true } })).toEqual({ id: OTHER, ok: true });
		expect(await running).toEqual({ grant: "folder", always: true });
	});

	test("without a session choice refuses one; by label it answers too; closed unanswered it is denied", async () => {
		const s = await setup();
		const bare = { full: "Allow tool: write\n/etc/hosts", compact: "write /etc/hosts" };
		const first = call(s, "approve", bare, {});
		await Promise.resolve();
		expect((await listed(s))[0]?.dialog?.options).toEqual(["once", "deny"]);
		expect(await native(s, { approval: "session" })).toMatchObject({ reason: "bad_answer" });
		expect(await s.ask({ op: "ask_answer", dialog: "d1", answers: [{ id: "approval", selected: ["Approve"] }] })).toMatchObject({ ok: true });
		expect(await first).toBe("once");
		const second = call(s, "approve", bare, {});
		await Promise.resolve();
		expect(await s.ask({ op: "ask_cancel", dialog: "d2" })).toEqual({ id: OTHER, ok: true });
		expect(await second).toBe("deny");
	});
});

describe("an extension's own dialogs", () => {
	test("a select answers with the picked label, descriptions shown", async () => {
		const s = await setup();
		const running = call(s, "select", "Pick a branch", ["main", { label: "dev", description: "unstable" }], {});
		await Promise.resolve();
		expect((await listed(s))[0]?.questions).toEqual([
			{ id: "q", question: "Pick a branch", options: [{ label: "main" }, { label: "dev", description: "unstable" }] },
		]);
		expect(await byLabel(s, ["prod"])).toMatchObject({ reason: "bad_answer" });
		expect(await byLabel(s, ["dev"])).toMatchObject({ ok: true });
		expect(await running).toBe("dev");
	});

	test("a confirm is Yes or No, and false when closed", async () => {
		const s = await setup();
		const yes = call(s, "confirm", "Drop goal?", "This removes the goal record.", {});
		await Promise.resolve();
		expect((await listed(s))[0]?.questions[0]).toMatchObject({ question: "This removes the goal record.", header: "Drop goal?" });
		await byLabel(s, ["Yes"]);
		expect(await yes).toBe(true);
		const closed = call(s, "confirm", "Again?", "", {});
		await Promise.resolve();
		await s.ask({ op: "ask_cancel", dialog: "d2" });
		expect(await closed).toBe(false);
	});

	test("a secret input is a password field; an editor starts on its prefill and answers with the text", async () => {
		const s = await setup();
		const input = call(s, "input", "API key", "sk-…", { secret: true });
		await Promise.resolve();
		expect((await listed(s))[0]?.questions[0]).toMatchObject({ text: "password", description: "sk-…" });
		await byLabel(s, [], "sk-1");
		expect(await input).toBe("sk-1");
		const editor = call(s, "editor", "Commit message", "fix: x", {});
		await Promise.resolve();
		expect((await listed(s))[0]?.questions[0]).toMatchObject({ text: "textarea", initial: { selected: [], text: "fix: x" } });
		await byLabel(s, [], "fix: y\n\nbody", "d2");
		expect(await editor).toBe("fix: y\n\nbody");
	});
});
