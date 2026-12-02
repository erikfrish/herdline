# Notifications and the live update

How Herdline turns Herdr's own agent notifications into Android ones, and
what the live update of pinned agents does and does not claim. Code: the
`service/` package of the app's Kotlin sources under `app/src/main/java/`.

## Delivery path and its limit

Notifications exist only while Herdline holds an SSH link to the host: the
foreground `ConnectionService` keeps attached connections alive in the
background and forwards Herdr's semantic notifications. There is no push.
Once the link or the app process is gone, nothing arrives until the user
reconnects. Agent notifications are posted only while no Herdline activity is
showing.

## Channels

| Channel ID | Name | Importance | Source |
|---|---|---|---|
| `agent_attention` | Agent needs input | high | Herdr `NeedsAttention` notification |
| `agent_done` | Agent finished and other Herdr messages | default | every other Herdr notification (see gaps) |
| `connection_status` | Connection status | low | an attached link dropped while Herdline was in the background |
| `live_card` | Attached sessions and live card | low | the foreground notification: attachment, or the live update |

Older channel IDs `agents` and `connection` are deleted on start, so the
user's per-channel choices start fresh on the channels above.

There is no error channel, because nothing reports agent errors. Herdr has no
error notification kind (`NeedsAttention`, `Finished`, `UpdateInstalled`,
`Custom`). Request failures (`Connection.Event.Problem`) answer something the
user just did in the app, and the app shows them there.

## One notification per pane

Each agent notification is posted with tag `agent\n<node id>\n<pane id>`.
Its tap intent is `MainActivity.intent(context, nodeId, pane)` with that same
tag as `Intent.setIdentifier`. As a result:

- A notification for `w1:p1` on one host never replaces the one for `w1:p1`
  on another host.
- A newer notification never rewrites the pane an older one opens.

Herdr messages that name no pane share one slot per host. The lost-link
notice (`lost\n<node id>`) and the live update (`live`) have their own
identities. Agent notifications are grouped per host under a silent summary.

A pane's text is its Herdr path, "workspace › tab", plus the pane's title
when that says more than the tab's name. Herdr's own body numbers tabs, so
two agents with the same task read the same in it.

Herdr follows a pane's semantic notification with a plain `Notify` that names
no pane, about a second later. A pane-less notification within 5 s of a pane
notification of the same host is treated as that echo (`HerdrEcho`): dropped
if it comes second, withdrawn if it came first. A pane-less one with no pane
notification near it, such as an agent's own terminal notification from the
pane Herdr has focused, still shows and opens the session.

Echo matching observes received semantic notifications before user switches
choose whether to display them. Turning Needs input off must therefore not
let its plain copy through the Finished switch. The session banner uses the
same received-event observation; reverse-order copies are withdrawn there
as well. Independent pane-less notifications outside the matching window
and notifications from another host remain unaffected.

## Alert policy

- A new Needs input or Done for a pane alerts on its channel.
- The same state again, while its notification still shows, updates it
  silently.
- The same state again after the user swiped the notification away, tapped
  it, or the app called `AgentNotifications.clear`, is not re-posted.
- The same state alerts again only after Herdline saw the pane leave it in
  Herdr's view, for example a new turn started.
- A different state (Needs input, then Done) alerts even while the earlier
  one shows.

## Resolution and dismissal

- When the pane's status in Herdr's view changes away from what a
  notification announced, that notification is withdrawn: the question was
  answered or a new turn began, perhaps on the desktop. Only a change counts,
  so a view that has not yet caught up with the event withdraws nothing.
- `AgentNotifications.clear(context, nodeId, pane)` withdraws the pane's
  notification when the user views that pane in the app.
- A host's group summary goes away with its last agent notification.

## Stale and disconnect

When the link to a host drops, or the user detaches it, the agent
notifications still showing for that host are re-posted silently. Their
subtext then reads "Not connected · as of ‹time›", the last time the link
was known up. They stay because they record something that happened and
open the right pane on tap. They do not claim to be current. When the link
comes back, the marking is removed, and the next view withdraws whatever was
resolved meanwhile.

A pinned agent whose link is lost is shown as Not connected, with no time,
and is not offered for promotion.

