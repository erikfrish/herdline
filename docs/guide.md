# Herdline guide

The detailed reference behind the [README](../README.md): what each part of the app does, how Chat reaches each agent, hosts, keys and notifications. For what Herdline does not do, see [herdr-parity.md](herdr-parity.md); for the reasoning behind choices, [decisions.md](decisions.md).

## Herdr concepts in Herdline

- Search Settings by control name to open the matching row or page. The preview
  scrolls with the controls in a short window. Selecting a terminal scheme
  previews that scheme without changing the app's light or dark mode.
- Practise tab and title swipes in **Settings → Session & gestures → Gestures guide**.
  The practice session is local. The bottom input strip no longer switches tabs.
- On supported launchers, choose **Add shortcut** from a host or workspace
  menu. Confirm the pin in Android. A workspace that can no longer be matched
  opens the host instead. The launcher can display your chosen names.
- If a connection fails, check the suggested action or expand **Technical
  details**. Review remote output before copying it elsewhere. Verify changed
  SSH fingerprints independently before trusting them.

Your session is the home screen. On first launch choose **Add host** or **Import SSH config**. In the host editor, **Add key** generates or imports a key and selects it for this host. The import preview lists extra jump hosts and reused hosts. Import does not connect them. **Undo import** removes only the hosts just added.

Later launches return to the last session. If you explicitly disconnect, **Reconnect** brings it back; temporary link failures still retry automatically. Open the sidebar with the crook or swipe from just inside the left edge. On a wide screen you can pin it beside the session.

The actions in each menu depend on the host. Disconnect leaves programs running. Closing a Tern workspace stops the entire Tern session. T3 Code offers **Archive thread**, Orca offers **End session**, and OpenCode has no close action: deleting a conversation is not a way to dismiss it.

Search in Chat opens collapsed content containing a match. Long tool results open in the full-screen viewer. Hold a code block's header for actions on the entire block, or select a smaller fragment in the code itself. If a terminal upload completes after the destination has changed, choose **Copy path** to use the file without typing into another pane.

| Herdr concept | In Herdline |
| --- | --- |
| Host and session | Hosts are collapsible groups in the sidebar. **Manage hosts** lets you edit, reorder, duplicate, import and delete hosts. Each one names a Herdr session (`default` unless you use named sessions). Several hosts can stay attached at once. |
| Workspaces | The drawer lists each host's workspaces as collapsible groups in Herdr's order; **Jump** at its top finds agents and shells by host, workspace, branch, tab, program or directory. |
| Tabs | The drawer lists a workspace's tabs with a status glyph rolled up from their panes and the current one highlighted; each tab's ⋮ renames, closes or pins it, and **New tab** sits under each workspace. Split tabs show their panes when they hold the pane on screen or one that needs you. |
| Panes | Drawn as Herdr lays them out, with a chip per pane when a tab has several. Split, zoom and close act on Herdr's shared layout, so the desktop sees them too, and the controls say so. |
| Agents | **Needs you** leads the drawer, listing agents on every host that are asking, with the question when the host can say it. In **Compact**, the tab name comes first and the second line shows its context and status. The small colored dot identifies the workspace or tab. |

### Terminal

