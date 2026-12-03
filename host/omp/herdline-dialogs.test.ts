import { expect, test } from "bun:test";
import { askQuestions, askResult, formQuestions, formResult, parseForm } from "./herdline-dialogs";

const questions = (html: string) => formQuestions(parseForm(html) ?? { fields: [], hidden: [] });

test("a question is named by its label, its legend, or the text before it", () => {
	expect(
		questions(
			'<form><label for="a">First</label><input id="a" name="a">' +
				"<p>Second</p><input name='b'>" +
				'<label>Third <input name="c"></label><input name="d_e"></form>',
		).map(q => q.question),
	).toEqual(["First", "Second", "Third", "d e"]);
});

test("the paragraphs before a field that are not its label are its description", () => {
	const [first, second, third, fourth, fifth] = questions(
		"<form><p>Setup</p><p>Where to?</p><input name='a'>" +
			"<p>No label needed</p><label>Own <input name='b'></label>" +
			"<p>Choose wisely</p><fieldset><legend>Colour</legend><label><input type='radio' name='c' value='r'> Red</label><label><input type='radio' name='c' value='g'> Green</label></fieldset>" +
			"<input name='d' aria-label='Dee'><p>Last</p><select name='e'><option>x</option></select></form>",
	);
	expect(first).toMatchObject({ question: "Where to?", description: "Setup" });
	expect(second).toMatchObject({ question: "Own", description: "No label needed" });
	expect(third).toMatchObject({ question: "Colour", description: "Choose wisely" });
	expect(fourth?.description).toBeUndefined();
	expect(fifth).toMatchObject({ question: "Last" });
	expect(fifth?.description).toBeUndefined();
	// An ask-tool question has none.
	expect(askQuestions([{ id: "a", question: "A?", options: [{ label: "x" }] }])[0]?.description).toBeUndefined();
});

test("entities and markup in labels are read as text", () => {
	const [q] = questions('<form><fieldset><legend>Tom &amp; <b>Jerry</b>?</legend><label><input type="radio" name="x" value="1"> A &lt; B</label></fieldset></form>');
	expect(q).toMatchObject({ question: "Tom & Jerry?", options: [{ label: "A < B" }] });
});

test("forms with cards, no named field, or only buttons are not read", () => {
	expect(parseForm("<form><booldeck><card name='q'>x</card></booldeck></form>")).toBeUndefined();
	expect(parseForm('<form><input type="text"><button>Go</button></form>')).toBeUndefined();
	expect(parseForm('<form><input type="submit" name="s"></form>')).toBeUndefined();
});

test("a single checkbox is yes or nothing, and a lone option never offers other text", () => {
	const form = parseForm('<form><label><input type="checkbox" name="ok" value="yes"> I agree</label></form>');
	expect(form && formQuestions(form)).toEqual([{ id: "ok", question: "I agree", options: [{ label: "I agree" }] }]);
	expect(form && formResult(form, [{ id: "ok", selected: ["I agree"] }])?.data).toEqual({ ok: "yes" });
	expect(form && formResult(form, [{ id: "ok", selected: [] }])?.data).toEqual({});
});

test("an explicit Other option replaces the free-text other, and a select takes none", () => {
	const radios = parseForm('<form><label><input type="radio" name="r" value="1"> One</label><label><input type="radio" name="r" value="o"> Other</label></form>');
	expect(radios && formQuestions(radios)[0]?.other).toBeUndefined();
	const select = parseForm('<form><select name="s"><option>x</option><option>y</option></select></form>');
	expect(select && formResult(select, [{ id: "s", selected: ["y"] }])?.data).toEqual({ s: "y" });
	expect(select && formResult(select, [{ id: "s", selected: [], other: "z" }])).toBeUndefined();
});

test("askDialog answers need one choice or text per question, only the question's options", () => {
	const q = [{ id: "a", question: "A?", options: [{ label: "x" }] }];
	expect(askResult(q, [{ id: "a", selected: ["x"] }])).toMatchObject({ kind: "submit" });
	expect(askResult(q, [{ id: "a", selected: ["z"] }])).toBeUndefined();
	expect(askResult(q, [{ id: "a", selected: [] }])).toBeUndefined();
	expect(askResult(q, [])).toBeUndefined();
});

test("a form's checked options and field values reach the phone as each question's starting answer", () => {
	const [store, days] = questions('<form><fieldset><legend>Store</legend><label><input type="radio" name="store" value="sqlite" checked> SQLite</label><label><input type="radio" name="store" value="redis"> Redis</label></fieldset><label>Days <input type="number" name="ttl" value="30"></label></form>');
	expect(store?.initial).toEqual({ selected: ["SQLite"] });
	expect(days?.initial).toEqual({ selected: [], text: "30" });
	const [blank] = questions('<form><label>Name <input name="n"></label></form>');
	expect(blank?.initial).toBeUndefined();
});
