import { expect, test } from "bun:test";
import { deckQuestions, deckResult, parseDeck } from "./herdline-dialogs";

const DECK =
	"<form><p>Which findings should I fix?</p>" +
	'<booldeck yes="Fix" no="Ignore">' +
	'<card name="n_plus_one"><pre class="mermaid">flowchart LR\n  orders --> q1</pre><p>N+1 queries in /orders</p><p>Seen on &lt;list&gt;</p></card>' +
	'<card name="stale_badge" no="Later"><img src="shots/badge.png" alt="Badge after logout"><p>Badge count lags</p></card>' +
	'<card name="pic"><img src="data:image/png;base64,AA" alt="Only a picture"></card>' +
	"</booldeck></form>";

test("each card is a question with its sides, its blocks and OMP's own question rule", () => {
	const deck = parseDeck(DECK);
	expect(deck?.intro).toEqual(["Which findings should I fix?"]);
	const [first, second, third] = deckQuestions(deck!);
	expect(first).toMatchObject({
		id: "n_plus_one",
		question: "N+1 queries in /orders",
		options: [{ label: "Fix" }, { label: "Ignore" }],
		description: "Which findings should I fix?\nflowchart LR\n  orders --> q1\nSeen on <list>",
		card: {
			yes: "Fix",
			no: "Ignore",
			intro: ["Which findings should I fix?"],
			blocks: [
				{ kind: "mermaid", source: "flowchart LR\n  orders --> q1" },
				{ kind: "text", spans: [{ text: "N+1 queries in /orders" }], heading: false },
				{ kind: "text", spans: [{ text: "Seen on <list>" }], heading: false },
			],
		},
	});
	// A card's own side overrides the deck's; only the first card carries the deck's text.
	expect(second).toMatchObject({ options: [{ label: "Fix" }, { label: "Later" }], card: { blocks: [{ kind: "image", src: "shots/badge.png", alt: "Badge after logout" }, { kind: "text" }] } });
	expect(second?.card?.intro).toBeUndefined();
	expect(third?.question).toBe("Only a picture");
});

test("no deck, an unnamed card or a shared name is no deck", () => {
	expect(parseDeck("<form><input name='a'></form>")).toBeUndefined();
	expect(parseDeck("<form><booldeck><card>x</card></booldeck></form>")).toBeUndefined();
	expect(parseDeck("<form><booldeck><card name='a'>x</card><card name='a'>y</card></booldeck></form>")).toBeUndefined();
	// Without labels the sides are OMP's Yes and No.
	expect(deckQuestions(parseDeck("<booldeck><card name='a'><p>A?</p></card></booldeck>")!)[0]?.options).toEqual([{ label: "Yes" }, { label: "No" }]);
});

test("a side maps to true or false; a card with no answer is skipped and left out", () => {
	const deck = parseDeck(DECK)!;
	expect(deckResult(deck, [{ id: "n_plus_one", selected: ["Fix"] }, { id: "stale_badge", selected: ["Later"] }, { id: "pic", selected: [] }])).toEqual({
		data: { n_plus_one: true, stale_badge: false },
		timedOut: false,
	});
	expect(deckResult(deck, [])).toEqual({ data: {}, timedOut: false });
});

test("an answer that is not one side of a known card is refused whole", () => {
	const deck = parseDeck(DECK)!;
	expect(deckResult(deck, [{ id: "nope", selected: ["Fix"] }])).toBeUndefined();
	expect(deckResult(deck, [{ id: "stale_badge", selected: ["Ignore"] }])).toBeUndefined();
	expect(deckResult(deck, [{ id: "pic", selected: ["Yes", "No"] }])).toBeUndefined();
	expect(deckResult(deck, [{ id: "pic", selected: ["Yes"] }, { id: "pic", selected: ["No"] }])).toBeUndefined();
	expect(deckResult(deck, [{ id: "pic", selected: [], other: "maybe" }])).toBeUndefined();
});
