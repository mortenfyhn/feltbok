export ANDROID_HOME := env("ANDROID_HOME", home_directory() / "Android/Sdk")

# Device recipes run adb through this. It targets this worktree's own emulator (`just emu`), or the
# phone when the recipe gets --phone. See scripts/dev/device.sh.
adb := "scripts/dev/device.sh adb"

# Dev build carries the .debug applicationId suffix so it installs alongside the release app
# I use daily. Every device-facing recipe targets this id, not the release "io.github.mortenfyhn.feltbok".
app_id := "io.github.mortenfyhn.feltbok.debug"
data_dir := "/sdcard/Android/data/" + app_id + "/files"


# List all recipes
set default-list := true

# Build the dev APK
[group('app')]
build:
    ./gradlew assembleDebug

# Run all tests: Python units (if any) + Kotlin units
[group('check')]
test:
    .venv/bin/python -m unittest discover -s scripts -p 'test_*.py'
    ./gradlew :ui:testAndroidHostTest :shared:jvmTest

# Cut a release: ./release.sh with the same arguments (see docs/release.md)
[group('app')]
release *args:
    ./release.sh {{args}}

# Unit-test line coverage (no composables): prints the total, HTML in build/reports/kover/html
[group('check')]
coverage:
    ./gradlew :koverLog :koverHtmlReport

# Install git hooks
[group('dev')]
hooks:
    git config core.hooksPath .githooks

# src/androidTest on the minified releaseTest variant, in two layers: R8 smoke tests (reflection
# strips unit tests can't see) and UI wiring (what survives recomposition, where Back goes). Skips
# (doesn't fail) when no device is attached, so it's safe to call from a wrapper — release.sh does.
# CI runs these on an emulator (.github/workflows/android-itest.yml). Installs io.github.mortenfyhn.feltbok.releasetest, never the
# real io.github.mortenfyhn.feltbok. See AGENTS.md and docs/pre-release-checklist.md.

# Instrumented tests on an attached device: R8 smoke + UI wiring (skips if no device)
[arg("FELTBOK_PHONE", long="phone", value="1", help="Use the phone instead of this worktree's emulator")]
[group('check')]
itest $FELTBOK_PHONE="":
    #!/usr/bin/env bash
    set -euo pipefail
    # Gradle runs on every attached device unless ANDROID_SERIAL names one.
    if ! ANDROID_SERIAL=$(scripts/dev/device.sh serial); then
        echo "Skipping instrumented tests."; exit 0
    fi
    export ANDROID_SERIAL
    # The launch test needs the activity to reach RESUMED, so the screen must stay on and unlocked
    # throughout (a dark/locked screen leaves it STOPPED). `stayon` holds the screen on for the
    # whole run — a one-shot wake re-dozes during the build; then wake + dismiss a swipe-keyguard.
    # (A secure PIN/pattern lock can't be dismissed by adb — unlock the phone first if so.)
    adb shell svc power stayon true
    adb shell input keyevent KEYCODE_WAKEUP
    adb shell wm dismiss-keyguard
    ./gradlew connectedReleaseTestAndroidTest

# Upgrade test: enter data in the last release, install this build over it, check nothing is lost
[arg("FELTBOK_PHONE", long="phone", value="1", help="Use the phone instead of this worktree's emulator")]
[group('check')]
upgrade-test tag="" $FELTBOK_PHONE="":
    ANDROID_SERIAL=$(scripts/dev/device.sh serial) python3 scripts/dev/upgrade_test.py run {{tag}}

# Auto-format Kotlin (ktlint) + Python (ruff); run before committing manual tweaks
[group('check')]
format:
    ./gradlew ktlintFormat
    .venv/bin/ruff format scripts/

# Check formatting/lint without changing files (what CI gates on): ktlint, detekt, ruff, shellcheck
[group('check')]
lint:
    ./gradlew ktlintCheck detektAll
    .venv/bin/ruff check scripts/
    .venv/bin/ruff format --check scripts/
    shellcheck $(git ls-files '*.sh') .githooks/pre-commit

# CI fails late on style slips (e.g. blank-line-before-declaration) that `just test` alone
# never checks; run this before pushing, or `just format` first to auto-fix the mechanical stuff.