## Live update

The live update *is* the foreground notification of `ConnectionService`:
one item, never a second status card (`service/LiveFields.kt` maps state to
fields; `ConnectionService.build` posts them).

- **Pinned only.** The user pins an agent pane with "Pin live update", from
  its ⋮ in the switcher or the session menu. Each pin opens a sheet with the
  four lock levels, a preview of the locked card and a disclosure; nothing is
  saved until Pin. The sheet preselects the live level chosen before, else
  the notification lock detail the user ever saved (Hidden included), else
  State only, marked "Suggested".
  Agents also exposes the same pin as a separate 48 dp action on each row,
  with a visible Live mark. Pin opens the same privacy sheet; Cancel saves
  nothing. Unpin is immediate. Neither action opens a session or moves its
  desktop focus, and pins survive navigation and app restarts.
- **States.** Shown only while a pinned agent is Working (promoted) or just
  finished. Done is shown once with the run's length as an ordinary,
  unpromoted card (a past activity is not a Live Update), then hidden after 10 s
  without deleting the pin; the next Working episode is live again. Blocked hands off: one
  attention notification is posted per Blocked episode, on the same slot
  and alert policy as Herdr's own, so the two never alert twice. Idle or
  Unknown shows nothing but keeps the pin. A lost link demotes at once.
- **Glyphs.** The small icon is a mask, so only its shape carries the state:
  `ic_live` (Hidden), `ic_working`, `ic_needs_input`, `ic_done`,
  `ic_disconnected`.
- **Times.** Herdr reports no status start time; Herdline records it when it
  sees the status change. A status first seen on attach, or after the link
  dropped, has no time and none is shown, never "0 min". While Working with
  a known start, `when` is a chronometer; a Done run shows "N min total"
  only when Herdline saw it start and end.
- **Style.** Standard `BigTextStyle`, with at most five projected pinned rows
  and a remaining count. No custom RemoteViews, duplicate large logo, fake
  progress or percentage; the pinned card requests promotion explicitly.
- **Actions.** Tap opens the top row's pane. Unpin unpins every row shown,
  including Done. The Attached content keeps Disconnect.
- **Unpin, swipe and the service.** Swipe-dismiss (Android 14+) unpins the
  shown rows like Unpin. The notification is never cancelled while a host is
  attached: it is updated in place to the unpromoted Attached content, and
  promotion returns only after a new pin. A swiped notification is not
  raised again; Android may keep it out of the shade until its next update.

### All-agent status dashboard

With Settings › Notifications › Agent counts in the Now Bar on (the
default), the foreground notification is always the dashboard: working,
need input and idle counts across every connected session, promoted as a
live update the whole time it is current, idle included, so the Now Bar
always holds it. It never contains names, paths, tasks or messages, so the
lock screen and the Now Bar show the same counts. There is no separate
switch or Hide action: a swipe takes it down until the next change raises
it again. Pins no longer change this notification; a pinned agent turning
Blocked still hands off to one attention notification. With the setting
off the notification is the quiet Attached content.

Working, Need input (Blocked), and Idle are counted from live views of all
connected sessions, once per daemon boot and pane. Done and Unknown are
reported separately, never counted as Idle. Disconnected or not-yet-read
sessions contribute no agents; a mandatory Partial agent status title and
Partial chip identify an incomplete total, with the unavailable session count
first in the subtext. With no available session the card states that status
is unavailable and is not promoted.

Dashboard status bursts are coalesced into at most one update per second,
with the latest snapshot posted after one second of package-wide notification
quiet (agent, group and lost-link cards included). Android can silently shed
faster updates; a discarded final update must not leave an old total
indefinitely. This finite quiet window is event-driven, not periodic polling
or a retry loop. Mode, lock/privacy and connection-loss transitions post
immediately and also schedule one trailing CURRENT-state post after quiet.
This includes leaving the dashboard: the trailing post uses the current
pinned/Attached privacy projection, never a queued copy of the old counts.

Android 17 uses three native MetricStyle values with Info, Caution and Safe
semantics. Earlier versions show the same counts as standard notification
text. Labels accompany every value; color is supplementary. Samsung owns
the capsule layout, colors and transition animations. Herdline does not
pump animation frames, invent progress percentages or use custom RemoteViews.

