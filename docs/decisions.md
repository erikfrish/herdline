# Herdline: decisions

The design record: what was decided, why, and what stays open. Code paths
are relative to the app's Kotlin package under `app/src/main/java/` unless
they start with `native/`.

## Everyday interactions (2026-12-16)

- Prefer **Undo** over confirmation for reversible local changes (removing a
  staged item, clearing draft text, unpinning). Restore the actual data in its
  original destination, not just the previous label. If a file would already
  be gone or an action affects a remote process, this isn't Undo. Keep explicit
  confirmation for destructive operations without a reliable inverse.
- The bottom strip is for input, not switching tabs. Don't bind a swipe up to
  a sideways drawer. Before adopting another gesture, prototype its direction,
  scrim, IME layering, cancellation and Back behavior together. Keep the system
  edges free. Teach gestures on demand in Settings, not with a mandatory tour.
- Move context only by deliberate selection and one explicit destination.
  Append to a draft, never execute terminal input or silently send. Don't poll
  the clipboard. Keep pasted content intact regardless of its presentation.
- Run on a shell block is the one place Chat executes something, and only on its
  tap. Its output is part of Chat, under the block, not a tab or a sheet over it; only a question comes up as a window. The
  command has a terminal of its own on the SSH link, so it can ask back (`sudo`),
  but it ends with that link: work that must outlive the phone belongs in a tab.
- Chat, composer and drawer sizes come from one short scale: text 11, 12, 13, 14,
  15, 16, 18 sp; corners 2, 4, 8, 12, 16, 24 dp; icons 12, 16, 20, 24 dp. A new
  size needs a reason, not a taste.
- No coloured bar down a side of a row or card: a fill, an icon or the words already
  say it. A quote keeps its neutral rule, which is what a quote looks like.
- Favor selection menus and short, setting-aware feedback over permanent
  controls. No second navigation bar, per-token animation, tool vibrations,
  auto-expanding tool output, always-on token counter or additional brand marks.

## Native-first session navigation (2026-12-16)

Design target, not a list of shipped features. People switch between two or
three tasks and keep dozens open as a backlog. Make the next task easy to
reach without making the rest harder to find. Improve the existing drawer;
no second switcher, extra host bar or forced migration of saved views.

Herdline owns typography, gestures, status glyphs, motion and rendering.
Each connection supplies the hierarchy, ordering, status meaning and actions
its server supports. Apply this per host, not globally. Reuse existing rows
and sections; don't create empty levels to mimic a terminal multiplexer.

### First delivery: Herdr

- Keep Needs you first. Above workspaces show working tabs and finished
  results not yet viewed. Keep each tab in its original workspace as well.
  Show workspace context in shortcuts. Omit empty sections and deduplicate
  shortcuts by host and stable tab identity, not display title.
- Keep up to three recently used tabs within easy reach after review. Rank by
  deliberate user interaction, never background output. Do not move targets
  under a finger while the drawer is open. Respect search and explicit filters.
- Done alone is not unread. Check desktop semantics and protocol support
  first. Prefer shared read state. If unavailable, track newly observed
  completions locally; never flag the entire backlog on first attachment.
  Opening the drawer or reading older history does not acknowledge a result.
  Viewing the latest result does, including when already following live.
- Acceptance: with 50 old tabs and three live tasks, read one result, switch
  to another task and return without searching. A fresh completion is visible
  again. No task is closed, archived or reordered on the server.

### Other connection models

- Tern: recent sessions with search, time and available context. Keep current
  read-only limits; don't offer Resume without server support.