# Run the full CI gate locally: ktlint + ruff, unit tests, dev APK, Android Lint, and the minified
# releaseTest APK + its instrumented tests (built, not run: that needs a device, see itest), and the
# coverage floor (koverVerify)
[group('check')]
ci: lint test build
    ./gradlew :app:lintDebug :ui:lintAndroidMain assembleReleaseTest assembleReleaseTestAndroidTest :koverVerify

# Install the dev APK on a connected device (-d allows downgrading over a newer build)
[arg("FELTBOK_PHONE", long="phone", value="1", help="Use the phone instead of this worktree's emulator")]
[group('app')]
[linux]
install $FELTBOK_PHONE="": build
    {{adb}} install -r -d app/build/outputs/apk/debug/app-debug.apk

# Build (Debug: quick to link, slower on the phone) and install on the connected iPhone
[group('app')]
[macos]
install:
    CONFIG=Debug iosApp/install-device.sh

# Build (Release: ~4 min link, full speed) and install on the connected iPhone
[group('app')]
[macos]
install-release:
    iosApp/install-device.sh

# The activity class is io.github.mortenfyhn.feltbok.MainActivity (the .debug suffix changes the
# package id, not the code namespace), so spell out the full component rather than the
# /.MainActivity shorthand.

# Build, install, and launch the dev app. On an emulator, also set the GPS fix to the app's no-GPS
# map centre (Country.mapCenterLat/Lon) instead of the emulator's default in California.
[arg("FELTBOK_PHONE", long="phone", value="1", help="Use the phone instead of this worktree's emulator")]
[group('app')]
[linux]
run $FELTBOK_PHONE="": (install FELTBOK_PHONE)
    s=$(scripts/dev/device.sh serial); case "$s" in emulator-*) adb -s "$s" emu geo fix 8.7 63.7 ;; esac
    {{adb}} shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n io.github.mortenfyhn.feltbok.debug/io.github.mortenfyhn.feltbok.MainActivity

# For agents to check UI without the phone, and for the maintainer to watch or use it. Each
# worktree gets its own emulator, at most 3 at once; see scripts/dev/device.sh.

# Boot this worktree's emulator in its own window and print its serial
[group('dev')]
emu:
    @scripts/dev/device.sh emu

# Shut down this worktree's emulator
[group('dev')]
emu-stop:
    scripts/dev/device.sh emu-stop

# Launching from the command line needs iOS 17+ (devicectl); the iPhone 7 is stuck on iOS 15, so
# open the app by hand.

# Build and install on the connected iPhone
[group('app')]
[macos]
run: install
    @echo "Installed — open Feltbok on the iPhone."

# Show device logs for the app
[arg("FELTBOK_PHONE", long="phone", value="1", help="Use the phone instead of this worktree's emulator")]
[group('app')]
log $FELTBOK_PHONE="":
    {{adb}} logcat -s Feltbok:* AndroidRuntime:* --format=brief

# Uninstall the dev app from the device (NOT the release app)
[arg("FELTBOK_PHONE", long="phone", value="1", help="Use the phone instead of this worktree's emulator")]
[group('app')]
uninstall $FELTBOK_PHONE="":
    {{adb}} uninstall {{app_id}}

# ---- Locality / species data, rebuilt on the maintainer's machine ----

# Harvest the official site list from Artsobservasjoner's mobile API (no auth; usage in the script header)
[group('data')]
harvest *args:
    .venv/bin/python scripts/harvest_sites_mobil.py {{args}}

# Build app/src/main/assets/localities.csv from the harvested sites
[group('data')]
build-localities *args:
    .venv/bin/python scripts/build_sites.py {{args}}

# Build app/src/main/assets/species.csv (Norwegian bird checklist, norsk + latin)
[group('data')]
build-species:
    .venv/bin/python scripts/build_species.py

# Run after rebuilding species.csv and taxon_ids.csv. Pass --ioc for a non-default IOC xlsx path.
# Build app/src/main/assets/other_taxa.csv (subspecies, hybrids, ub., families and more; #162, #190)
[group('data')]
build-other-taxa *args:
    .venv/bin/python scripts/build_other_taxa.py {{args}}
    mv other_taxa.csv app/src/main/assets/other_taxa.csv

