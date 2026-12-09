# Android autofill keyboard

This module owns the Keyguard keyboard: an input method without letter keys that fills
logins into the focused field of another app. It owns the input method service, its
manifest entry and method XML, the Compose panel, and the adapter that maps `EditorInfo`
and autofill's fill requests to the pure model.

The dependency direction is
`androidApp -> feature:autofill-keyboard-android -> common + feature:autofill-keyboard-presentation`.
The context resolution, the panel state and the key actions live in the Compose-free
presentation module. `AutofillKeyboardController` feeds them the editor, the fill requests
from `AutofillFillContextStore`, the vault session and the settings, and sends the
resulting effects back to the service, which runs them on the input connection.

The service resolves its dependencies from the application graph through `keyguardKoin()`,
as `KeyguardAutofillService` does. It hosts the panel in a `ComposeView` and owns its
lifecycle, saved state and view model store.

`AutofillKeyboardActivity` holds the screens the panel has no room for: Keyguard's picker,
the unlock screen and the re-prompt verification. It writes the user's pick and re-prompt
grants to `AutofillKeyboardSelectionStore`, which the controller observes. The store lives in
the vault session scope, so it ends when the vault locks; its entries also expire after two
minutes.

A field with no fill request of its own can take the context of an earlier field
(`CarriedContexts` in the presentation module): the previous field in the same host view while
the panel stays shown, or the field that opened the activity. A browser may send no fill request
when the user comes back to that field, so for 30 seconds after the activity went away the field
takes its context. `AutofillKeyboardCarriedContextStore`, a single of `AutofillKeyboardModule`,
holds both: the controller and the activity update it, and it holds no vault data.

Wear includes neither autofill keyboard module. `:wearApp:checkOptionalFeatureDependencies`
rejects them on every production classpath, and `:wearApp:checkOptionalFeatureManifests`
rejects components in `com.artemchep.keyguard.android.autofillkeyboard` and its subpackages.

Run the tests with:

```shell
./gradlew :feature:autofill-keyboard-android:testDebugUnitTest \
  :feature:autofill-keyboard-presentation:desktopTest \
  :feature:autofill-keyboard-presentation:checkComposeFree
```
