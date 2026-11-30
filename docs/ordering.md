# Session order

The Tabs sheet in **List** view and the tablet sidebar list places in one of
two orders. Choose with the **Order** selector (Workspace | Last activity)
under their search field, or in Settings › Layout › Tab order. Both write
the same persisted setting (`target_order` in the `settings` preferences);
the default is Workspace.

**Two columns** and **Workspace rails** always group tabs by workspace in
Herdr's workspace and tab order. They have no Order selector and do not use
the saved Tab order choice. Returning to List restores that choice.

| Order | What it shows |
|---|---|
| Workspace (default) | Herdr's own order: each workspace as a section, its tabs by number, and panes under a split tab. |
| Last activity | Every place in one list, most recent agent state change first. |

The old *Agent order* setting (`agent_sort`: Needs you first, Herdr's order)
is gone, and no alias for it remains. Both of its stored values become
Workspace: the key is not read, and it is removed on the next settings save.
"Needs you first" was never last activity: it was a status bucket. That
projection is still available as the Needs you, Working and Ready filters
(`SwitcherFilter`), which work in either order. Ready lists idle and done
agents: what is finished or quiet, not a claim that anything is safe to send.

## What "activity" means

Activity is **the agent's last state change**, as Herdr reports it: for
example idle → working, working → blocked, or blocked → done.

Classic Herdr sends a state-change sequence, not an activity time. On a
herdr-core node, the order uses the terminal's last reported status-change
time instead. Missing times are not treated as zero. Neither mode is the
desktop sidebar's **Priority**: `omp-agents` ranks by status (including child
agents), desktop-observed activity and desktop pins.

