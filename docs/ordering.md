# Drawer view and order

The drawer's **View** pill (next to Jump) picks how tabs are listed. Every
choice is saved in the `settings` preferences and goes back to its default with
Settings › Layout › Restore.

| Choice | Values |
|---|---|
| Layout | **List** (hosts → workspaces → tabs, split tabs open into panes), **Compact** (two-line dense rows, no workspace headers, the workspace a muted prefix), **Cards** (two cards a line, each with a map of the tab's panes), **Rails** (one sideways row of tab chips per workspace) |
| Order | **By workspace** (Herdr's order, the default) or **By last activity** |
| Show | **All**, **Needs you**, **Working**, **Ready** (idle or done agent tabs) |
| Hide | Shell tabs; idle and done tabs |

The pill names the layout, then the order and the status choice when they are
not the defaults ("Cards · Activity"). A dot on it means the view leaves some
tabs out; **Reset view** in the sheet restores all five choices. The Needs you
section at the top ignores the view. A tab that needs you is never hidden by
the Hide toggles. A status choice other than All lists exactly what matches it
and replaces the toggles, so Ready never lists nothing under Hide idle and
done. While a view leaves tabs out, New tab rows are not drawn. With one host
there is no host header in any layout.

Compact, Cards and List under Last activity are one flat run of the host's
tabs, so each says its workspace (a muted prefix on rows, a line on cards).
Rails always group by workspace; under Last activity each rail is sorted by it.
Cards draw each tab's pane map from Tern's split tree where the host reports
one, else a balanced arrangement.

## What "activity" means

The tab's agents' last state change as the host reports it (`state_change_seq`),
the largest of a split tab's panes. It is an order, not a time. Seqs are
compared only within one daemon run (`boot`); each run keeps its rows together,
in the order the runs first appear. Tabs with no seq (shells, or agents the host
sent none for) go last in Herdr's order; ties keep Herdr's order.

## No jump: the order is held while the drawer is open

A live update never moves a row the user may be pressing or holding a menu on.
The drawer takes the order when it opens (or when the order is chosen) and holds
it (`heldOrder`):

- Live seq changes do not reorder held rows. When updating would move anything,
  an **N changed · Update order** pill appears near the bottom
  (`changedSince`), and rows move only when it is tapped.
- A tab that closes drops out; rows close up, none swaps position.
- A new tab joins at the end until the order is updated.
- Opening the drawer again shows the fresh order.

The order is presentation only; it never changes the pane on screen.

---

Herdline documentation. Copyright (c) 2026 erikfrish. Licensed under the
Apache License, Version 2.0.
