# KeyguardUI

`KeyguardUI` is the shared SwiftUI package for the iOS and macOS apps. It contains
screens, reusable components, and the bridge to shared app logic.
The Kotlin bridge, `KeyguardShared.xcframework`, is built by [appleApp](../appleApp/).

## Build

Run all commands below from the repository root.

Before opening an Xcode project for the first time, build the shared framework so
Swift Package Manager can find it:

```sh
./gradlew :appleApp:assembleKeyguardSharedDebugXCFramework
```

The Xcode projects are not committed. Generate them with
[XcodeGen](https://github.com/yonaskolb/XcodeGen) (`brew install xcodegen`):

```sh
xcode/scripts/generate-projects.sh
```

Run it again after you pull, or after you change either app's `project.yml` or the
shared specifications in `xcode/`. It also generates the localized strings from the
shared Compose resources; `swift test --package-path appleUi` needs them too.

Open `iosApp/iosApp.xcodeproj` or `macosApp/Keyguard.xcodeproj` in Xcode. Select the
`Keyguard` scheme and your device or simulator, then build and run. The scheme's
build steps rebuild the shared framework and generate the strings.
They build only the slice for the selected destination. After an iOS build, run the
Gradle command above again before `swift test --package-path appleUi`.

## SQLite and SQLCipher

The Apple apps, Swift package tests, and Kotlin/Native encryption tests link
SQLCipher. The static Kotlin bridge includes SQLiter wrappers for
`sqlite3_enable_load_extension` and `sqlite3_load_extension`, which macOS system
SQLite does not export. Kotlin/Native dependency graph smoke tests use system
SQLite because they resolve bindings without opening a vault.

To upgrade SQLCipher, change `sqlcipherApple` in `gradle/libs.versions.toml` and run
`./gradlew generateAppleConfiguration`. Regenerate the Xcode projects and refresh
the Swift package locks for both apps and `appleUi`. Update the release archive
checksum in `xcode/scripts/prepare-sqlcipher-tests.sh`, then run that script to
verify the locks and archive. Commit the generated changes with the upgrade.

## Local signing

To sign with your own Apple account, copy the
[signing example](../xcode/Signing.local.xcconfig.example) to
`xcode/Signing.local.xcconfig`. Replace all three values: the development team,
bundle ID, and App Group ID. Use identifiers registered to your account.
The local file is ignored by Git; the example has setup details.
App Group storage is required in every build. Missing configuration or unavailable storage
stops startup with a retryable error; the app never switches vaults automatically.

The app and AutoFill use the same container, resolved with Apple's
[`containerURL(forSecurityApplicationGroupIdentifier:)`](https://developer.apple.com/documentation/foundation/filemanager/containerurl(forsecurityapplicationgroupidentifier:)).

## Formatting

Check Swift formatting before submitting changes, or use `--fix` to apply it:

```sh
xcode/scripts/lint-swift.sh
xcode/scripts/lint-swift.sh --fix
```
