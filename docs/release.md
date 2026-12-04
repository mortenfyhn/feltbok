# Releasing Feltbok

Releases are **signed APKs published as GitHub releases**, cut locally with `./release.sh` (or `just release`).
The release page is the share-with-birders landing spot: each one prepends the get-started
steps from `release-notes-install.md` via `gh release create --notes-file`, and those steps
link to the one screenshot walkthrough in [install.md](install.md). The README points users at
the latest release for install — so install info lives in exactly those two files, never duplicated.
The bundled APK ships **public localities only** - the maintainer's own customs
(`my-localities.csv`) are gitignored and pushed to the dev phone separately.

## Cut a release

Usually refresh the public localities first. The app only learns about new ones live, in the area
you look at on the map (#173), so name search and unvisited areas rely on the bundled list. It's a
suggestion, not a gate: skip it for a quick fix release.

```sh
just harvest            # a few hours; resumable, so Ctrl-C and rerun is fine
just build-localities   # rewrites app/src/main/assets/localities.csv
```

Commit the new `localities.csv` before soaking, so the soak covers it, and mention it in the
changelog the way v1.2 did ("Oppdaterte allmenne lokaliteter (249 nye)").

Soak the build first and walk the [pre-release checklist](pre-release-checklist.md) — the
interaction paths (map tap-gating especially) that the automated suites can't cover.

First draft the version's entry in `CHANGELOG.md` (terse, user-facing highlights only). Then:

```sh
./release.sh v0.8       # --help lists the steps
```

The script runs its cheap checks first (clean tree, master's tip, tag free, keystore), so anything
missing costs a second rather than a full instrumented test run. It then **opens the notes in
git's editor** (`git var GIT_EDITOR`: `core.editor`, then `$VISUAL`, then `$EDITOR`), one file at a
time, and carries on when you close it, so the editor must wait (`subl -w`, not `subl`). If the
editor fails to start, the script pauses until you hit enter. The `## Neste utgivelse` section stays a hand edit
(rewriting it into shippable notes is a real part of cutting a release); the script only adds the
`## v0.8` heading above its bullets.

Next come the gates: the R8 smoke tests (`just itest`), the upgrade test (`just upgrade-test`,
about 7 minutes) and the seed->export check. The script sets the export check up for you on
request: `just install`, `just seed`, `just run`, so the dev app is loaded with the sample batch
and you only export by hand (see the pre-release checklist). All are skippable, but only by typing
`skip`.

After that it commits (version bump + changelog), tags `v0.8`, and builds the signed APK
(`feltbok-v0.8.apk`) and the Play AAB (`app/build/outputs/bundle/release/app-release.aab`). All of
that is local. The script prints the AAB's path at the end; upload it in Play Console by hand.

**Pushing is its own prompt at the end.** Answer anything but `yes` and the tag stays local, the
APK is kept for sideloading, and the script prints the two commands that undo it (`git tag -d` +
a *mixed* `git reset HEAD~1`, so your hand-written changelog survives in the working tree). That
makes the whole script safe to rehearse: Ctrl-C at the "build + tag" pause touches nothing at all,
and stopping at the push prompt costs one `git reset`. On `yes` it pushes and runs
`gh release create` with notes assembled from the install steps + the changelog entry. No manual
GitHub edit afterwards.

After the release, keep the files it writes as test data, so later versions are tested against
them: write the same data with the release's own save code into `shared/src/jvmTest/resources/v<version>/`
and add the version to `UpdateTest`'s list, as v1.5 is.

## iOS (TestFlight)

The iOS app (#115) goes to testers through TestFlight, with the paid Apple Developer Program team.
One-time setup in the web UI: register the bundle id `io.github.mortenfyhn.feltbok` and create the
app's record in App Store Connect, with `PRIVACY.md` on GitHub as the privacy policy URL and "no
data collected" in the privacy questionnaire. Then, from a Mac with that team signed in to Xcode 26:

```sh
TEAM=<team id> iosApp/upload-testflight.sh
```

It archives a signed Release build and uploads it; Apple's processing takes 10-30 minutes before
the build appears in TestFlight. The version is the Android `versionName` and the build number the
commit count, so nothing needs bumping by hand. Internal testers (up to 100, added in App Store
Connect) get builds without review; external ones (by email or a public link) need a light beta
review the first time. Export compliance is answered once in the app's Info.plist
(`ITSAppUsesNonExemptEncryption`: standard HTTPS only).

Store screenshots come from `just screenshots-ios`, the twin of Android's `just screenshots`: the
same showcase notes on an iPhone Pro and a Pro Max simulator, into `fastlane/screenshots/no/medium/`
and `large/`, App Store Connect's two iPhone display sizes. Upload them there by hand. The rest of the listing, and what to
answer in App Store Connect, is in [app-store.md](app-store.md).

Xcode 26 because App Store builds need the iOS 26 SDK, and it's the last Xcode that still targets
iOS 15 (the iPhone 7). From April 2027 App Store Connect requires the iOS 27 SDK (Xcode 27), so
the next iOS release after that drops iOS 15 and the iPhone 7.

## Releases are cut from master's tip

The script refuses to release anything else, so that **what you soaked is exactly what ships**. If
work lands while a build is soaking, it belongs on a feature branch until the release is out —
don't merge it to master. Releasing an older hash instead would put the version bump on a side
branch, and merging that back conflicts with `CHANGELOG.md` every time (both sides edit the top of
the file), mid-release, after tagging. The branch is cheaper. The script's error says how far off
you are and gives the command to move the unsoaked commits aside.

When the unsoaked work is already pushed to master, release from a `release/<version>` branch
instead: the script accepts its tip and pushes that branch instead of master. Merge the branch
back into master afterwards. The merge conflicts in `CHANGELOG.md` and `versionCode`, so resolve
by hand: master keeps its newer bullets under "Neste utgivelse" and takes the new `versionCode`.

**F-Droid "what's new":** F-Droid shows `fastlane/metadata/android/<locale>/changelogs/<versionCode>.txt`
inline per version. The script **generates the Norwegian one** (`nb-NO`) from the `## vX` section, so
`CHANGELOG.md` stays the single source for it — but skips generation if the file already exists, so a
hand-tuned entry (e.g. one omitting an installer-only note) wins. The **English** one (`en-US`) is
hand-written each release (Norway-only app, so non-nb users are rare); the script lists it as
missing but doesn't block. Write it while the script waits.

A drafted (uncommitted) `CHANGELOG.md` — and the per-version `changelogs/*.txt` files — are allowed
to be dirty when you start; everything else must be committed. `versionCode` auto-increments so each release is an upgrade
Android will install over the last; the in-app version string comes from `git describe`, so it
shows `0.8` at the tag. Needs master's tip (and it up to date with `origin/master`), the keystore
(below), and an authenticated `gh`.
Building locally is much faster than the old cold Semaphore tag build.

## Signing

The release is signed with `feltbok-release.keystore` (RSA, alias `feltbok`). The keystore and
its `keystore.properties` are **gitignored - never commit them** (public repo). `build.gradle.kts`
reads the keystore from `keystore.properties` locally, or from env vars in CI; with neither, the
release builds **unsigned** (so a plain checkout still compiles).

> **Back up `feltbok-release.keystore` and its password.** Losing the key means you can no
> longer ship updates that install over an existing install - everyone would have to uninstall
> first.

Build one locally:

```sh
./gradlew assembleRelease   # -> app/build/outputs/apk/release/app-release.apk
```

## Target API level

Play requires new apps and updates to target a recent API — **36 (Android 16) from
31 Aug 2026** — and raises the bar every year, so expect to bump `compileSdk`/`targetSdk`
annually once we're on Play. F-Droid has no such requirement, so a bump is always for
Play's sake. Bumping is rarely free: 34 -> 36 needed AGP + Gradle bumps, and edge-to-edge
handling, since from targetSdk 35 the system draws behind the system bars with no opt-out.

### Play's edge-to-edge warnings are both false alarms — don't chase them

Every Play upload raises two "Brukeropplevelse" warnings. Neither needs a fix, and both cost
an afternoon to re-diagnose from scratch, so:

- *"Det er ikke sikkert at heldekkende kan brukes for alle brukere"* — the generic advisory Play
  shows every app targeting SDK 35+. We already do what it asks: `enableEdgeToEdge()` in
  `MainActivity.onCreate` plus `Modifier.safeDrawingPadding()` on the Scaffold.
- *"Appen din bruker avviklede API-er ... `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`"*, blamed on
  an obfuscated class like `b.r.k` — that's `androidx.activity.EdgeToEdgeApi28`. Resolve such names
  through `app/build/outputs/mapping/release/mapping.txt`. `enableEdgeToEdge()` picks its
  implementation off a descending `SDK_INT` ladder, and only the API 28 rung uses `SHORT_EDGES`;
  `EdgeToEdgeApi35` inherits `EdgeToEdgeApi30`'s non-deprecated `..._ALWAYS`. So Android 15 never
  executes the flagged line — Play scans the dex statically and can't see the `SDK_INT` gate. The
  class is only in the APK at all because `minSdk` is 26.

The only ways to silence the second one are raising `minSdk` to 30 (drops Android 8-10 users) or
hand-rolling edge-to-edge (same runtime behaviour, and we'd own the compat matrix). Both are worse
than the warning. Ignore it until `minSdk` rises for an unrelated reason.

A third warning, *"App Bundle som inneholder integrert kode, og du har ikke lastet opp
feilsøkingssymboler"*, is also unfixable from our side. The only native library in the bundle is
`libandroidx.graphics.path.so` (Compose), and it ships pre-stripped, so `ndk { debugSymbolLevel }`
finds nothing to extract (verified: the bundle gains no symbols directory). Ignore it. The R8
mapping, by contrast, needs no upload: the AAB embeds it under `BUNDLE-METADATA/`.

## CI

Semaphore (`.semaphore/semaphore.yml`) runs tests, ktlint, and a debug build on every push;
it no longer builds releases (those are cut locally now), so no signing secret is needed there.

## Distribution roadmap (Play Protect / #13)

Sideloaded APKs always trigger a **Play Protect** warning ("Play Protect har ikke sett
noen apper fra denne utvikleren før"). Nothing in the APK can suppress it — it's a
client-side Google feature keyed on whether the app/developer is known to Google Play.
We mitigate it for now with clear install instructions (above); the steps below remove
or future-proof it.

- **Google Play** (#74, free — in closed testing since Aug 2026). The only channel with *no*
  Play Protect prompt — apps installed via Play aren't treated as unknown. Upload is an
  **AAB**, not an APK, which `release.sh` builds (`./gradlew bundleRelease`). With **Play App Signing** Google holds the final signing key and we upload with an
  *upload key*, so a Play install carries a third signature (GitHub keystore / F-Droid key /
  Play key all differ). Consequence worth knowing: nobody can move between channels without
  uninstalling first. Harmless here — notes are exported then deleted, so there's nothing to
  migrate. Account paperwork and listing assets are tracked on #74, not in this repo.
- **F-Droid** (live since v0.12, free). Convenience/auto-update; still sideload-scanned.
- **Android developer verification.** Enrolling in Play App Signing auto-registered the Play
  key + `io.github.mortenfyhn.feltbok`, which covers the global "register by 30 Sep 2026 or be
  removed from Play" requirement. The *install-blocking* half only hits Brazil, Indonesia,
  Singapore and Thailand on that date, so nothing breaks for Norwegian users this year — but it
  goes global in **2027**, and then an unregistered package+key pair can't be installed on a
  certified device. Before then, register `feltbok-release.keystore` in Play Console as an
  additional key used outside Play, or the **GitHub release APKs stop installing**. F-Droid's
  key isn't ours to register; that one is F-Droid's problem.
  See <https://support.google.com/android-developer-console/answer/16561738>.
