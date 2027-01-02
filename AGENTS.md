# Keyguard

Keyguard is a multi-platform password manager that maintains a local encrypted vault
and syncs it with other platforms: Bitwarden, KeePass (KDBX).

## Structure

The app is written using Kotlin Multiplatform + Compose Multiplatform + native Rust modules. We are using Gradle as the build system.

Kotlin is preferred for implementing common features. If a feature requires a large platform-dependent surface, then a native Rust module is preferred. For small one-function cases we can use Kotlin's `actual`/`expect`.

_Rust is preferred over use of JNA for new code._

### Modules

Main modules for different platforms:
- `androidApp/` native target for Android;
- `wearApp/` native target for Wear OS;
- `desktopApp/` JVM target for desktop platforms: Linux, Windows and macOS;
- `iosApp/` native target for iOS;
- `macosApp/` native target for macOS.

Apple specific modules: `appleApp/` the Kotlin bridge both Apple apps run on, and the producer of `KeyguardShared.xcframework`; `appleUi/` is the shared SwiftUI layer and `appleAutofill/` the shared AutoFill extension sources; `xcode/` is the shared Xcode infrastructure.

Browser specific modules: `browserExtension/` is the Chrome and Firefox extension (TypeScript + Svelte, built with pnpm); `desktopBrowserHost/` the Rust native messaging host that relays it to the desktop app; `feature/browser-extension/` the app side. `browserExtension/protocol/README.md` specifies the protocol, which the Rust, Kotlin and TypeScript code all follow.

The shared-module split is incremental:
- `standard/presentation/` contains full-app state producers without Compose dependencies;
- `feature/*/` contain the optional features.

New pure presentation modules must not depend on `common/` or application modules,
even transitively. During migration, adapters in `common/` or optional UI modules connect
pure producers to the existing screen lifecycle, persisted fields, navigation, and localized resources.
Apply `keyguard.compose-free` to enforce this boundary.

Utility modules each implement a library we wish existed; the modules are independent and granular.
The exception is `util/ffi/`, the shared native-bridge leaf.

Integration modules implement projects that are useful for testing Keyguard. For example,
it's a good idea to put a test implementation of Android Credential provider app that we
can later use to test the Keyguard's own implementation.

Server modules implement companion projects for Keyguard, such as a website for documentation or
the implementation of the license server.

## Development

Optimize for safe, incremental, reviewable changes. Keep edits tightly scoped to the user request, avoid feature creeping. Simpler solutions are usually better. Code re-use is important. Preserve existing architecture and naming patterns inside each feature area.

### Check every surface

The most common defect is a change that works on the path you tested and is missing everywhere else.
Before starting the work, here's a minimal list to keep in mind:

- **Platforms.** Features usually target all platforms, unless specified otherwise. A change should not accidentally break any other platform.
- **Environments.** Platforms might also have multiple environments. For example the Linux Flatpak build might need specific handling of the Flatpak sandbox. The CI/CD environment might lack some tools this machine has.
- **Localization.** Do not hardcode strings. Do not overly avoid plurals. Use placeholders when needed.
- **Docs.** The documentation at `server/web/` should stay up to date. Do not automatically add new sections or pages, unless specifically asked to do so. Only automatically fix the now outdated info.
- **Delivery.** Changes in the build process usually affect CI/CD scripts.

### Building

Several builds often run on the same machine at once, so keep every build small and on shared settings:

- **Scope.** Run the narrowest task that proves the change, e.g. `./gradlew :common:desktopTest --tests '...'`. Avoid root-level `build`, `check` and `assemble`.
- **Settings.** Don't override memory or daemon settings: no `-Dorg.gradle.jvmargs`, `kotlin.daemon.jvmargs`, `kotlin.compiler.execution.strategy` or `org.gradle.daemon.registry.base`. Each override starts a daemon other builds can't reuse.
- **Daemons.** Avoid stopping or killing Gradle or Kotlin daemons (`--stop`, `pkill java`). Other builds might run on them. The exception is a daemon the stall report lists as stuck: no build can use it, so kill it by PID. `--stop` does not reach it.
- **Stalls.** Run long builds in the background. If one makes no progress for 10 minutes, run `python3 scripts/report_build_stall.py` and report its output instead of retrying.
- **Slots.** A build that prints "Waiting for a build slot" is not stalled: a script in the Gradle home limits how many builds compile `:common` at once. Let it wait, and leave the builds it lists alone. `./gradlew installBuildSlots` installs the script; run it only when asked.