- OpenCode: projects and conversations, not synthetic terminal panes.
- Future Orca: repository → worktree → agents and terminals. Restore the last
  pane, skip a redundant single-child picker, show branch and diff data only
  when available. [Worktrees](https://www.onorca.dev/docs/model/worktrees).
- Future T3 Code: retain native thread order, pins, groups, scratch threads
  and Active/Working/Settled/Snoozed semantics. Don't impose project grouping
  or invent Working when disabled. Validate against the actual client before
  implementation. [Thread sidebar](https://github.com/pingdotgg/t3code/blob/main/docs/user/thread-sidebar.md).

### Conversation presentation

Keep responses prominent and tool activity quiet. Show the latest two or
three steps while running, collapse completed runs to a summary, preserve
explicit expansion and keep errors and approval prompts visible. Keep scroll
position stable. Conversation minimap is opt-in, off by default: no reserved
width, gesture handling or indexing when off. Leave the composer unchanged.
Local pins, reminders and new switching gestures are proposals, not defaults.

## Identity

- Application ID `io.github.erikfrish.herdline`, name "Herdline". Releases are
  signed with Herdline's own key, which is kept outside the repository
  (`HERDLINE_KEYSTORE*` variables). The app installs beside Bellterm and
  never replaces it.
- Updates come only from Herdline's own fixed manifest on GitHub (see the
  README). It has a stable and a candidate release, and a candidate is marked
  *not tested*.
- Update cancellation closes the current network connection off the main
  thread. Manifest-check cleanup and new-download preparation share one file
  lock, so a concurrent check cannot delete an active download.
- A verified APK awaiting install-source permission can survive process
  death. Only a still-installable entry from the cached pinned manifest with
  its own cache file restores the waiting state. Startup and opening the
  page never install or download automatically. Every handoff rechecks size,
  checksum, package, version and signer before granting Android read access.
- Installer retries and permission returns reserve the same in-flight job as
  downloads and enter Verifying before dispatch. A second action cannot
  reopen the installer concurrently or remove a file being reverified.
  Finishing a handoff still permits an explicit Install again; no cooldown
  or automatic retry is introduced.

## Composer

- **Destination identity** is (node, session, daemon boot, pane, program,
  agent instance). Pane IDs are unique only within one boot, so a draft
  written for one boot or program waits for the user to confirm the pane
  again (`Draft.binding`). For OMP, the instance is the pane's agent process
  and session file (`pane_id`, `terminal_id`, `pid`, session path). It is
  read on the host with `pane get` and `pane process-info`, because Herdr's
  snapshot names only the program. A written draft records it. Another
  process or session in the pane (`/exit` then `omp`, or a resumed session in
  a new process) shows *restarted in this pane* with *Use for this pane*, and
  nothing goes until the user takes it. While the instance cannot be read, a
  draft that recorded one is held (fail closed). The native core compares it
  again at send time. A draft just moved to another pane has no instance: it
  stays bound and takes the first instance read while bound. Plain terminals
  have none.
- **Draft addressing.** The composer writes to one pane at a time. While its
  draft is empty, it follows the pane the user views: in Chat the pane read
  here (see [Reading here and the desktop](#reading-here-and-the-desktop)),
  in Terminal Herdr's focused pane. Once it holds text, it stays with its
  pane however the view changes (`composerDestination`). Viewing another
  pane says so, with two explicit actions:
  - *Open* goes to the draft's pane: in Chat it reads it here, in Terminal
    it focuses it.
  - *Move here* moves the text to the viewed pane, bound to that pane as it
    is now. If that pane holds a draft of its own, that draft is shown
    instead and never overwritten (`Draft.movedOnto`).

  A delivery in flight cannot be moved. Nothing is cleared, sent or
  relocated on its own.
- **Delivery bypasses popup routing.** `composer_deliver` writes with
  `send_input` to the named pane. It never follows `Session::input`'s
  redirect into an open popup, and it refuses while one is open.
- **Insert** = one bracketed paste. Multiline text stays one paste, never a
  series of Enters. It is allowed while an agent works (OMP keeps typed
  text). It is refused while the agent is blocked, because pasted text could
  answer an approval.
- **Send** = paste + one Enter, only where submitting is understood. That
  means OMP with status idle or done, the pane on screen and not scrolled
  back, and its input box read from the rendered rows in the exact empty
  shape: `╭──` directly above `╰─`, nothing below, blank or a right-aligned
  hint. Everything else fails closed to Insert only. Other agents are not
  enabled until their editors are verified the same way.
- **Short panes refuse Send.** At 7 rows or fewer, OMP 18.18.3 draws only the
  cursor line of its box, so the draft `abc⏎` renders as the empty shape. So
  Send needs the pane's terminal to be at least 12 rows (`viewport_rows`, the
  size the program lays out for). While the composer's field has the
  keyboard, the terminal keeps the grid's rows (`TerminalView.holdGrid`) and
  shows its bottom rows. The daemon's pane stays tall, so Send stays allowed
  with the keyboard up; the rule itself is unchanged. Columns still follow the
  view's width, so the side composer never hides a column the grid kept.
- **No Output focus switch.** Terminal has no side composer, so the former
  output-focus condition could never apply. Its menus, screen state and
  Android output-window processing are removed. Terminal keeps its ordinary
  bottom anchoring, cursor visibility and receipt viewport checks; Chat does
  not gain control of the shared terminal grid.
- **Route support is authoritative.** Each Harness row owns its Stop route
  and file-delivery support. The card's Stop and Media claims must agree with
  those routes; display confidence never enables a control. Unknown programs
  keep Terminal only.
- **Bell feedback is foreground touch feedback.** The saved bell toggle
  applies to the attached session view in Chat and Terminal, only while that
  session is resumed and unlocked. It follows Android's touch-feedback
  setting and requires device haptic hardware. It is not a background alarm
  and does not request independent vibration permission.
- **Header accessibility bounds stay above scrolled content.** The session
  header is stacked above the content viewport. Compose's clickable touch
  bounds can ignore ancestor drawing clips; without that precedence a partly
  scrolled Chat action claimed part of the header's accessibility rectangle.
  Header targets retain their full bounds; Chat actions remain reachable in
  the visible content without hiding them or shrinking their touch targets.
  - With the pinned Compose 1.12 dependency the header also declares a
    non-merging accessibility container, so its full rectangle occludes the
    gaps between targets. `isTraversalGroup` alone is not important to the
    uncovered-bounds pass. The locally suppressed deprecated `isContainer`
    API adds no label or action; verify platform accessibility bounds again
    on a Compose upgrade, including a partly scrolled action and the header.
- **Hidden status filters mean All.** Opening Tabs with its status chips
  hidden resets any earlier chip selection to All in List, Two columns and
  Workspace rails. Hiding the controls never leaves an invisible filter
  narrowing the tabs; the saved start-filter preference is retained for
  when those controls are shown again.
- **Landscape keeps the rule.** A phone held sideways with the keyboard up is
  for reading, and for Insert where its own checks pass. A refused Send names
  the reason and the pane's actual rows. Zoom (shared) is offered, never
  applied for the user, and Send is rechecked from Herdr's next frame. "Hide
  keyboard" and "Rotate to portrait" are offered only when an estimate from
  the measured geometry (`ui/session/PaneRows.kt`) gives the pane 12 rows.
  The estimate counts the pane's share of the grid, the tallest regular
  composer at the font scale, and a generous allowance for portrait's chrome.
- **Shared pane size.** Herdr sizes a pane's terminal for one client. With
  Herdr 0.9.5, after another client connected and left, later resizes from
  this app were not applied until it reconnected. The short-pane rule reads
  the daemon's size, not the phone's, so it stays safe either way. Once the
  grid this client asked for is drawn and the pane is laid out for another
  client, the core refuses Send with `pane_sized_elsewhere` instead of a
  "resizing" that never ends. The notice offers **Fit to this phone**, which
  focuses the pane so Herdr sizes it for the phone; the desktop then shows
  it cropped. In Chat on a pane the desktop isn't on, the action reads **Fit
  here (moves the desktop)**, because focusing moves the desktop too. It runs
  only on that tap, and nothing is resent.
- **One grid owner.** Only the terminal view with Terminal on screen tells
  Herdr its grid (`TerminalView.sharesGrid`). Under Chat the view still
  measures and draws, but after its first grid nothing it fits reaches
  Herdr: a pane bar coming or going, a local read of a split tab or the
  keyboard never resizes the shared panes. The grid it keeps, and that its
  viewport carries, is the one Herdr was told, so `pane_sized_elsewhere` and
  the Send checks compare with that. A switch to Terminal fits the layout it
  brings and reports that grid once, even unchanged. Fit to this phone stays
  the only shared opt-in.
- **Receipt.** Herdr has no delivery acknowledgement for input. The core
  queues a read-only request (`integration.list`, else `worktree.list`) right
  behind the input on the same ordered writer. Its response means the daemon
  read the input. These settle the delivery as *uncertain*, never as an
  error:
  - a rejection or a lost link;
  - input queued when its request cannot be.

  In those cases `composerDeliver` and both Steer steps answer outcome
  `uncertain` with reason `unconfirmed`. Nothing is ever resent
  automatically, and the text stays in the editor until confirmation.
- **Unconfirmed holds the pane.** From the paste until its receipt is
  answered on the same link, the native core refuses any other delivery to
  that (node, session, pane), process-wide. An uncertain delivery keeps the
  pane held across reconnects, tab switches and restarts: the composer
  re-arms the hold from the stored record. Send and Insert stay off in the
  band, the + menu and the larger editor. *Check* only opens Terminal, and
  only *Unlock* releases the pane. Unlock never resends.
- A held pane refuses Send, Insert, Append, Move and composer Paste until
  Unlock. The terminal keyboard and the terminal's own paste are manual and
  are not held.
- **Steer is its own action.** It exists in the native core only; there is no
  UI yet. Send while the agent works stays refused and never becomes a steer.
  A steer is two checked steps (`native/src/steer.rs`).
  - Its paste goes alone, into OMP's empty box, while the same agent instance
    works.
  - Its one Enter follows only after the paste's receipt is answered on the
    same link, while the agent still works, and only when OMP's box shows
    exactly that text.
  - Anything else ends the steer without Enter and leaves the paste in the
    box, so a reconnect or a retry never presses Enter twice. A steer staged
    on a link that was lost has expired: the next Insert, Send or Steer to
    that pane drops it instead of being refused.
  - It was verified once, against OMP: paste and Enter while working joined
    the running turn ("Steering · 1"). Nothing more is assumed.
- **Not done:** queueing, a slash palette and native approvals. They need
  daemon semantics that were not verified. Attachments are described in
  [attachments.md](attachments.md).

## Session screen map

Every action has a visible control; long press is only a shortcut to the
same menu. Nothing floats over the terminal's bottom rows: the composer, the
extra keys and the keyboard sit below it and shrink it.

One window class drives the whole app (`ui/WindowClass.kt`):
- compact below 600 dp wide *or* below 480 dp tall;
- medium from 600 dp;
- expanded from 840 dp.

A sideways phone (915 × 412 dp) is therefore compact. While the keyboard is
up, the class never drops to a narrower one, so typing cannot swap the
layout; it settles when the keyboard closes.

|Area|Phone and medium|Tablet (expanded)|
|---|---|---|
|Header|one 56 dp row (48 in a short window): ☰ with a dot or count while something needs you, then the place button (tab name and ▾ over the connection glyph and host; a tap opens the drawer at this host), one Chat \| Terminal control, ⋮. No back arrow: the session is the root|the same|
|Tab row|none by default: the drawer is the switcher (Settings › Layout › Tab strip shows one)|the same|
|Drawer|modal, min(85%, 360 dp) wide: Jump, Needs you, each host › workspace › tab (› panes of split tabs), New tab and New workspace, and a fixed footer with Hosts, Add host and Settings|the same; never a permanent panel|
|Panes|a pane bar when the tab has more than one pane: a chip per pane|a pane toolbar on every tab: chips plus Split right / Split down / Zoom / Close pane (shared)|
|⋮ menu|New tab, Rename tab, Close tab…; then Split right / Split down / Close pane… (shared; phones only); then Settings, Reconnect (only while a live link is lost) and Disconnect…, which asks first. Shared Zoom is not duplicated in this menu; the pane toolbar and short-pane recovery controls are unchanged. Close pane… is offered only on a split tab, as in the pane toolbar: the only pane closes with its tab, through Close tab…|the same without the pane group|
|Chat composer|one band: +, a 1–5 line field "Message ‹title›", Send; a larger editor on request|the same, centred|
|Terminal input|no Chat composer; a tap in the terminal opens direct IME input, with arrows, Tab, Esc and modifiers in two compact rows above the keyboard|the same|


A window shorter than 480 dp (a phone held sideways) merges the header and
the tab row into one 48 dp row. It holds ←, the place button on one line (the
connection glyph, tab name and ▾, n/N and the marks, at most 220 dp), the tab
row with ‹ ›, the need-you chip, Chat \| Terminal and ⋮. A tap on the place
button opens the drawer there too.
Height and width come from the session window, not the device, so split
screen follows the same rules.

In both rows the place button never shrinks below one 48 dp target
(SESSION-HDR-308). One width rule, the same in Chat and Terminal and in any
language, measures the Chat \| Terminal words and the need-you chip (its
whole count, at least 48 dp) in the current font: when they would leave the
place button less than 96 dp (in the merged row, less than 220 dp for it plus
96 dp for the tab row), Chat \| Terminal shows a chat glyph and a terminal
glyph instead of its words, and the header's gaps close from 4 dp to 1 dp.
Without the chip that glyph row is always one row. With the chip, in the
phone header (SESSION-HDR-WRAP), when even the glyph row would leave the
place button less than 96 dp, the chip, Chat \| Terminal and ⋮ move to a
second 48 dp row, at its end, under ← and the place button: the place keeps
its tab name and the chip its whole count. That row shows the words when
they fit there, else the glyphs. At font 2.0 with a one-digit chip (about
53 dp) one row would leave the place 47 dp at 308 dp and 59 dp at 320 dp, so
both wrap.
Each glyph segment is at least 48 dp wide, is still a selectable tab and is
read by TalkBack as Chat or Terminal with its selected or unavailable state.
The need-you chip is at least 48 dp and shows at most 99+, and TalkBack says
the exact count. ⋮ and Chat \| Terminal never give way.

While the keyboard is up in such a window, it leaves about 138 dp. The
status bar, the merged row and the composer would fill that, and no content
row would show. So while the keyboard is up there:
- The merged row, the pane bar and the status bar step aside; the 1 dp
  accent line stays.
- The mode stays as chosen, and the composer still names its target
  ("Message ‹title›", the To line, a draft's notice).
- The composer moves beside the content, as a column at the bottom right.
  Stacked, it would take a third of the height left. The column is 36 % of
  the session's width, clamped to 280–420 dp, and only where the content
  keeps 360 dp beside it (`sideComposerWidthDp`); otherwise the composer
  stays below. Chat and Terminal then keep the full height above the
  keyboard, at an unchanged font.

Even so, a Terminal at font scale 1.3 or more shows fewer than 3 output rows
over OMP's own input box and status line. That limit is physical, and it
stays. Closing the keyboard brings the rows back. In the same windows the ⋮
menu lists Settings and Disconnect… first, so both are reachable without
scrolling; other widths keep the order above.

Extra keys (`ui/terminal/ExtraKeys.kt`) are a tray of two lines of 7 or 8
caps (44 dp wide and tall, 4–6 dp gaps, 8 dp margins) on `surfaceContainer`
with a 1 dp `outlineVariant` top rule, and further pages a swipe or a tap on
the page dots away. By default page one is Esc Tab Ctrl Alt ⇧ ↑ ⌫ ⌨ over / - |
~ ← ↓ → ↵ (↑ directly above ↓), page two Home End PgUp PgDn Del _ ` and the
image key. ⌨ shows or hides the soft keyboard. Ctrl, Alt and ⇧ latch:
`secondaryContainer`, a dot, and TalkBack reads On/Off; ↵ is `primaryContainer`.
Only the exact default set has hand-placed lines; any other set (a reordered
default included) fills line after line in its saved order, so its first keys
stay on page one, and every enabled key is on some page. A saved row equal to an
old default (the sixteen keys, 0.6.22's fourteen, the 7 × 2 or the 10 × 2 grid,
the last with or without added keys) is that default, not a choice, and
migrates once to the new default, which holds all their keys; any other saved
row keeps its order and every key and gains only ⌨ at its end, once
(`extra_keys_layout` in settings marks the migration). The one-line panel of a
sideways phone typing (QF-6) holds up to 12 keys a line.

Titles: a tab is named by its Herdr name, which stays put while agents
retitle. A pane is named by its agent's task title, else its label, its
directory, or "Tab N"; never a pane ID or a bare agent kind. One sanitizer
drops OMP's "π >" prompt, icon glyphs and spinner frames
(`ReadableTitle.kt`, `Titles.kt`).

Chat or Terminal is remembered per pane, keyed by the Herdr boot and the
pane's program; that stands in for a terminal ID, which the shell view does
not carry. Chat is the default for a recognised agent, and a stored Terminal
choice wins until the process is replaced. Tapping Chat on a pane it cannot
read explains why (a shell, or another program).

Outage (`Outage.kt`, `OutageStrip.kt`):
- A link lost after the screen was live keeps the last screen and lays a
  thin M3 strip over its top, under the header. The strip shows "Showing what
  was saved at ‹time›" and the link's own report, with Retry and ✕.
- The time is when the loss was seen. A link that wedged before that may have
  been stale earlier.
- The strip comes up only after the loss lasts 1 s, so a blip shows nothing.
  ✕ hides it until the outage ends, and ⋮ → Reconnect stays.
- A retry starts a new connection, whose screen starts empty, so the strip
  then says "Reconnecting…, last live at ‹time›" with a spinner on Retry.
- Recovering from an outage whose strip was shown says "Reconnected" once. A
  blip, a first connect, or a new loss before that say nothing.
- The copy names no cause: the app does not read the device's network state,
  so it cannot tell offline from unreachable and says neither.
- A first connect that fails, and every state that needs a decision (host
  key, sign-in, Herdr missing or incompatible, setup), keep the centred card.
- Chat uses the same strip, gate and copy for a transcript read that fails
  while the link is up. A lost link shows only the session's strip.

Switcher:
- Search requires every word to match a workspace, branch, tab, pane,
  directory, agent or title.
- Filters: All / Needs you (n) / Working (n).
- Recent and Pinned share one chip row.
- Then each workspace is a heading with its tabs in Herdr's order: a one-pane
  tab is one row, and a split tab lists its panes.
- Only the current target is highlighted, and each row has a ⋮ button.

## Navigation

- **One main screen.** The session (Chat or Terminal of the current pane) is
  the root. A launch opens the host and pane last viewed; with no saved host it
  opens the add-host onboarding, and a host that is offline shows its session
  screen with the offline state and the draft kept. There is no bottom bar and
  no rail.
- **Drawer.** ☰, the title's ▾, a right swipe from the left edge, or a right
  swipe anywhere in Chat (not in Terminal, which keeps its horizontal gestures)
  opens a modal drawer; swipe left, the scrim, Back or picking something closes
  it. Settings, Hosts, the host editor and import are pages pushed from it,
  with ← back to the session. A notification or deep link opens its pane on the
  session with the drawer closed; a summary notification opens the drawer.
- **Settings sections.** Appearance, Terminal, Composer, Layout,
  Notifications & privacy, Security & hosts, About. Keys & certificates and
  Known hosts live in Security & hosts only, and the Hosts screen keeps
  Import SSH config. Opened from a session, the index says where Back
  returns.
- **Appearance selection.** Launcher variants are picture choices drawn from
  their actual adaptive icon resources; outline, check and radio semantics show
  selection. Wood keeps the Default alias; Ember, Signal, Pasture, Meadow and
  Dusk reuse the prepared crook geometry and colours. Mono and Contrast keep
  their stored names. Material You is first on supported devices, followed by
  the fixed Herdline Material 3 family, with explicit Material badges. Other
  palettes and saved ids remain unchanged.
- **Visual refinement from device captures.** The pinned Settings preview has
  a separator from scrolling controls; icon artwork uses an outline of its actual
  adaptive mask. Theme cards share growable height, not a fixed text-clipping
  height. Host counts use short separate chips; Agents keep status words outside
  truncated location text and status filters on one scrollable row. The session
  attention control keeps a compact count and a full spoken label.
- **Why Send is off.** When Herdr's precheck refuses Send for a written
  draft, its reason shows as the composer notice before any tap, with the
  same actions a refusal offers.
- **Agents** lists the agents on every connected host, filtered by status and
  by one host's workspace. Tapping one opens that exact pane.
- **Attention ordering** is a projection: the Needs you filter, the header
  chip and Agents. Herdr's topology rows themselves never reorder.
- **Shared state.** Pane zoom and splits are Herdr's, and every client sees
  them, so each control says "(shared)" and the phone never zooms on its
  own. A short-pane notice offers Zoom (shared) to turn zoom on, never off.
- **Forward scroll stops at the live bottom of an agent's pane**
  (`input::touch`). Swipes reach Herdr as wheel steps. A forward swipe at the
  bottom once recalled an old prompt into OMP's input box. So for a pane that
  runs an agent, forward steps go only as far as Herdr's reported offset back
  to the bottom, and none go when there is no offset.
  - Backward scroll is unchanged.
  - Panes whose program reads the mouse or uses the alternate screen get
    every step, as do shells and an open popup.
- **Navigation swipes.** The workspace/tab title button and Chat content recognise
  optional, default-on shortcuts; Settings › Layout › Gestures disables them.
  Left selects the next tab and right the previous one in the current
  workspace, stopping at either end. On the title only, down opens Tabs or
  reveals the sidebar on a wide layout; up hides the keyboard without clearing focus
  or the draft. The direction is physical, not reversed by the locale.
  Explicit tab changes focus the chosen pane on Herdr in the same action.
  Chat content claims horizontal swipes only; vertical scrolling, long-press
  selection and unclaimed multi-touch remain with the content. Terminal also
  recognises local horizontal tab swipes, so a shell tab never traps navigation;
  vertical drags, selection and pinch retain their terminal actions. The tab
  strip retains its sideways scrolling.
  Title tap still opens Tabs and long press opens Rename / Close.
  No gesture sends, inserts, stops an agent or closes a tab. A swipe acts
  once on release, after at least 24 dp (and touch slop) on a clearly
  dominant axis. A diagonal, second finger, cancellation or destination
  change cancels it. Layout reset restores the header-swipes switch.
  With the switch off, a drag is still not a tap: it neither navigates nor
  opens Tabs. Ordinary tap and long press remain available.
- **Lock-screen words** (`service/NotificationContent.kt`):
  - There is one pure choice per notification (attached card, connection
    lost, agent note, group summary), made from the privacy setting and the
    lock state.
  - While locked, Hidden names no host, agent, task, status or link state, in
    the main content or the publicVersion. Names shows agent, status and
    host, never Herdr's title or body. Full shows everything.
  - Android shows publicVersion only when it redacts by itself, so the locked
    words are also the main content. Every notification is re-posted on the
    lock edges, except the connection-lost note, whose words are the same
    locked or not.
  - A setting change re-posts all of them. Every notification also carries a
    publicVersion with its locked words.
- **Live update** (see [notifications.md](notifications.md)). The foreground
  notification is the one live item; nothing posts a second status card. It
  is the counts-only agent dashboard (working, need input, idle); there is no
  per-agent pinned card, and so no pin sheet, no separate live lock level and
  no Unpin action. Agent attention and done notifications cover every agent.
- **Screen off counts as locked.** With a lock delay, the keyguard engages on
  an alarm that sends no broadcast. So the words are redacted when the screen
  goes off, and the full words return on screen-on without a keyguard, or on
  unlock.
  - Without a connection service nothing keeps the process alive. So before
    the last connection closes (on Disconnect, and again when the service
    stops), the app holds the notes in the shade at their locked words, and
    they keep them until a connection starts again.
  - A privacy change re-words them at app scope, with or without a service.
  - Identical re-posts are skipped to stay under Android's update rate limit.
    1.5 s after a burst, the posted words are compared and re-posted if
    Android dropped one.
  - Notifications of an earlier process are removed at process start.
  - A user loses unread agent notes on a process death; the lock screen shows
    nothing that Hidden forbids.

## Chat

- **Chat presentation.** Inline-code chips use a distinct theme-aware tint;
  explicitly labelled code fences get lightweight syntax colors without
  changing the selectable/copied source. Unknown fence languages stay plain.
  A compact footer shows the last recorded assistant message's model/provider
  and per-message USD estimate where present, never a guessed current model
  or a sum over a partially loaded history. Model/provider gets its own
  11 sp monospace row; directory and reply cost share the next. The footer
  has no separate filled panel and sits immediately above the input, below
  notices, queues and attachments. Its full area remains a 48 dp Details
  target. The directory comes from the exact pane's last reported view.
  Tap shows full values, token counts and provenance; missing values are
  omitted. Cached/offline metadata is marked. On a dense keyboard/landscape
  layout it scrolls with the messages rather than taking a fixed row.
- **Working status.** In stacked editable Chat, Working and Stop share the
  metadata footer's single 48 dp block, rather than adding another 48 dp
  list row. The list's normal bottom padding and composer's top outer pad
  are removed at this boundary; Latest-pill clearance remains when needed.
  A short transcript is bottom-aligned instead of leaving the unused list
  height between its final message and the controls; long history keeps its
  normal order and scrolling.
  Stop and Details retain separate 48 dp targets. Their existing callbacks
  and checked routes are unchanged; pending/errors appear below the block.
  Dense/read-only Chat retains the in-list status fallback.
- **Same agent, read-only.** Chat is a second view of the OMP agent already
  in the pane. It reads that agent's session file and nothing else: no ACP,
  no import or resume, no second OMP. Prompts go through the composer to the
  same pane, under the same Insert/Send rules. Dialogs are answered in Chat
  where the agent's endpoint carries them, else in the terminal, from a card
  that opens it.
- **Fresh OMP sessions.** OMP allocates a session path before writing its
  first assistant turn. An exact Herdr-reported OMP path below an authorized
  existing session directory, with a foreground OMP PID, reads as zero bytes
  until that file appears. Chat shows No messages yet and keeps polling;
  the real identity and pre-send history boundary remain intact. A recognized
  foreground OMP that has not reported any reference instead yields a
  transient pending state with no invented identity. Unsafe paths, missing
  process proof and real transport errors never become empty history.
  Existing draft, instance, dialog and delivery gates are unchanged.
- **Create and open.** New tab offers Shell by default and the fixed Herdr
  harness kinds found by a bounded read-only executable probe on that host.
  Creating is one `tab.create` with focus enabled, including Workspace rails;
  the app follows its exact returned tab/root-pane IDs, never a topology guess.
  Only an explicitly chosen harness invokes `agent.start` in that fresh pane.
  There is no automatic prompt, install or resume, and no automatic retry
  after an unknown result. Starting fails visibly without deleting the tab.
- **Identity from Herdr's CLI.** The client endpoint the app speaks has no
  `pane.get` or process info. So each read runs `herdr --session S pane get P`
  and `pane process-info --pane P` on the host, over an exec channel of the
  live connection's SSH session (no new login per poll). The identity is
  (pane, terminal, agent, foreground PID and the exact `agent_session` reference).
  Any change restarts history from the new session's tail. A resolver refusal
  for an obsolete reference first checks the emitted current identity; a
  replacement resets the bounded read, while the same identity retains the
  original refusal. OpenCode sequence reads recover the same way. A reconnect
  is a new connection and starts over too.
- **Confinement.** Absolute session-file syntax is admitted on the phone;
  the host resolves default or configured OMP/Pi roots, OMP profile/XDG
  paths, `CLAUDE_CONFIG_DIR` and `CODEX_HOME`. Every root and file must
  canonically stay below the SSH account's HOME, and ID resolution must
  match exactly one file. A reported path alone never authorizes an
  arbitrary folder. Configured roots come only from the exec shell's own
  environment and the `argv` Herdr's `process-info` reports for the pane's
  process; no other process's environment, cmdline or cwd is read (10063;
  10057-10062 read `/proc/<pid>/environ` and `cmdline`). A root set only in
  the agent's environment is not known and refuses, never guessed.
  - The profile is the one omp 18.18.8 takes itself (`extractProfileFlags`):
    a string flag's value, an argument after `--` or after a first-token
    subcommand is never `--profile`. `~` is never expanded, as in OMP.
    Under `bun run <script>`, a subcommand right after the script is not
    seen as one; harmless, as it can only name a HOME-bounded profile root.
  - A root OMP picks up later (a project `.env` via `refreshDirsFromEnv`,
    `setProfile`) is not authorized and refuses, never guessed.
  - The default `~/.omp/agent/sessions` stays authorized for every OMP
    process, named profile or XDG included: it is HOME-bounded, and Herdr
    must still report the exact file.
  - A root or file outside HOME is refused as `outside_home`; other
    confinement failures are `unconfined`.
- **Incremental and bounded.** Chat reads byte ranges by offset: the newest
  256 KiB, then appends from the last complete line (a partial line waits),
  and older pages on request.
  - OMP lines reach 723 KB (tool results, compactions), so a window that cuts
    one line doubles, up to 8 MiB.
  - A shrunken or rewritten file restarts from its end.
  - Entries are keyed by offset, so overlaps never repeat a turn.
  - Text, results and arguments are cut at 64/16/8 KiB.
- **Branches.** The current branch is the parent chain of the newest entry.
  Older loaded entries that the chain has not reached yet stay visible.
- **Scrolling.** The view follows new messages only while at the bottom:
  within 24 dp of the list's end, so a fling that stops just short still
  follows.
  - Only the reader's own drag (and its fling) decides. Anything else that
    moves the end away while following (the keyboard, the composer, a
    rotation, a recreated screen restoring an old position) re-pins it to the
    end instead of unfollowing, and the follow choice survives a recreation.
  - Scrolled up, the view stays put and offers "Latest".
  - "Load older" is the list's first row, never a control over the newest
    messages. The message being read keeps its place on screen when older
    ones go in above.
- **A waiting question.** While the agent is blocked, chat names what waits
  only when the newest tool is the one call without a result; with two or
  more unanswered calls it names nothing. When that call is a complete `ask`
  with one question, the question and its choice labels show as text. Where
  the agent's endpoint carries its dialogs, Chat shows them as cards and
  submits only the user's own choice. Without that, its only action is Answer
  in Terminal, and nothing is sent.
- **Tool runs fold.** Three or more steps in a row (tools and the Thinking
  between them, at least one tool) fold into one 48 dp two-line row. The row
  shows the tool count and names with a failed and a denied badge, then the
  last step.
  - An `ask`, a `task` (delegated agent) and the call a blocked agent waits
    on stand alone and split the run.
  - While a step runs, the run shows its last 6 steps under an "N earlier
    steps" row. A run seen live stays that way once it finishes; one seen
    only finished starts folded.
- **Tool cards.** A collapsed card stays one 36 dp row: a state glyph (each
  with a TalkBack label), the name, the intent, a chip for failed, `exit N` or
  denied, and a chevron.
  - Denied means OMP's own refusal wording: an approval prompt, a deny
    policy, or an extension, preflight rule or hook blocking without a
    reason. An abort, a timeout, an edit rejection or an extension's own
    reason is failed.
  - The exit code is read only from OMP's last line `Command exited with
    code N` on `bash` and `eval`. So it is unknown when the result was cut
    for chat (the core keeps a result's head).
  - Open, the card shows the output's last 10 lines on a container surface,
    with Show all N.
- **Delegated children.** A `task` call's result lists its children in
  `subagents[]` — `{id, agent, type, status, task, stage, output, error,
  durationMs, requests, exitCode}`, at most 64 entries with `output` cut to
  4096 chars. Each child is one row under the tool card, matched by its
  exact id: a later snapshot merges into the same rows and never discards
  children an earlier one listed. A settled end (`subagent_ends`,
  `{id,status,durationMs}`, terminal statuses only) closes exactly the rows
  its ids name and is sticky: no snapshot reopens them. Live per-child
  progress is a host event, not something the transcript records: the host
  extension's live state (`IngressState.subagents`, `parentCallId` naming the
  spawning call) folds into the rows between file reads, and a closed
  session loses it — nothing fabricates it. The live state needs OMP's
  public `pi.events` API; without it the persisted fallback above still
  draws children from `subagents[]` snapshots and `subagent_ends`.
  **Upstream prerequisite.** The extension's control endpoint
  (`host/omp/herdline-ingress.ts`, with `host/omp/live-subagents.ts`) needs
  OMP control hooks that no public OMP release offers (checked up to
  v18.20.2): `ctx.getQueuedMessages` with request-id entries,
  `ctx.withdrawQueuedMessage`, `ctx.ui.hasOpenDialog`,
  `ctx.ui.getOpenDialogs`, `ctx.ui.submitDialog` and `ctx.isCollabSession`
  (asked per request: without it each request is refused as
  `collab_state_unknown`). On stock
  OMP the extension reports Unsupported with the missing hook names.
  Direct endpoint delivery stays refused. The user may explicitly select
  checked pane input for that exact connection/boot/instance; ordinary Send
  then uses the existing native editor/dialog/instance checks and history
  receipt. This is not automatic fallback after an error. Reconnection or
  instance replacement resets it. Endpoint image Steer, queue management and
  Chat questionnaire replies still require upstream hooks.
  A task tool never claims Done while one of its children runs, and such a
  run keeps its steps visible instead of folding away.
- **Reading width.** Prose (paragraphs, headings, lists, quotes, rules and
  Thinking) is at most 560 dp, about 80 characters of body text a line. It
  starts at the same left edge as code and tools.
  - A user bubble's row is capped at 560 dp too, so bubbles end on the prose
    edge; a bubble is at most 85 % of it.
  - Code blocks, tables and tool cards take the list's full width and still
    scroll sideways.
  - The caps are in dp, so font scaling never shrinks text. Phones in
    portrait are narrower than the cap.
- **The tab's title once.** Each turn's agent label reads "omp". Only the
  first labelled line in the list adds " · ‹tab›", and after older history
  loads, the title moves to the new first turn. Only the label text changes:
  list keys, the Load older anchor and every row stay as they were.
- **Send in Chat** uses a live same-instance endpoint where available. The
  validated PTY fallback reads the whole host editor, not the hidden phone
  crop, and still refuses a remote draft, popup, blocked agent or short OMP
  editor. Terminal delivery retains its own viewport gate unchanged.
- **PTY confirmation** requires a new user entry after the pre-send history
  boundary in the exact bound instance. For OMP, the expected text follows
  its pinned paste/submit rules: control filtering, line-end folding, NFC,
  three spaces per tab and ECMAScript edge trimming. The recorded entry is
  compared whole, unchanged and untruncated; other programs remain exact.
  PTY image sends persist the staged image count and submitted body (including
  file mentions): OMP's sequential leading `[Image #N, WxH]` markers are matched
  only with that many recorded image blocks and the exact remaining body.
  A text-only send never adopts an image turn. Old held image drafts recover
  these expectations from their still-staged attachments; nothing is resent.
  A missing match keeps the hold. Nothing is resent or unlocked on a timer.
  The watch advances a separate read cursor to each page's end without
  changing that pre-send boundary. Native readers may overlap their previous
  row; their reset flag marks rewrites or gaps. A reset, reversed range or
  changed instance ends the watch unconfirmed. While the bound agent works,
  any PTY Send or Steer keeps its read deadline 20 seconds ahead: stock OMP
  may create the entire first-session file only after the assistant replies.
  Once idle, that remaining window expires without confirming or resending.
  OMP steers use the same comparison. Runtime-dependent rewrites (emoticon
  expansion, extensions or prompt templates) are not guessed: if they change
  the stored text, confirmation remains held rather than accepting another
  possible message. This does not change the input or runtime settings.
- **Unreadable Chat re-checks once** (F-OBS1, `ui/session/ChatRecheck.kt`).
  A Chat tap on a pane Chat fell back from, for a transient reason, reads
  it once and switches to Chat on success while the tap is still pending:
  same pane and tab, no Terminal choice or input since. A new agent in the
  pane (its kind or Herdr name, never a status change) reads it once while
  no Chat polls it; that success only ends the fallback. A typed refusal
  never reads. Reads conflate, one in flight; there is no timer.
- **Chat or Terminal is remembered per pane** (`data/PaneModes.kt`).
  - It is keyed by node, Herdr session and pane, and stored with the daemon
    run (`boot`) and the program it was chosen for.
  - It survives tab switches, Settings, reconnects and relaunches.
  - Chat is the default where Chat can read the agent, and either choice is
    stored.
  - Whenever the view shows another run, a missing pane or a different
    program in the pane (a shell included), the choice is dropped, so a
    replaced process starts in the default again.
  - Limit: OMP replaced by another OMP while the app is not connected looks
    the same to the view, which has no PID. Chat itself then restarts from
    the new session file, as above.
- **Activity order.** Herdr sends no activity time. Each agent carries
  Herdr's `state_change_seq` (`Agent.stateSeq`, from `native/src/view.rs`),
  which orders its last state change against the others. It is not output
  activity and has no clock; it is null when an older core does not send it.

### Reading here and the desktop

Herdr has one shared focus per session: the pane the desktop and the
Terminal view show. Chat keeps its own target, the pane **read here**
(`ReadingTarget` in `ui/session/ChatTarget.kt`), so later desktop changes do
not pull the phone away from its conversation.

- **Only a choice on the phone sets it:** a tab, a pane, a switcher row, an
  Agents row, a banner, a notification, or a tap on a pane in the terminal.
  A desktop focus change never moves it. Explicit pane, tab and workspace
  choices also focus that exact destination on Herdr, without a second Show.
- **Adopted once.** On the first view of a daemon run it takes the pane a
  notification or Agents row opened, else the desktop's pane, read once and
  not followed. A new run drops it, because pane IDs are unique only within
  one run. A new OMP instance in the same pane keeps it; the transcript's own
  identity restarts what Chat shows.
- **Tabs and workspaces.** Choosing a tab reads the pane last read there on
  this phone, else the one Herdr reports focused in it, else its first OMP
  pane, else its first pane. A Terminal choice of a tab or workspace lands
  where Herdr puts the focus, and that pane becomes the one read here.
- **Saying where the desktop is.** When the desktop is on another pane, Chat
  shows "Desktop: ‹tab›" (spoken "Reading ‹pane› here. The desktop is on
  ‹tab›.") and the composer says "Sends into ‹pane›'s terminal".
- **Terminal shows the desktop.** Switching from Chat to Terminal shows
  Herdr's focused pane as it is and, when it isn't the one read here, says
  "Terminal shows the desktop's pane, ‹tab›. You were reading ‹pane›." It
  does not focus the read pane on its own.
- **Send stays a terminal action.** Send still pastes and presses Enter in
  the read pane's terminal; there is no semantic channel. Its checks read
  that terminal, so when the desktop is on another pane they cannot see it:
  Send is refused ("Not sent: Send types into ‹pane›'s terminal, and that
  terminal can't be checked from here right now. Your text is kept."). The
  notice offers Insert without Enter where Insert's own check passes, and
  **Show ‹pane› (moves the desktop)** remains a recovery action when focus
  changed elsewhere or a notification was read locally. Nothing is resent.
- **A closed pane.** If the read pane closes, Chat says "‹pane› has closed.
  Your draft is kept." and never falls back to the desktop's pane by itself.

### Images in Chat

User, assistant and tool-result images are read through the existing
`Native.transcript` call (no new JNI export). A request carrying `media`
(version 1) answers one image; pages carry only descriptors, never bytes.

- **Descriptors.** An image block is `{type:"image", part, source}` with
  `source` `{kind:"inline", bytes}` (decoded size from the base64 length),
  `{kind:"blob", hash}` for OMP's `blob:sha256:<64 lowercase hex>`, or
  `{kind:"unreadable"}` for anything else. A tool result's `images` is an
  array of the same. Entries carry `end`, so an image is named by its entry
  id, its line `[offset, end)` and its content index.
- **The entry is the authority, not the hash.** A media read re-reads exactly
  that line of the session file, confined as pages are, and serves an image
  only if the line is still that whole entry (same start, length, id) and
  the part is still an image. A blob is read only when that part's data is
  exactly `blob:sha256:<hash>` (the host checks before reading the store;
  the core checks again exactly), and its bytes must hash to that name, else
  `corrupt`. A hash the phone sends is never enough to read a blob.
- **One instance, one exec.** The pane, the line, the blob and the pane again
  are read in one exec. Both reports must name the instance the request was
  made for (pane, terminal, OMP pid, session file), else `instance_changed`.
- **The blob store is the OMP process's own.** It is resolved from the
  `argv` Herdr's `process-info` reports for that pid and the exec shell's own
  environment, by the same resolver and profile rules as the session roots
  (Confinement, above): the `--profile` omp's `extractProfileFlags` takes,
  else `OMP_PROFILE` when set, else `PI_PROFILE`;
  `~/.omp/profiles/<name>/agent`, or without a profile `PI_CODING_AGENT_DIR`
  (unless derived from the environment's profile), else `~/.omp/agent`;
  `$XDG_DATA_HOME/omp` (with a profile `…/profiles/<name>`) takes its place
  when it exists. What cannot be pinned down is refused as `unknown_store`,
  never guessed: no such process in Herdr's report, `PI_CONFIG_DIR`,
  relative paths, profile names OMP rejects. The
  store must resolve inside `$HOME`, and a blob that
  links out of it is refused (`unconfined`). XDG existence is checked at read
  time, not when OMP started.
- **Bounds.** At most 20 MiB of decoded image; a larger blob or inline image
  is `too_large`. Pages grow up to 32 MiB, enough for one line holding a
  20 MiB inline image, so such a line never wedges the reader; a longer line
  is an explicit error. Reads get 20 s plus 1 s per 512 KiB.
- **The MIME comes from the bytes.** PNG, JPEG, GIF and WebP by their magic
  bytes; anything else, or invalid base64, is `unsupported`.
- **Refusals.** `instance_changed`, `moved` (the line no longer names that
  image), `missing`, `unconfined`, `unknown_store`, `corrupt`, `too_large`,
  `unsupported`, `version`. Link failures stay errors, not refusals.
- **Steering labels.** A user message OMP saved with `steering: true` reads
  "Steering message"; with `liveSteered: true`, "Steered into active
  response". Neither means it is still queued: the queue is the ingress
  panel's, below.
- **Unsupported endpoint diagnostics stay compact.** The composer's persistent
  summary says Send is refused and nothing was typed; Details opens the full
  missing-hook explanation in a scrollable dialog. Closing it or going Back
  preserves the draft and the refusal. The raw hook list never consumes the
  conversation viewport, and presentation never changes the delivery gates.

### Chat Send through the OMP endpoint

Chat's Send goes into OMP through the `herdline-ingress` extension
(`host/omp/herdline-ingress.ts`, a repository asset: installed only on the
user's own decision), using OMP extension hooks that only the herdline-omp
`erikfrish/herdline-ingress` branch has (Slices O and O2; see the upstream
prerequisite above).

- **Route.** With a Live endpoint for exactly the draft's instance, Send and
  steer go through it and the PTY box checks do not gate them; `auto`
  steers a working agent and starts an idle one's turn. Insert stays on PTY.
- **Availability follows the selected route.** By default an unsupported or
  unusable endpoint disables Send even if the pane check passes. Only an
  explicit choice on Unsupported stock OMP selects checked pane input; that
  choice never overrides a failed native pane gate. Unusable and uncertain
  endpoint requests never fall back. A Live endpoint keeps its existing
  direct route; Insert keeps its own PTY checks.
- **Fallback and consent.** An absent endpoint may use the validated pane
  route automatically. A known Unsupported OMP endpoint requires explicit
  checked-pane consent before any attempt, tied to the current connection,
  daemon boot and exact real instance. Nothing is resent automatically, and
  once a request may have reached a socket its uncertain outcome stands.
- **Discovery.** Over the link's exec: the pane report gives the OMP pid;
  `<runtime>/herdline-ingress/<sessionId>-<pid>.json`, where `<runtime>` is
  the exec shell's own `$XDG_RUNTIME_DIR`, else `/run/user/<uid>`; no other
  process's environment is read (10062), so an extension that published
  elsewhere is absent. The directory 0700 and the sidecar 0600, both this
  user's and no links, and its `sessionFile` exactly the instance's. The
  exchange re-checks the sidecar bytes and the 0600 socket, then talks
  through `socat` (20 s idle) without half-closing before the answer.
- **Wire.** Newline-delimited compact JSON:
  ```
  send     {v:1, id, instance:{sessionId, sessionFile, pid, nonce}, text, attachments?:[{path, mimeType}], deliverAs}
        -> {id, outcome: accepted|admitted|replayed|refused|uncertain, reason?, state:{idle, queued:[{requestId|null, text, queue}]}}
  status   {v:1, id, op:"status"}        -> stored outcome or uncertain; never sends
  withdraw {v:1, id, op:"withdraw"}      -> {id, withdrawn, state}
  dialogs  {v:1, id, op:"dialogs"}       -> {id, dialogs:[OpenDialog…]}
  dialog_submit {v:1, id, op:"dialog_submit", dialogId, answer} -> {id, dialogId, result}
  push     {queue:[…], liveSteered}  |  {dialogs:[…]}
  ```
  A send is refused in this order: `instance_changed`, then a known id is
  answered from its record, `dialog_open`, `collab` (`ctx.isCollabSession()`
  true) or `collab_state_unknown` (it throws or this OMP lacks it),
  `unsupported_type` (not PNG/JPEG/GIF/WebP, or not a regular file inside
  Herdline's staging root by real path), `too_large` (over 20 MiB),
  `empty`, and `dropped` when OMP drops it. Collab is asked per request,
  never published as `unsupported`.
- **Outcomes.** `accepted`: OMP's queue showed the request id; `admitted`:
  an idle send's user message reached `message_end` with it; `replayed`: a
  repeated id with a durable accepted/admitted record. A pending record or
  another digest under the same id is `uncertain`; a stored refusal
  repeats with its reason.
- **Persistence fence.** Every record is a `herdline-ingress` session
  entry: `appendEntry`, then `await sessionManager.ensureOnDisk()`, then
  `await sessionManager.flush()` (O2; an OMP without it gets `flush` in the
  sidecar's `unsupported`). The pending record is fenced before
  `sendUserMessage`, and a final accepted/admitted before its answer. A
  settled outcome counts in memory only once fenced (pending, which reads
  as `uncertain`, is held at once), so a failed final write stays pending
  and `status` says `uncertain`. This survives OMP crashing, not a
  power loss: nothing is fsynced, and no such durability is claimed. A
  restart rebuilds the records from the session.
- **One send per id.** A request id is reserved before the first await; a
  concurrent duplicate is `uncertain` (in progress), a later one is
  answered from its record. After the attachment reads and the pending
  fence, the exact session, path and nonce, `dialog_open` and collab are
  checked again right before `sendUserMessage`; a late refusal sends
  nothing.
- **Dialogs.** The snapshot and the submit pass OMP's O2 types through
  verbatim; a submit answers only its exact `dialogId` (a form's answer is
  `{data: …}`), never a PTY Enter, never a default or auto-approval. A
  submit with no result for that dialog is a failure, never `submitted`.
  Send still refuses `dialog_open` while any dialog is open. The forms UI is
  `core/ChatDialog.kt` and `ui/chat/ChatForms.kt`.
- **Native ↔ Kotlin.** `Native.ingress(session, json)`; the request is
  `{op: send|status|state|withdraw|dialogs|dialog_submit|abort, node, session,
  boot, pane, agent, instance:{pane_id, terminal_id, pid, path}, id, text?,
  attachments?, deliverAs?: auto|steer, dialogId?, answer?}`. Replies:
  `{"endpoint":"absent"}`, `{"endpoint":"unsupported","missing":[…]}`,
  `{"endpoint":"unusable","reason"}`, `{"endpoint":"live", "id", "outcome",
  "reason"?, "state"?}` (send, status), `{"endpoint":"live","state"}`,
  `{"endpoint":"live","id","withdrawn"}`, `{"endpoint":"live","dialogs"}`,
  `{"endpoint":"live","dialogId","result"}`, `{"endpoint":"live","aborted"}`,
  and the core's own
  `{"outcome":"refused","reason"}` before anything left (`unsettled` while a
  PTY delivery holds the pane, attachment reasons). A send whose call fails
  after it may have left is uncertain; the other ops fail.
- **Pending queue.** Chat polls the endpoint's state at the instance poll
  interval, also while the queue is empty, and shows the waiting entries
  with Withdraw; a desktop-queued entry (no request id) reads "From the
  desktop". It never infers a pending entry from history or the terminal.
- **Recovery.** An endpoint send writes ahead a Queued record with receipt
  `ingress:<id>`; reloaded, it is Uncertain, and Check asks `status`.

### Pi runs the same Chat hook

Pi (`@earendil-works/pi-coding-agent`, which OMP forked) loads the same
`host/omp` files; `pi-compat.ts` feature-detects it (no `pi.logger`) and
supplies, from Pi's public API only, what OMP's hooks provide. Its sidecar
lists the hooks it lacks (`unsupported`) and exactly the caps it has, so
Send takes the basic profile and nothing types into the pane:

- **Has:** `send_basic`/`steer_basic` (outcome read from Pi's `input`,
  `message_end` and `agent_end` events: Pi's `sendUserMessage` returns nothing
  and carries no request id), `commands`, `models`/`set_model` (model registry,
  or `--models` scope), `set_thinking` (Pi's own level rule), `context`, Stop
  through `ctx.abort` (`ops: ["abort"]`, the one op Pi offers beyond basic),
  and `ask_*` for the blocking `select`/`confirm`/`input` dialogs an extension
  opens (`pi-dialogs.ts`; Pi has no `ask` tool).
- **Lacks:** queue list and withdraw (steers are accepted when Pi reports a
  pending message, never listed), dialog snapshot, session flush (records
  persist with Pi's own session writes, from its first reply), subagents,
  `editor`/`custom` dialogs (no abort signal), the OMP status OSC.
- **Install:** `omp_discovery.py pi:install` writes `~/.pi/agent/extensions/herdline-chat/`
  with a `pi.extensions` manifest, the same private, owned, digest-recorded
  folder as OMP's. Files travel on stdin: together they outgrow one argument.

### Codex, OpenCode and Kilo input binding

Control-API input requires a positive foreground PID as well as the exact
pane, terminal and session reference. A retained session identity without
its foreground process does not authorize a send. OpenCode and Kilo connect
only to their private, already-running loopback server registration under
this user's default state directories (OpenCode `service*.json`, Kilo
`daemon.json`, mode 0600, own uid, live pid): no automatic service start,
HTTP redirects or environment proxy routing. The registered server must be
the pane's own: its pid runs in the pane's process tree, under the pane's
root process (Herdr's `shell_pid` in the same report the gate verified),
read from pid ancestry only, never another process's environment or
command line. Kilo's daemon started in the pane beside its TUI (`kilo
daemon start --foreground &`, then `kilo`) is the TUI's sibling under that
shell and counts as the pane's own. Another pane's server on the same data
root (a `serve --service` beside an `opencode --standalone`, whose own
server listens on stdio only) is never
asked, for any op, and answers `no_server`, as a bare TUI that registers
nothing does, and as a pane Herdr reports no shell for. An unknown
acknowledgement after POST remains uncertain; discovery failure before
POST is a refusal.

Over that server, Chat reads the session's open permission requests and
questions while the agent is Blocked, as dialogs (permissions with an Allow
once / Always allow / Reject choice), sends the user's explicit reply to
exactly one open request, and offers Stop while it works (OpenCode
`interrupt`, Kilo `abort`). Kilo's text Send with staged files, Steer,
withdraw, status, state and children go through its v1 server
(`kilo_ctl.py`, pinned v7.8.27 03a6f07); nothing of Kilo is typed into the
pane. A plain Kilo send while it works is refused `agent_working`; a Steer
is a send to the session at work, run at the turn's next step boundary, and
a Steer that finds it idle is refused `agent_idle`, never a new turn. Kilo
lists no waiting prompt, so Chat's queue for Kilo shows only the steers this
app recorded as waiting, while the server reads the session at work, and
withdraw takes back exactly one of them by its id; an idle read drops them.
Kilo has no queue behind the turn and no promote: both are answered
unsupported by name. Codex answers `abort` and dialogs as unsupported. The
real loopback transport boundary is exercised with
`python3 -B host/py/agent_chat/test_opencode_ctl.py` and
`python3 -B host/py/agent_chat/test_kilo_ctl.py`.


### Questions and submitted answers

Chat reads open questions from the same OMP instance's ingress endpoint.
The host parses HTML once; Android renders its normalized sections, context,
radio/checkbox/select controls and text fields, preserving defaults and
hidden values. Only an explicit Submit sends `{data}` to the exact dialog
ID. OMP validates the answer and races it against the local host: first
answer wins. This is not a prompt, approval by default or terminal Enter.

A fieldset legend is the visible heading for an otherwise unlabelled choice
group; Android does not repeat the technical HTML field name underneath it.
Explicit field labels and names of ungrouped controls stay visible, and required
groups retain their required indicator and accessible group name.


An outer ask and its nested host dialog share one question. Android hides a
child while its `parentId` is open and submits only the visible outer dialog.
`submittable: false` disables answers and removes Submit; waits and unsupported
host surfaces are never turned into approvals or prompt sends.

A failed submit is unconfirmed and is not retried automatically. The user's
answers remain visible, with actions disabled until the dialog is resolved.
An instance or dialog change never inherits an earlier answer. Password
fields are masked and excluded from Android saved state; display-only
persisted answers are masked by OMP before export.

An answered ask shows its questions, every recorded option and the selected
values. A timed-out default is labelled as such, never as the user's choice.
A selected answer is not repeated below the options when its text is exactly
the selected option labels. Distinct summaries and Other text remain, and no
unselected variant is dropped. Ask tool heads use intent or the recorded question
instead of raw JSON/HTML arguments. Required controls use a visible asterisk with
spoken required semantics; the validation summary names the controls to check.
Old records without structured details retain their original output.
Inline bitmap form pictures are sampled and bounded. External pictures and
SVG receive an explicit media notice; no arbitrary file or network fetch
and no script-enabled HTML surface is opened by a form.

## Creating workspaces from mobile

New workspace is available from the Tabs workspace scope menu, sidebar and session menu,
including when workspaces already exist or a search/filter is active. Opening
the form makes no request. Create sends one acknowledged `workspace.create`
with an optional name, folder, source workspace and environment, plus an
explicit focus choice. Nonblank names, paths and environment values are sent
verbatim. A folder overrides the source; Daemon default leaves both absent.
Classic Herdr then follows its configured creation policy; herdr-core uses
its terminal default directory when no folder/source is supplied.

Both backends apply the supplied fields; herdr-core no longer drops name,
folder or environment. An unknown source is refused before terminal creation.
User environment overrides terminal defaults, but classic Herdr still owns
its integration identity variables. Duplicate environment names must be
resolved in the form instead of silently overwriting one value.

A definite refusal keeps the form editable with the server's error. A lost
answer or malformed success leaves creation unknown: the form offers Close,
not another Create. Nothing retries automatically. A successful focused
create opens the exact returned root tab; with focus off, only an explicit
Open navigates there. Runtime acceptance is recorded per candidate rather
than inferred from compilation or these decisions.

## Slash commands from Chat

A `/command` from the composer is not a message. OMP's public extension API
has no call that runs one (`sendUserMessage` skips command handling, and a
built-in exists only in the TUI's submit path), so the hook's `run_command`
op puts the line into OMP's composer and presses Enter, which is what typing
it does. OMP's `input` event proves it was taken, and the op answers then.
Chat settles the send on that answer, never on a user entry in the history,
and a session-changing command (`/new`, `/resume`, `/fork`) leaves an empty
draft that follows the pane's new session, with no restart notice.

The op refuses what would not run as a command: an unknown name (it would
reach the model as text), a command that needs the terminal itself
(`omp_terminal_only` in the contract), a draft or dialog already in the
terminal, and, for a command that sends a prompt, a working agent; an
extension command runs at any time. Pi has no composer to press: its
extension commands run through `sendUserMessage` with command expansion and
the rest is `unsupported`. `unsupported`, from an older extension too, makes
Chat type the command into the pane, settled on the pane's receipt alone.

## Verified against

These were checked against OMP 18.18.3 in a test Herdr session:
- A two-line paste stays one draft.
- Paste plus Enter submits exactly once.
- The receipt answer arrives 40–60 ms after the input.

Chat was checked on an emulator against a test session:
- history;
- a blocked `ask` with its card;
- the call paired with its answer after answering in the terminal;
- live updates while following;
- one turn per message after reloads;
- loading older history to the start of a 1.4 MB file.

Gboard autocorrect and suggestion replacement were verified on the
emulator's Gboard only. Samsung's keyboard and voice input are not verified.

---

Herdline documentation. Copyright (c) 2026 erikfrish. Licensed under the
Apache License, Version 2.0.