On SM-S928U1 / One UI 9 / Android 17, signed build 10135 showed all three
live counters in the real expanded Now Bar on both lock screen and AOD.
Android and Samsung both reported promotion. Samsung still drew the values
in its normal text color rather than the supplied per-metric semantic colors;
the working-state blue card accent was visible while awake. Values changed
with live agent state. Arbitrary per-number colors and custom animations are
not exposed by this template, and AOD may render monochrome.


## Promotion reporting

Herdline asks for promotion (`setRequestPromotedOngoing`) only while a pinned
agent is Working; a just-finished Done card stays ordinary. The OS, the OEM and the user decide
whether it is shown as a Live Update or on the Now Bar. Settings ›
Notifications › "Live Update status" reports, re-read whenever Settings
resumes:

| State | Meaning |
|---|---|
| off | live updates setting off |
| no card | no pinned agent is working or just finished |
| stale | link down; promotion not requested |
| finished | the brief Done card; promotion not requested |
| ordinary, unsupported | Android before 16 (API 36) |
| ordinary, not allowed | `NotificationManager.canPostPromotedNotifications()` is false |
| ordinary, not qualifying | the posted card fails `Notification.hasPromotableCharacteristics()` |
| requested | allowed and qualifying; the system has not set `FLAG_PROMOTED_ONGOING` |
| promoted | the posted card carries `FLAG_PROMOTED_ONGOING` |