- **Only for order.** Neither key is used to display elapsed time. A time is
  shown only when Herdline saw the change itself (see [Observed times](#observed-times)).
- **Per host run.** The switcher shows one host at a time. Keys from different
  runs are not compared; each run keeps its own group.
- **It can be absent.** A host may omit the key, and a bare shell tab has none.
  Such places go last in Workspace order, under **NO STATE CHANGE YET · HERDR ORDER**.
- **Ties use Herdr's order.** Equal seqs, and the null-seq tail, keep
  Workspace order. The sort is stable, so the same input always gives the same
  list.

The evidence that the seq is one daemon-wide, monotonic counter comes from
behaviour, not from a written guarantee in the protocol crate:

- The live test `daemon_completion_status_live` asserts that the seq strictly
  increases across successive state reports for a pane within one boot.
- Herdr's own agent view fixture sorts by `state_change_seq` descending across
  agents.
- In one live `herdr agent list`, 75 agents had 75 distinct values.

If Herdr ever scopes the counter differently, only `lastActivityOrder` needs
to change.

## What is listed

Last activity lists *places*, the rows the user goes to: a one-pane tab as
its tab row, and each pane of a split tab as a pane row. A place's seq is its
agent's seq. One muted line above the list states both limits: "Ordered by
Herdr's last state change. Times show only changes Herdline saw itself." (a
shorter wording on the tablet sidebar). A flat row's second line reads
`workspace › tab · status`, because no section header says where it lives.
The Herdr-focused place keeps the same single highlight as in Workspace
order. Search, the Needs you / Working / Ready filters, pins and recents
behave exactly as in Workspace. Status filters reveal rows that the hide
toggles would take (marked "hidden"), so a narrowed list is never silently
empty; a plain search finds them the same way.

## The Tabs view

The phone Tabs sheet opens as the list (`TabsView.List`, the default), as
a compact two-column tab overview grouped by workspace (`TabsView.TwoColumns`),
or as workspace rails (`TabsView.Rails`): workspaces scroll down, and each
workspace's tabs sit in one row that scrolls sideways, ending in a New tab
tile for that workspace (not while a search or filter narrows the list).
Choose the view from **View** in the Tabs header, or in Settings › Layout ›
Tabs view. Changing views keeps the search, workspace scope and status filter.
Hide shell tabs and Hide idle and done apply in all three views. Hidden tabs
return for the current sheet visit through Show, search or a status filter,
and carry a hidden mark. A visible split tab keeps all of its panes in the
pane picker; overview hidden counts count tabs, not hidden pane rows. A
workspace rail emptied by the toggles retains its New tab tile. These choices
never move the selected pane or the desktop focus.

Scrolling or tapping outside Tabs does not close it. Use Close or Android Back,
or select a destination.

Creating a tab is an explicit navigation action, unlike browsing the list.
Every New tab entry, including a Workspace rail tile, focuses and opens the
exact tab/root pane returned by Herdr. The dialog defaults to Shell and can
start a chosen harness discovered on the host. A launch starts in that fresh
pane only, with no prompt, install or resume; a failed launch keeps the tab
and reports the error. Unknown creation outcomes are never retried automatically.

Two columns is at most two; large accessibility fonts fall back to one,
where two would make a title illegible. A stored
"Grid" (`tabs_view`) is the removed tile overview and is migrated to List
once; the value is written back so it never reappears. The old default is
migrated too, never an explicit List choice.

Two-column cards share their row's tallest content height; the full card
remains tappable. A card names its title, its tab number and its status; the
workspace is already given by the section, rail or scope. A split tab's card
ends its status line with a chevron: a tap opens the pane picker. In List, a
tab row's second line also gives its tab number, and a tap on a split tab
shows its panes beneath it; Open in its menu goes to the whole tab.

The phone header has three rows: Tabs and Close; View and New tab; host and
totals. Below 368 dp or at large fonts, New tab becomes a 48 dp icon-only
action with its full spoken label. Totals use at most two thirds of the
metadata row, wrapping to two lines before ellipsizing; the host keeps the
remaining width instead of disappearing. New workspace is the last item of
the workspace scope menu, and the List's own button when there is no
workspace. Scope and Filter wrap to a second line rather than cut a label;
Scope is capped at 180 dp in the overview. Every view uses the same 16 dp
side inset. Pills grow with font size and keep 48 dp touch targets. Browsing
changes no desktop focus or size.

## No jump: the order is held while the switcher is shown

A live update never moves a row the user may be looking at, pressing or
holding a menu on. Herdline takes the order at the moment the switcher shows
it and holds that order, each row with the seq it had then (`heldOrder`):

- **Live seq changes** do not reorder held rows, and a place keeps its held
  section even when its first seq arrives. When updating would move
  anything, a **N changed · Update order** pill appears centred near the
  bottom (`changedSince` counts places with a new seq or that are new), and
  the rows move only when the user taps it.
- **A place that closes** drops out. Rows around it close up, but none swaps
  position.
- **A new place** joins at the end of its section, and the pill offers to
  sort it in.
- **On a phone** the switcher is a sheet that is created on each open, so
  every open shows the fresh order ("apply on next open"). **On a tablet** the
  sidebar is always shown, so the pill is how the fresh order arrives. The
  sidebar does not apply it by itself after an idle delay.
- **A new daemon run**, a different host or a change of order mode starts over
  with the fresh order. A new run's pane IDs and seqs share nothing with the
  old one.

This never changes the current or focused pane: the order is presentation
only, and it sends nothing to Herdr.

## Observed times

A flat row may add "· changed now" or "· changed 12 min ago" only when
Herdline itself saw its agent's current status begin. The switcher keeps a
`StatusClock` (`service/AgentAlerts.kt`) of its own while it is shown and
feeds it every snapshot. A status that was already there when the switcher
appeared has no known start and shows no time; there is never an "output"
time and never one derived from the seq. The connection service's own clock
sees more, but the switcher receives no handle to it; passing one in would
let the sheet show times for changes seen while it was closed.

---

Herdline documentation. Copyright (c) 2026 erikfrish. Licensed under the
Apache License, Version 2.0.
