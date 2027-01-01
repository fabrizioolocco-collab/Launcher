# MinimaLauncher

Android launcher (Kotlin). Development happens on the branch given in the session
instructions; commit and push there.

## Release (Obtainium)

The user installs the app via Obtainium from the GitHub releases of this repository.
When asked for a new version (e.g. "fai la 0.75", "pubblica su Obtainium"), after
pushing the commits:

1. Find the latest tag: `git ls-remote --tags origin` (tags are `vX.Y`, versionCode = X*1000+Y).
2. Pushing a tag from the cloud session is refused by the git proxy, so trigger the
   workflow instead: GitHub Actions `release.yml` with `workflow_dispatch`, input
   `version` = the new `X.Y`, ref = the current branch. The workflow creates the tag,
   builds the signed APK and publishes the GitHub release `MinimaLauncher vX.Y`.
3. Wait until the release exists (check the release by tag), then give the user the
   release link. The release build also doubles as the compile check: the Gradle build
   cannot run in the cloud session because Maven/Google repositories are blocked.

After every change pushed for the user, publish a new version right away (next X.Y, e.g. 0.92 -> 0.93)
without waiting to be asked: the user installs every change from Obtainium.

## Home layout

`fragment_home.xml` exists twice, in `layout/` and `layout-land/`: a view added to one goes in the other too,
or its binding becomes nullable and the build fails. `ui/ClaudeButtons.kt` is the capsule next to the search
bar (Claude to talk / to write): it uses the shortcuts published by the Claude app, whose voice one is not documented.

## What Android offers from this app

In "Open with", "Share" and similar dialogs Android draws the icon of the whole application, never the one of the
activity or alias (checked in AOSP's `ResolverListAdapter`): the only way to be less in the way there is fewer intent
filters. The user finds these dialogs confusing: don't add an exported filter without asking, never `VIEW` on `*/*`.
Own icons still count in the app list and, set on the activity itself, in the recent apps.

## Look of the internal apps

Approved by the user: every internal app is "a room of the same house". Bar from `UiKit.appBar` in this order: back,
title, search, "+", three dots (only those needed). Ground from the theme (`AppTheme` follows the look; `ViewerTheme`,
black, only for full-screen video, photos and PDF). Tabs and filters: `UiKit.chip`. Lists: rows with thin lines in a
`UiKit.cardBackground(16)`. Text 18 / 16 / 13. One accent (`UiKit.accent`) for what is active, red only for deleting
and warnings. App icons: `ic_*_launcher`, one dark ground and the line drawing in the app's colour.
Long lists, or with titles among the rows: `UiKit.groups` (a decoration that draws the boxes). Scanner, Bussola and
Meteo keep `ViewerTheme` without a background of their own: the look's ground with a look on, black without (their
drawings are not readable over a wallpaper). Done in all of them.

### The "Rugged" look

`Skin.Kind.RUGGED`, full (the default) or light (`Prefs.skinLight`: no screws, no display), in six colours (`Skin.Material`: palette there, theme
overlay `SkinRugged*` in `styles.xml`, change both). Drawn by `helper/RuggedDrawable.kt`: KEY (goes down when pressed,
with a tick), WELL (fields, dock tray), PLATE (cards, lists, dialogs with screws), GLASS (a display let into a plate: ink `Skin.lcdInk`,
chosen colours through `Skin.onLcd`; light or backlit, `Prefs.skinLcdNight`), SCREEN (the same with a frame). The calendar
widget is an instrument: displays for clock, weather hours, agenda and player titles, keys for its buttons and todo ticks. Rule: what sticks out can be pressed, what is dug in is read or
filled in. New buttons: `UiKit.key`; fields: `UiKit.well`; boxes: `UiKit.cardBackground` / `border`. `Skin.cut` =
cut corners and stencil type (rugged too), `Skin.military` = capitals, military dates, countdowns (not rugged).

## Touch

`helper/TouchGuard.kt` sits in front of every window (activities through `LauncherApp`, dialogs through `baseDialog`) and
decides what counts as a touch, by `Prefs.touchGuard` (soft / normal / strict, Settings > "Tocco e vibrazione"): touches
that begin on the screen's edge wait until they move, a finger that slides or stays down too long un-presses what is
under it, touches right after a launch or a resume are dropped. It also gives the tick for taps: other vibrations go
through `Haptics` (same file; off with `Prefs.haptics`), never `performHapticFeedback` directly. `Motion.spring` is the
one way of settling for what follows the finger. `ui/UndoBar` after a removal that asks nothing.

## Garmin watch app

`garmin/` is a Connect IQ app (Monkey C) for the Instinct 3 Solar 45mm: today's events and todos,
fed by the launcher (`helper/GarminBridge.kt`) through Garmin Connect. `garmin/build.sh` builds it
(SDK downloaded at build time; the watch's device files come from a public Docker image); the
release workflow attaches the `.prg` to the release, and the `.iq` store package when the secret
`GARMIN_KEY_BASE64` (the developer key) exists. It can't be built or run in the cloud session.

## YouTube streaming (Tube)

`ui/youtube/YouTubeApi.kt` asks YouTube's own `youtubei/v1/player` endpoint for a video's streams,
one client after another, without an account. Only clients whose stream URLs come ready (no
YouTube JS player to run for signatures) and need no PO token can play: the others answer the
player request but their streams then fail with HTTP 403 (the player shows e.g. `ANDROID_VR/0 HTTP 403`).

- The client list is not hard-coded any more: once a day, and at once when no client gives streams
  (at most every 10 min), the app reads yt-dlp's `yt_dlp/extractor/youtube/_base.py` from
  raw.githubusercontent.com (`INNERTUBE_CLIENTS`), keeps the clients with `REQUIRE_JS_PLAYER: False`,
  no `REQUIRE_AUTH` and no `INNERTUBE_HOST`, puts first those whose HTTPS GVS PO token policy is
  not `required=True`, and stores the file as `files/yt_clients.txt`. The `builtIn` list in the code
  is the fallback, tried after them.
- As of Dec 2026 the working clients are VISIONOS and IOS_PRODUCER (H.264 + AAC only); ANDROID_VR,
  ANDROID and IOS get 403 on their streams. yt-dlp's `_DEFAULT_JSLESS_CLIENTS` in `_video.py` says
  which client yt-dlp itself relies on without JS.
- If playback breaks again: compare with yt-dlp's current `_base.py`/`_video.py` (clients, versions,
  user agents, PO token policies) and update `builtIn`; if yt-dlp's own parsing format changed,
  fix `parseClients`. If no JS-less client without a PO token is left, the app would need to run
  YouTube's player JS or produce PO tokens, a much larger change.

## ToDo shared with Claude (MCP server)

`server/` is the user's personal MCP server (Node, no dependencies, one JSON file on a volume), deployed by
Railway from the default branch with root directory `/server`: a push that changes it redeploys it. It can be
tested here: `cd server && npm test`. The repository is public: the password lives only in Railway's `PASSWORD`.

The phone owns the todos. `helper/TodoSync.kt` POSTs all of them to `/sync` (when home opens, 3 s after a
change, every 15 min) and takes Claude's changes as numbered operations (create, update, complete, delete)
that it applies through `TodoStore`; `ack` + `epoch` tell the server which ones are done. The server shows
Claude the last todos received with the waiting operations on top. The short field names (`t`, `d`, `h`, `a`,
`r`...) are those of `Todo.toJson`: change them on both sides together.