`promoted` proves Android promotion only, not the Samsung Now Bar location.
The bottom lock-screen capsule must be observed on the Samsung itself; an
ordinary Attached notification or an emulator card is not equivalent.
Reporting starts at Android 16 (API 36.0): `canPostPromotedNotifications`,
`hasPromotableCharacteristics` and `FLAG_PROMOTED_ONGOING` are all API 36.
The request is `NotificationCompat.Builder.setRequestPromotedOngoing`
(androidx.core 1.19.1), which only sets the `android.requestPromotedOngoing`
extra, so it is the same request on 36.0; the framework's own
`Notification.Builder.setRequestPromotedOngoing` setter is 36.1 and is not
called.
See [Android Live Updates](https://developer.android.com/develop/ui/views/notifications/live-update).

"Open Android settings" is always offered beside the status, so it is the
route when the permission is off. It opens the app's promotion page on
Android 16 (`ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS`) and the app's
notification settings before that. The Live Updates guide names this action
`ACTION_MANAGE_APP_PROMOTED_NOTIFICATIONS`; the SDK (android-37 `android.jar`)
and AOSP `Settings.java` define only
`ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS`
(`android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS`).

## Lock-screen privacy

Default: Hidden. Agent, done, connection and Attached notifications use the
notification lock detail (Hidden, Names, Full). The live update uses its
own level, chosen in the pin sheet and stored apart (`live_lock_detail`);
until a first Pin it follows the notification lock detail unchanged. No
default, reset or migration writes it, and pinning never changes the
notification lock detail.

| Mode | Agent notification on a locked screen | Live update on a locked screen |
|---|---|---|
| Hidden | "An agent needs you" / "An agent finished"; summary "Agent notifications" | `ic_live`, the app name, "Unlock for details": no state, time, count or name |
| State only | live update only | state plus an observed header chronometer; no names or counts |
| Names | agent name and state, host | agent names/states and original multiple-live-agent title count; no times |
| Full | everything, including Herdr's title and message | selected real fields; never task titles, prompts or commands |

The live/attached selection is capped in both main and public content, even
while unlocked; previews use that same projection. Agent alerts retain their
existing independent redaction and may show task titles only at Full detail.

Herdr's notification title and body, which may quote the task, prompt or
answer, appear only in Full.

Android uses a notification's public version only when it redacts. With
Android set to show all notification content, the public version would
never be used, so while the device is locked Herdline posts the content the
mode permits as the notification itself. The full content is re-posted
silently on unlock, and redacted on the lock edge for notifications already
showing. A new notification while locked still alerts.

## App icon on notifications

Every notification carries one app identity: the installed application icon,
a fixed neutral Mono (`<application android:icon/roundIcon>` =
`@mipmap/ic_launcher_mono`), whatever launcher variant is selected. Android
and phone makers draw it from the installed package, in place of or beside
the small icon (AOSP SystemUI app-icon rows, Samsung "Show app icon in
notifications"), and no launcher alias changes it. Herdline adds no large icon
or custom artwork to attached, lost, agent, summary or pinned live
notifications or their public versions. The required small state icons stay
monochrome masks: `ic_notification`, `ic_needs_input` and the live glyphs.
A variant change therefore re-posts no notification. The selected variant
reaches the launcher, Recents and the in-app logo only, and the icon picker
says so.

## Configurable live notification content

Settings › Notifications › Live notification content selects and orders six
real fields: state, agent, tab, host, elapsed and agent counts. All except
host are selected by default. Unavailable values are absent; no prompt or
task title is included. The connection card drops its old boilerplate body.

The privacy cap applies to the main card and public version alike, even
unlocked: Hidden keeps app + unlock only; State only permits state and an
observed elapsed clock; Names permits agent and state, plus the original
title count of more than one Working/Blocked agent; Full permits all fields.
Names deliberately omits clocks. Capped Settings controls stay visible but
disabled. Selection and reset never change saved privacy or live-pin level.

The Settings preview uses the exact service snapshot and the same projection;
only with no current card does it show a labelled generic sample. Clock time
uses a real chronometer, not per-second notification reposts. Stale cards stop
it: Hidden says nothing, Names says Not live / last known, State only and Full
show a static last-seen time. Promotion details report requested, allowed,
eligible and actually promoted separately; none proves Samsung Now Bar
placement. Stock Samsung proof remains open until the actual capsule is seen.


## Language changes

Changing the app language re-renders existing notification text and action
labels without reconnecting or restarting the service. Android 13+ delivers
per-app locale changes through configuration callbacks; earlier versions use
the saved language preference and an in-process change signal. System locale
changes also refresh the text. Below Android 13, notification resources come
from a context resolved for the current preference or current system locales,
not a service context frozen when the connection began.

The application owns channel names and retained agent notes with their group
summaries, including when no service is running. The service refreshes its live,
Attached and lost-link cards. Reposts stay silent and preserve privacy caps,
notification identities, tap targets and promotion rules.

State text and chip text remain optional selected fields. With State deselected
at State only privacy, a Working card can correctly show the app name and an
empty chip while its elapsed clock and promotion request remain active. A
Working → Done → Working check must record the selected fields as well as the
agent status; that appearance alone does not prove a stale state.

## Known gaps

- The native layer maps every Herdr notification kind other than
  `NeedsAttention` (`Finished`, `UpdateInstalled`, `Custom`, plain `Notify`)
  to "not attention". All of them reach `agent_done`, labelled to say so.
  Splitting them needs the kind in the native event (`native/src/session.rs`).
- Elapsed time exists only for status changes Herdline saw while attached.
- Stock Samsung verification on SM-S928U1 / One UI 8.5 / Android 36.1:
  a pinned Working card carried `FLAG_PROMOTED_ONGOING` with
  `enable_notification_nowbar_test=0`, but the lock screen showed no Herdline
  Now Bar capsule and Samsung's ongoing-activity lists were empty. Android
  promotion is not a Samsung placement claim. Check Samsung's normal
  Lock screen and AOD › Now bar › Live notifications settings; no test flag
  or undocumented Samsung payload is used.
- On SM-S928U1 / One UI 9 / Android 17, build 10133 again received Android
  promotion but had no Samsung capsule with the stock test flag at `0`.
  During an explicitly approved temporary diagnostic, setting
  `enable_notification_nowbar_test=1` admitted the same card: Samsung's
  controller reported `promoted=true`, and the actual locked/AOD surface
  showed Working without agent names or chat content at State only privacy.
  The flag was restored to its original `0` and verified. This is conditional
  device evidence, not stock-setting support or an app-side workaround;
  Herdline does not change that global setting.
- The promotion state in Settings is read when Settings resumes, not live.

---

Herdline documentation. Copyright (c) 2026 erikfrish. Licensed under the
Apache License, Version 2.0.