# Build app/src/main/assets/taxon_ids.csv (each species' Artsobservasjoner taxon id, for the upload).
# Run after rebuilding species.csv.
[group('data')]
build-taxon-ids:
    .venv/bin/python scripts/build_taxon_ids.py
    mv taxon_ids.csv app/src/main/assets/taxon_ids.csv

# Merges into the unified latin,norsk,svensk,status,count schema, with authoritative names from the
# IOC World Bird List (pass --ioc for a non-default xlsx path).

# Fill in species.csv's names in all three languages, from IOC
[group('data')]
merge-species-names *args:
    .venv/bin/python scripts/build_species_names.py {{args}}

# Build app/src/main/assets/species_months.csv (per-species monthly report counts, for season ranking)
[group('data')]
build-species-months:
    .venv/bin/python scripts/build_species_months.py

# Build app/src/main/assets/species_regions.csv (per-grid-cell species counts, for locality ranking)
[group('data')]
build-species-regions:
    .venv/bin/python scripts/build_species_regions.py

# Push the built localities/species CSVs to the device (overrides the bundled assets, no rebuild)
[arg("FELTBOK_PHONE", long="phone", value="1", help="Use the phone instead of this worktree's emulator")]
[group('data')]
push-data $FELTBOK_PHONE="":
    {{adb}} push app/src/main/assets/localities.csv {{data_dir}}/localities.csv
    -{{adb}} push app/src/main/assets/species.csv {{data_dir}}/species.csv
    -{{adb}} push app/src/main/assets/species_months.csv {{data_dir}}/species_months.csv
    -{{adb}} push app/src/main/assets/species_regions.csv {{data_dir}}/species_regions.csv
    -{{adb}} push app/src/main/assets/other_taxa.csv {{data_dir}}/other_taxa.csv
    -{{adb}} push my-localities.csv {{data_dir}}/my-localities.csv   # maintainer's own customs (device-only)

# The debug build ships non-debuggable (release speed), so run-as can't reach internal storage;
# instead push a seed file to the external dir, which the dev build imports on next launch (see
# importSeedNotes). Targets the .debug app only — never the release app with the real field notes.

# Seed the dev app with varied sample observations and restart it (overwrites its notes!)
[arg("FELTBOK_PHONE", long="phone", value="1", help="Use the phone instead of this worktree's emulator")]
[group('dev')]
seed $FELTBOK_PHONE="":
    .venv/bin/python scripts/dev/seed_notes.py --users /tmp/feltbok-seed-users.json > /tmp/feltbok-seed-notes.json
    {{adb}} push /tmp/feltbok-seed-notes.json {{data_dir}}/seed-notes.json
    {{adb}} push /tmp/feltbok-seed-users.json {{data_dir}}/seed-coobs-users.json
    {{adb}} shell am force-stop {{app_id}}
    {{adb}} shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n {{app_id}}/io.github.mortenfyhn.feltbok.MainActivity

# Installs a dev build whose footer shows the release version, then drives it with
# scripts/dev/screenshots.py. Clears the dev app's data.

# Capture the store screenshots from the attached phone into fastlane/
[arg("FELTBOK_PHONE", long="phone", value="1", help="Use the phone instead of this worktree's emulator")]
[group('dev')]
screenshots $FELTBOK_PHONE="":
    ./gradlew assembleDebug -Pscreenshots
    {{adb}} install -r -d app/build/outputs/apk/debug/app-debug.apk
    ANDROID_SERIAL=$(scripts/dev/device.sh serial) .venv/bin/python scripts/dev/screenshots.py

# Fresh simulator install with the showcase notes, driven by the ScreenshotTests UI test.

# Capture the App Store screenshots on the iOS simulator into fastlane/screenshots/
[group('dev')]
screenshots-ios:
    python3 scripts/dev/screenshots_ios.py

# Writes to fastlane/.../en-US/images from the hand-drawn SVG in scripts/dev/store-assets/.
# Needs rsvg-convert + imagemagick.

# Regenerate the F-Droid/Play store icon + feature graphic
[group('dev')]
render-store-assets:
    scripts/dev/store-assets/render.sh