### Lint checks

Run the checks relevant to the changed language, for each affected module:

- **Kotlin.** Run `./gradlew :<module>:detekt :<module>:detektCustomRules :<module>:ktlintCheck`. Use `./gradlew :<module>:ktlintFormat` to fix formatting.
  ktlint covers new files by default. Do not add paths to `config/ktlint/ignored-files.txt`.
  Remove a path only when opting an existing file into ktlint.
- **Rust:** Run `cargo fmt --all -- --check` and Clippy for the affected crate or workspace;
- **Swift:** `xcode/scripts/lint-swift.sh` runs strict `swift format` checks; add `--fix` to format sources.
- **TypeScript:** in `browserExtension/`, run `pnpm typecheck`, `pnpm lint`, `pnpm format:check` and `pnpm test`. `browserExtension/BUILDING.md` lists the setup they need.

Run the checks relevant to the changed platform:

- **Android:** `./gradlew lint` for Android Lint.

### Localization

Edit only base strings directly in the repo. Manage app translations in Crowdin.

When writing app strings or store listings, follow `localization/glossary.csv`. For translations,
also check `localization/locales/<locale>.csv`. Match the concept by definition and example keys
in the context of the screen. Avoid global replacements.

The browser extension reuses the app's strings: add each key it uses to `browserExtension/strings.allowlist`.
`pnpm generate:strings` exports them; the output is not committed.

### Documentation

We have a website at `server/web/` that hosts documentation relevant to a user of Keyguard. The Keyguard's users are technical and do not want to read overly verbose text:
- Say what it does, not how it feels.
- Shorten or split dense sentences. Less is better.
- Cut adverbs, or use a stronger verb.
- Prefer simpler terms.

Page types, sections, frontmatter and the full writing rules are in `server/web/CONTRIBUTING.md`; `pnpm lint:docs` checks them.

### High-level architecture

#### Dependency injection

Platform entrypoints bootstrap DI and platform services:

- Android app bootstrap: `androidApp/src/main/java/com/artemchep/keyguard/Main.kt`
- Desktop app bootstrap: `desktopApp/src/jvmMain/kotlin/com/artemchep/keyguard/Main.kt`
- there are also common shared DI entrypoints.

We use Koin with the compiler plugin. Apply `keyguard.koin` to modules that own DI wiring, group definitions into explicit modules per domain, and prefer the compiler DSL for constructor injection. Keep domain and presentation constructors free of Koin; resolve dependencies at composition boundaries. Vault-scoped definitions live in a typed scope that is created on unlock and retired on lock. The scope closes only once the UI has left it, or after a short limit, so stop a vault service with `VaultScopeSource.onSessionClose`, not `onClose`.

Keep module holders as `val module = module { ... }` referenced directly from `modules(...)`/`includes(...)`, avoid runtime module loading and blanket `@Provided`, and treat `KOIN-W003` at a production entry point as a failed build. Test fixtures that load caller-supplied override modules can't be verified and may report it. Only compiling an application root validates the full graph, Apple roots included.

#### Navigation + screens

- Navigation is route-driven (`Route`, `NavigationIntent`, `NavigationNode`) and hosts screen content in a stack-based router.
- A router keeps its stacks in a `NavigationPile`. A pure reducer (`NavigationReducer.kt`) turns an intent into a new stack state, then the pile creates and destroys entries to match it.
- Screen state is usually produced via `produceScreenState(...)`, which connects a feature state flow to navigation lifecycle and persisted screen state.
- `RememberScreenStateFlow` and `RememberStateFlowScopeImpl` provide:
    - lifecycle-aware flow sharing,
    - persisted screen fields (in-memory + disk-backed),
    - scoped side effects (navigation, messaging, background actions).

For reference, here are the files for the **feedback feature**:

- Screen: `common/src/commonMain/kotlin/com/artemchep/keyguard/feature/feedback/FeedbackScreen.kt`
- State: `common/src/commonMain/kotlin/com/artemchep/keyguard/feature/feedback/FeedbackState.kt`
- State producer: `common/src/commonMain/kotlin/com/artemchep/keyguard/feature/feedback/FeedbackStateProducer.kt`

Practical rule: for new screens, follow the same split:

- `XxxScreen.kt` for rendering,
- `XxxState.kt` for UI contract,
- `XxxStateProducer.kt` for state composition, persistence, and side effects.