Herdr sends rendered cell grids, which Herdline draws through
[libghostty-vt](https://github.com/ghostty-org/ghostty): grapheme clusters,
wide characters, colours and the cursor come from Ghostty.

- The soft keyboard types straight into the pane; CJK input methods compose in
  place. Two compact key rows add Esc, Tab, latching Ctrl and Alt, arrows,
  Enter, Backspace and shell symbols. Terminal has no Chat field; the keyboard
  types directly into the agent, including its autocomplete navigation.
- Drag or fling to scroll. Starting a one-finger vertical scroll hides the
  soft keyboard; tap the terminal to open it again. Pinch zoom and selection
  do not dismiss it. Pinch to change the font size, long-press to select and copy.
- Closing a pane, tab or workspace asks first, because Herdr ends the programs
  in it.

### Composer

A text field in **Chat mode** for dictation, autocorrect and multiline editing.
Terminal uses the agent's own editor instead. Nothing leaves the phone while
you write a Chat draft.

- The mode you last tapped, **Chat** or **Terminal**, is remembered per host
  and session across navigation, reconnects and restarts; a pane you set
  yourself keeps its own mode while the same program runs in it. Where Chat
  can't read the agent, the pane shows Terminal and the remembered mode is
  left as it is.
- Opening the same host session returns to its last selected tab and pane if
  they still exist in the same daemon run. Retry keeps the last Chat and draft
  visible while the new connection is checked. Retry does not reopen the
  keyboard, restore Fit, or send the draft.
- Each draft belongs to one pane and is kept per host, session and pane,
  across navigation, reconnects and restarts. The composer names its
  destination; a draft for another pane says so and offers **Move here**.
  A herdr-core draft follows a new link only after the host proves it is
  the same daemon run and agent process; reconnect never sends the draft.
- **Insert without Enter** pastes the text into the pane as one bracketed
  paste; you press Enter yourself.
- **Send** uses the supported live agent interface, or a validated empty editor
  in the same running pane. It never launches or resumes another agent, and
  refuses approvals, a remote draft or an unverifiable destination.
- In Chat, a compatible optional `herdline-ingress` endpoint sends directly
  into the same OMP, including steering while Working, without Fit or Enter.
  Only an absent endpoint allows automatic terminal fallback. On stock OMP
  with an Unsupported companion, **Use checked pane input** explicitly
  selects the existing native-guarded pane route for this connection and
  exact instance. It is not selected after a failed or uncertain send.
  Reconnect or session replacement resets the choice. Queue management and
  remote questionnaires still require the upstream control API.
- On herdr-core, **Fit to this phone** in Chat sizes the pane to the visible
  history area, not the composer or keyboard. Leaving that pane, switching
  to Terminal or putting the app in the background releases the Chat fit;
  returning to Chat does not take it again.
  While a fitted OMP pane works on the checked terminal route, the composer
  keeps its notice space when Insert or Steer availability changes, so those
  checks do not resize the pane.
- A failed or unconfirmed send preserves its draft and is never resent
  automatically. Check asks for its status; Unlock is an explicit user action.

### Attachments

Images and files can be attached to a draft for an OMP agent. After you agree
once per host, each file is copied over the same SSH connection into a folder
on that host readable only by your user, and checked on arrival. Copies older
than 7 days are removed the next time you attach. Images up to 20 MiB and
files up to 64 MiB. When a draft can't take files, the + menu says why. A
file uploaded for another pane must be uploaded again before it can be sent.

### Chat

**Chat** shows existing agent conversations: Markdown, tool calls, recorded
images and status. OMP, Pi, Claude Code, Codex and OpenCode have their own
readers and input routes. Kimi Code, Kilo, Grok, GitHub Copilot CLI, Qwen
legacy journals, Hermes (also when started through OMH's TUI, on Herdr) and
Mastra Code add read-only history, with differing version and integration
requirements. Reading history alone is not full
harness support.

- Chat keeps the conversation chosen on the phone when desktop focus changes.
  Explicit tab, pane and workspace choices also focus that destination on Herdr,
  so navigation does not require a second **Show** tap before pane input works.
  Incoming notifications can still be read without moving host focus.
- A visible tab strip provides previous/next buttons and direct tab selection
  in portrait too. Swipe left/right in Chat, Terminal or on the title to change
  tabs; vertical scrolling, text selection and terminal pinch retain their actions.
- Transcript reading uses the exact session reference Herdr reports for the
  pane, within the reader's confined session root or bounded read-only store.
- OMP sends through its compatible ingress endpoint; Pi/Claude use a validated
  host editor, and Codex/OpenCode use their existing local control APIs. Only
  OMP exposes the live question/queue/withdrawal interface.
- Newest messages load first. When tool calls fill the first page, Chat reads
  back to the latest question. During a run it also looks for the last written
  reply. **Load older messages** brings back earlier ones, keeping your place.
- In portrait Chat, the empty field shares a row with its actions unless there
  are model controls or a notice. Typing puts actions below the text. Attached
  files appear above it inside the same field.
- While scrolling a longer chat, drag the right-hand map to preview a question.
  Release to jump. **Return** goes back to where you started searching or
  dragging the map. The down arrow goes to the latest message instead; its
  count is completed replies, not individual tool calls.
- Select part of a reply and choose **Quote** to append it to your draft without
  sending. Swipe between images across messages, pinch or double-tap to zoom
  and drag to pan. Near the oldest image the viewer looks further back.
- Open **⋮ → Attachments** in Chat to browse images, files and links from
  loaded messages. File previews show recorded tool output or the uploaded
  path, not a new download from the host. Use **Load older messages** for more.
- Hold a table cell to copy a value, row or table, or open the table full screen.
  Long code and diff blocks also have a full-screen view.
- **Run** on an `sh`, `bash` or `zsh` block runs it in the agent's folder and shows
  its output under the block, in the command's colours. Commands that delete or
  overwrite ask first. When `sudo` asks for a password, or a command for a yes or
  no, a window asks you; a password goes only to that command and is not saved.
  **Reply** types a line into any other waiting command. The command ends if the
  connection does.
- Share text, a URL or up to 10 images to Herdline from Android, or select text
  in Chat or Terminal. Pick a running agent, or **New chat** to start one, and
  review the draft before sending. Images are offered only to agents that take
  files. In Terminal, **Share** opens Android's system chooser.
  The table menu transfers the table as Markdown. In a full-screen code, diff
  or table viewer, hold **Copy** to choose an agent for the whole block;
  tapping still copies as before.
- With the compatible endpoint, Chat renders open HTML forms and submits only
  the user's explicit answer to the exact dialog. Nested host dialogs are hidden
  while their parent is open; non-submittable dialogs have no Submit action.
  Without the endpoint, questions remain read-only and are answered in Terminal.
- Pending steering entries come from OMP's live queue, not transcript labels.
  Withdraw removes an entry only while OMP still reports it queued.
- OMP task calls show their actual subagents and exact-id completion records.
  Live stages require the updated host extension: copy both
  `host/omp/herdline-ingress.ts` and `host/omp/live-subagents.ts` into the same
  extension folder, then reload your OMP explicitly. Without live events,
  persisted child snapshots still show; progress is never invented.
- Completed work can be folded into a summary with tool and thought counts;
  a duration appears only when transcript timestamps support it. Tool heads
  are quiet rows with one frame around their output. Prose, code and user
  bubbles use the updated spacing; dense Chat keeps its compact line height.
- Verification and limitations are recorded per version in the release notes;
  a build or phone installation alone is not full QA acceptance.

### herdr-app / herdr-core

Choose **herdr-core (herdr-app)** when adding the SSH host, and set its hc
session (normally `default`). The desktop app and phone share the core's
spaces, tabs and terminals, but keep their own focus and zoom. Desktop
JavaScript mod panels are not terminals and cannot be rendered on the phone,
with one exception: an **omp-native** panel (OMP drawn natively on the
desktop) opens in Chat on the phone, which reads and sends to its OMP. It
has no Terminal view there.
The visible **Terminal** takes input and uses the phone's terminal size
automatically. Switching away from that pane, opening Chat, or leaving the
app's foreground releases control. There is no interactive-mode switch.

Choose **omp** when creating a tab: where the omp-native mod is installed it is
the native panel above, and **omp (terminal)** is OMP with Chat in a terminal
pane; elsewhere **omp** is OMP with Chat. For OMP with Chat Herdline stages its bundled
Chat extensions under `~/.herdline-chat` on the SSH host and loads them into
the new OMP process. This requires Python 3 on the host and does not edit
global OMP configuration or reload an already-running agent. Custom
herdr-core templates keep their own commands. Direct Send and image delivery
require an OMP build with compatible ingress APIs and `socat` on the host.
When the direct route is unavailable, Herdline keeps an image draft instead
of sending only its caption through the terminal.

The identity hook publishes the active OMP session file and process ID, and
updates or clears them when the session changes. Herdline checks both the
foreground process and the session file before using them. An OMP already
running without these extensions stays Terminal-only: Chat cannot read it, and
Herdline does not restart it or load extensions into it. Such a pane opens in
Terminal with no card and keeps your remembered mode for when Chat can read
it. Tapping **Chat** there shows a compact hint with the reason and one way
forward for OMP: **Install Chat into OMP on this computer** when the host says
the integration is missing or outdated, the restart step once it is installed,
and otherwise **New tab**, which opens the New tab form on **OMP with Chat** and
starts a new OMP session without resuming or changing the running one. This
setup is for OMP, not Pi.

To use Chat with an OMP you start yourself on the computer, in a herdr-core
pane, install the integration into OMP once: tap **Install Chat into OMP on
this computer** in that hint. Herdline then writes one private folder,
`~/.omp/agent/extensions/herdline-chat/` (0700, files 0600), which OMP's own
extension discovery loads at start. No OMP configuration file is changed and a
running OMP is not changed: restart OMP on the computer, or in that pane type
`/exit` and run the `omp --resume` command OMP prints, to keep the same
session. Only the default agent folder is supported: with `PI_CODING_AGENT_DIR`
or `PI_CONFIG_DIR` set the install is refused, and an OMP profile does not load it. A
folder of that name Herdline did not write, or whose files were changed since,
is never overwritten or removed. When the app's own copy is newer, the hint
offers the install again. With both the installed copy and an **OMP with Chat**
launch, OMP runs one copy of each extension. To uninstall, from a checkout on
the computer:

```sh
python3 host/py/herdr/omp_discovery.py uninstall
```

### Tern

Choose **Tern** when adding the SSH host (no session name is needed; Tern runs
one daemon per user, found as `tern` on the host). Sessions are shown as
workspaces, Tern tabs as tabs, blocks as panes, with split layout, exited
panes (labelled with their exit status) and a status per pane: `working` is
Tern's own, and for an OMP its title adds *blocked* (waiting for an approval or
a question) and a finished turn reads *done* until you look.

Terminal is live where the host's Tern daemon socket can be reached over the
SSH session (a stream-local forward, or a `python3` relay on hosts that forbid
forwarding): Herdline subscribes to the pane and draws its raw output as it
arrives, with keys, text, paste and the extra-keys row sent through the daemon's
own protocol and the phone's columns and rows made the pane's size (the pane's
old size is put back when you leave). Taps and the wheel reach programs that
read the mouse. Where the socket cannot be reached, Terminal is a snapshot
taken from `tern capture`, refreshed while it is on screen and in a quick
burst after each key, with input through `tern send`; a pane then keeps the
size Tern gave it: the command line cannot size a pane, so there is no Fit.
Which one a connection uses is logged (`tern transport: protocol` or `CLI`).
**New tab** asks for a program as on herdr-core (a shell, OMP with Chat, or any agent found on
the host); split, rename and close tab or pane, and kill session (Close
workspace) are Tern's own verbs. Focus and zoom stay private to the phone.

Chat for OMP panes uses the session file Tern reports for the pane, once it
exists, and OMP's own Herdline extension (see Chat above) for Send, Steer,
Stop and answers; start OMP with Chat from New tab, or install the extension
in OMP's discovery as for any host. Other agents open in Terminal.
An OMP that draws its UI natively as Tern surfaces (the default inside a Tern
pane; Herdline reads the variables OMP decides by, such as `PI_TUI_NATIVE`,
from the process's environment) has no terminal grid for the phone: like
herdr-core's omp-native panel it opens in Chat with no Terminal view. An OMP on
the classic screen (`PI_TUI_NATIVE=0`, or inside tmux) keeps both views. OMP
started from **New tab** is native, and **Restart** keeps each OMP on the screen
it had.

### Notifications

- While Herdline is open, Herdr's own "needs input" and "finished"
  notifications appear as a banner at the top of the screen. **Open** goes to
  the pane and focuses it on Herdr.
- In the background they become Android notifications, with separate
  channels for attention and completions.

### Reaching hosts

- **Jump hosts**, chained as `ssh -J a,b host` does. Every hop's host key is
  checked and trusted separately.
- **Keys and certificates**: a device key generated on the phone, more
  generated keys, and imported OpenSSH private keys (RSA, ECDSA, Ed25519).
  Private keys are stored encrypted with an AES-GCM key held by the Android
  Keystore. OpenSSH user certificates can be attached to a key.
- **Passwords** can be saved per host, encrypted the same way, and are used
  for keyboard-interactive too.
- **SSH config import**: `Host` aliases become hosts, with
  `HostName`/`User`/`Port`/`ServerAliveInterval` and `ProxyJump`. `Match` and
  `Include` are reported, not applied.
- **Known hosts** lists trusted fingerprints. A changed host key is refused.

- **Session & gestures › Composer menu** controls visibility and order in **+**.
  The arrow buttons move an entry up or down. Terminal extra keys have the same controls.
- Restoring **Terminal** includes the extra keys and Herdr config preference,
  but never deletes downloaded fonts. Use **Undo** to reverse a section reset.

### Appearance

Material 3 and Material You choices lead the app-theme picker and are explicitly
marked; other light/dark palettes and separate terminal schemes stay available.
Launcher icons are selectable pictures of the actual adaptive icons: Wood,
Ember, Signal, Pasture, Meadow, Dusk, Mono and Contrast. JetBrains Mono Nerd Font
Mono ships in the app; additional fonts download with pinned SHA-256 checks,
and TTF/OTF imports are supported.

## Signing in

On first launch Herdline generates an Ed25519 key on the device. Copy its
public key from **Settings › Security & hosts › Keys & certificates** into the
host's `~/.ssh/authorized_keys`, or sign it with your SSH CA and attach the
certificate. The first connection to each hop shows the host key's SHA-256
fingerprint. Compare it with `ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub`
on that host before trusting it.

Without a specifically selected identity, Herdline first tries the device key
and can ask for a password after that key is rejected. A saved password can be
reused for that implicit-identity host. Explicit key choices never downgrade
automatically; host-key verification is unchanged.

If Herdr is missing or too old, the session offers to install or update it
only on your tap. Jump hosts need only SSH with TCP forwarding allowed.


## App updates and Obtainium

Download the signed APK from Releases, or add the app to Obtainium below.
The app's own updater reads `updates/latest.json` from this repository and
checks the APK's size, SHA-256, package, version and signing certificate.
Neither updater installs silently; Android asks you to confirm the update.
Updates must use the same signing key. A self-built or debug-signed APK
cannot replace the published app without uninstalling it and losing app data.

In App updates, Cancel closes an in-flight connection rather than waiting for
its network timeout. A verified file waiting for permission to install is
kept across an app-process restart; reopening the page never starts an
installation by itself. Choose Open settings and return to continue. The
cached APK is checked again in full before every installer handoff.

### Obtainium (one-click add)

<p align="center">
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium%3A%2F%2Fapp%2F%257B%2522id%2522%253A%2522io.github.erikfrish.herdline%2522%252C%2522url%2522%253A%2522https%253A%252F%252Fgithub.com%252Ferikfrish%252Fherdline%2522%252C%2522author%2522%253A%2522erikfrish%2522%252C%2522name%2522%253A%2522Herdline%2522%252C%2522additionalSettings%2522%253A%2522%257B%255C%2522includePrereleases%255C%2522%253Atrue%257D%2522%257D">
    <img src="../branding/crook/badge_obtainium.png" alt="Get it on Obtainium" width="240">
  </a>
</p>

The button opens [Obtainium](https://obtainium.imranr.dev/) if installed.
Prereleases are enabled in the imported configuration; Obtainium shows it
for confirmation before adding the app.

Manual fallback: in Obtainium use **Add app** with the source URL
`https://github.com/erikfrish/herdline`, or import this config as-is
(`obtainium://app/<URL-encoded JSON>` per the
[Obtainium deep-link docs](https://wiki.obtainium.imranr.dev/deep_links/)):

```json
{"id":"io.github.erikfrish.herdline","url":"https://github.com/erikfrish/herdline","author":"erikfrish","name":"Herdline","additionalSettings":"{\"includePrereleases\":true}"}
```

