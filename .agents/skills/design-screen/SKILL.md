---
name: design-screen
description: Design, restyle or review a Compose screen, dialog or component in Keyguard, and render it to images at several window sizes without running the app. Use when asked to design or lay out a new screen, to improve how a screen looks, to review the look of Compose UI, to pick the right component for it, or to see a composable in dark theme, large font, right-to-left or on a wide window. Not for SwiftUI in appleUi, iosApp or macosApp.
---

# Design a screen

`./gradlew :common:renderDesign -q --args="<design> ..."` draws composables to PNG. A design is
either:

- a catalog entry: `template-list`. `--list` prints them, `--catalog` draws them all.
- a composable without parameters in `:common` or a module it depends on, private ones too:
  `package.FileKt.Function`.

It writes to `common/build/reports/design/<name>/`. `sheet.png` has every variant in one image.
`<variant>.png` is one variant at 2 pixels per dp. `layout.txt` has the bounds of every text in dp
and the warnings, which the command also prints.

Options: `--variants=phone,desktop` draws only these, `--height=1600` shows more of a long screen.
The variants are `phone`, `phone-dark`, `phone-font2`, `phone-rtl` at 360 dp, `tablet` at 600,
`tablet-wide` at 840, `desktop` at 1280.

An edit in `desktopTest` renders in about 10 seconds. An edit in `commonMain` recompiles all of
`:common`, which takes about 2 minutes, so draft in `desktopTest` first.

## Steps

1. Read `references/components.md`. Render the 2 or 3 catalog entries that fit, and one existing
   screen of the same kind if it has a preview (`grep -rl "@Preview" common/src/commonMain`). Look at
   each `sheet.png`.
2. Say in a few lines which template and which components the screen will use. If no existing screen
   is like it, sketch 2 or 3 directions first, HTML is fine, and let the user pick one. Carry over
   only the picture and the list of components, never the CSS values.
3. Draft in `common/src/desktopTest/kotlin/com/artemchep/keyguard/design/draft/`. Git, ktlint and
   detekt skip that folder. Start from the source of the template in `design/catalog/`. Write a
   stateless composable that takes a state object, and one function without parameters per state that
   matters: loading, empty, full, error, long text. Render, look at `sheet.png`, read the warnings, fix.
4. Get a second look from a fresh agent. Give it only the images, `layout.txt` and the checklist
   below. Without agents, go through the checklist yourself. Two rounds at most.
5. Move the code to `XxxScreen.kt`, `XxxState.kt` and `XxxStateProducer.kt`. Move the text to string
   resources. Keep a `@Preview` in `XxxScreen.kt`, wrapped in `WizardPreview { }`: without `dark` it
   follows the theme of the render. Delete the draft. Render the preview once more.

## Rules

**Screen.** Use `ScaffoldLazyColumn` for a list and `ScaffoldColumn` for fixed content. Their defaults
draw rows as cards and set the gutters below. The content of both stops at `screenMaxWidth`, 768 dp,
from the start edge. Pass `maxContentWidth = Dp.Unspecified` to `ScaffoldLazyColumn` only for content
that uses the width: a grid that adds columns, long log lines.

**Gutters.** Take them from `Dimens`, inside an expressive scaffold:

| Content | Start and end padding |
|---|---|
| Bare text | `textHorizontalPadding`, 24 dp |
| Text field | `fieldHorizontalPadding`, 16 dp |
| Button | `buttonHorizontalPadding`, 16 dp |
| Row, `ItemGrid`, note, section, `StatusCard` | none, they bring their own |
| Text in a `Dialog` | `horizontalPadding`, 16 dp |

**Groups.** Rows that belong together are one block. Put them in `ItemGroup { item { ... } }`, or in
`itemGroup(items, key = { it.id }) { ... }` in a lazy list. The group sets the corners, so leave
`shapeState` out. A row outside of a group is a block of its own. Text fields read the group too, but
have no padding: give each the horizontal one, and put a 3 dp spacer between them.

**Sections.** Name a group with `Section(text = "...")`. Separate two groups without a name with
`Section()`, a gap. Use `SectionDivider()`, a line, only where the kind of content changes, such as
between the account of an item and its fields.

**Text.** Take a style from `MaterialTheme.typography` by its role, never a raw `sp`. The
`type-scale` entry shows the roles. Rows set the style of their title and text for you. Labels,
`titleMedium` and `titleSmall` are medium. For a louder title take the `...Emphasized` style. Mute
secondary text with `LocalContentColor.current.combineAlpha(MediumEmphasisAlpha)`.

**Color.** Only from `MaterialTheme.colorScheme` and the extensions in `ui.theme`: `ok`, `warning`,
`info`, their `...Container` pairs, `selectedContainer`, `badgeContainer`. Never `Color(0x...)`. Color
is never the only sign of a state, add an icon or a word.

**Shape.** `MaterialTheme.shapes`: `small` for a badge, `medium` for an avatar, `large` for a row, a
card or a field, `extraLarge` for a `StatusCard`. No `RoundedCornerShape` with a number.

**Actions.** The main action of a screen is the FAB (`DefaultFab`), in a wizard the bottom bar. One
filled `Button` in the content at most. Dialog actions are `TextButton`s, dismiss first.

**Two panes.** Use them when a list opens details that people compare or go through one by one:
`TwoPaneNavigationContent` with a list route and a detail route. It falls back to one pane on a
narrow window. `detailPaneMaxWidth` limits the list pane, not the details: pass `screenMaxWidthCompact`,
480 dp, for rows with short text. Give the open row `selectedContainer` while
`LocalHasDetailPane.current` is true. `TwoPaneScreen` is for filters next to a list. A form or a
settings page stays in one column.

## Checklist

- 360 dp: is the first thing on the screen the thing people came for? Does any text break in a bad
  place, or end in an ellipsis that hides what matters?
- 1280 dp: do lines and rows stay readable? Is a wide empty area on purpose?
- Font scale 2: does every text still fit, with nothing cut or on top of something else?
- Right-to-left: do arrows and padding flip? Is nothing pinned to the left?
- Dark: can you tell rows, cards and the background apart?
- Do text, rows and fields line up on the gutters? Check `left` in `layout.txt`.
- Is there one main action? Can you name each icon without its text?
- Are the loading, empty and error states drawn?
- Is each text needed? Drop text that repeats the title.
- Is each warning fixed, or is there a reason to keep it?

## What a render does not show

- The code runs as the desktop app: `LargeToolbar` is small here. On a phone it is tall and collapses,
  and dialog titles are one size larger.
- The font is the system one. The app has its own fonts, so line breaks differ a bit.
  Roboto has 400, 500 and 700. Noto Sans has no 700 and Atkinson Hyperlegible has no 500, there the
  text takes the next lower weight.
- There is no Koin and no vault. If a component needs a service, provide a fake in a small module with
  `KoinContext`, see `TwoPaneTemplate` in `design/catalog/TemplateCatalog.kt`.
- It is one still frame, after the enter animations. Nothing is hovered or pressed. A screen that
  focuses a control when it opens shows the focus color, and is scrolled to that control.
- If `phone-dark` equals `phone`, the preview picks its own theme and the command says so.
