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

## Garmin watch app

`garmin/` is a Connect IQ app (Monkey C) for the Instinct 3 Solar 45mm: today's events and todos,
fed by the launcher (`helper/GarminBridge.kt`) through Garmin Connect. `garmin/build.sh` builds it
(SDK downloaded at build time; the watch's device files come from a public Docker image); the
release workflow attaches the `.prg` to the release, and the `.iq` store package when the secret
`GARMIN_KEY_BASE64` (the developer key) exists. It can't be built or run in the cloud session.
