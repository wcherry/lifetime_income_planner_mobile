# Income Planner for iPhone, iPad and Android

[![CI](https://github.com/wcherry/lifetime_income_planner_mobile/actions/workflows/ci.yml/badge.svg)](https://github.com/wcherry/lifetime_income_planner_mobile/actions/workflows/ci.yml)

One Kotlin Multiplatform codebase for both phones. It opens, shows and edits the `.lipplan`
plans the [Lifetime Income Planner Mac app](https://github.com/wcherry/lifetime_income_planner_macos)
saves, and saves them back.

- **Files.** Plans are opened and saved through the system document picker, so they can live
  in Files, iCloud Drive, Dropbox, Google Drive, or any provider installed on the device. The
  phone reads and writes the portable plan format (format bytes 3 and 4: raw DEFLATE, with or
  without a PIN). Plans saved by Mac versions before it existed (LZFSE) must be re-saved on
  the Mac once.
- **Views.** Overview, projection chart and year table with year details, Monte Carlo, and
  this quarter's tasks (checking one off is saved with the plan).
- **Editing.** Profile, assumptions, accounts, income, spending, the spending strategy, and life
  events. Everything else in the plan (cash management, scenarios, reviews, the spending tracker,
  holdings, tax documents, and fields from newer versions) is kept as it was read and still
  drives the projection.

## Layout

- `shared/`: the engine and plan files, no UI.
  - `engine/`: a line-for-line port of the Mac app's `Sources/PlannerEngine` (tax, ACA, IRMAA, projection,
    cash buffer, dynamic spending, Monte Carlo, tasks). It copies Swift's numeric behaviour
    (rounding, `max`/`min`, summation order), so results match to the bit.
  - `store/`: `PlanFile` (PBKDF2 + AES-GCM, DEFLATE) and `PlanDocument`, which keeps the
    archive as a JSON tree and lays edits over it, so nothing it doesn't edit is lost.
- `composeApp/`: the Compose Multiplatform UI, the Android app, and the iOS framework.
- `iosApp/`: the SwiftUI shell for iOS; the Xcode project is generated from `project.yml`.

## Tests

The JVM tests replay the Mac app's golden fixtures, copied to
`shared/src/jvmTest/resources/fixtures`: the 31 Rust projection fixtures and the 5
current-rules ones, the tax/ACA/IRMAA grids, derived tasks, the 6 cash golden outputs, Monte
Carlo (statistically, with the same random draws as the Mac for a seed), and the dynamic
spending cases.

Plan files are checked in both directions. `shared/src/jvmTest/resources/planfiles` holds a
plan the Mac wrote (`mac_*`) and the phone's saves of it (`phone_*`). The Kotlin tests open
the Mac's, and the Swift `PhonePlanFileTests` open the phone's and check that every record
survives and every edit lands. The Swift tests find this project as a sibling of the Mac
repository (`../lifetime_income_planner_mobile`; set `PHONE_PROJECT` to point elsewhere) and
skip those checks if it isn't there. To regenerate after a format change:

    (cd ../lifetime_income_planner_macos && UPDATE_PHONE_FIXTURES=1 swift test --filter PhonePlanFileTests)
    UPDATE_PHONE_FIXTURES=1 ./gradlew :shared:jvmTest
    (cd ../lifetime_income_planner_macos && swift test --filter PhonePlanFileTests)

## Keeping in step with the Mac app

The engine is ported from the Mac app, and its reference tables and test fixtures come from
there. After the Mac app's tables or fixtures change (or its engine, once ported here):

    python3 scripts/sync_from_mac.py      # --mac PATH if it isn't ../lifetime_income_planner_macos
    ./gradlew :shared:jvmTest

## Running on emulators, simulators and devices

`scripts/run.sh` builds, installs and launches the app:

    scripts/run.sh android [--avd NAME] [--plan FILE]       # emulator (booted if needed) or USB device
    scripts/run.sh ios-sim [--sim "iPhone 15 Pro"] [--plan FILE]
    scripts/run.sh ios-device --team TEAM_ID [--device ID]  # iPhone/iPad, iOS 17.2+, Developer Mode on
    scripts/run.sh ios-build                                # build for a simulator only (as CI does)

`--plan` puts a `.lipplan` on the device to try: in Downloads on Android (open it with
"Open a plan…"); the simulator opens it straight away. A sample is in
`shared/src/jvmTest/resources/planfiles/mac_plain.lipplan`.

## CI

`.github/workflows/ci.yml` runs on every push to `main` and every pull request:

- **Tests and Android build** (Linux): the JVM tests, then the debug APK, kept for 14 days as
  the run's `income-planner-debug-apk` artifact.
- **iOS build** (macOS): `scripts/run.sh ios-build`, which also compiles the Kotlin framework.

## App icon

The icon is the Mac app's, drawn edge to edge for the phones by `scripts/make-icons.swift`. It
writes the iOS icon, the Android adaptive icon's two layers, and `store/play-store-icon.png`
(Google Play's 512 px icon). Change the artwork there and rerun it:

    swift scripts/make-icons.swift

## Commands

The Gradle wrapper needs JDK 17: `export JAVA_HOME=$(/usr/libexec/java_home -v 17)`.

    ./gradlew :shared:jvmTest                 # engine and plan-file tests
    ./gradlew :composeApp:assembleDebug       # Android APK (composeApp/build/outputs/apk/debug)
    ./gradlew :composeApp:installDebug        # install on a running emulator or device
    cd iosApp && xcodegen                     # generate IncomePlanner.xcodeproj
    xcodebuild -project iosApp/IncomePlanner.xcodeproj -scheme IncomePlanner \
      -destination 'platform=iOS Simulator,name=iPhone 15 Pro' build

Xcode builds the Kotlin framework in a build phase. Build for a specific simulator or device:
the Compose resources step fails for "Any iOS Simulator Device". Set your team in Xcode to
run on a device.
