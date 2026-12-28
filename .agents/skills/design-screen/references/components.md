# Components

Imports start with `com.artemchep.keyguard.`. The last column is the catalog entry to render with
`./gradlew :common:renderDesign -q --args="<entry>"`. Its source is in
`common/src/desktopTest/kotlin/com/artemchep/keyguard/design/catalog/`.

If nothing here fits, search `ui/` and `feature/` in `commonMain` before you write a new component.

## Screens

| Component | Import | Use when | Don't | Entry |
|---|---|---|---|---|
| `ScaffoldLazyColumn` | `ui` | A list, or a page of rows. | Don't add your own width limit, it stops at 768 dp. | `scaffold-lazy-column` |
| `ScaffoldColumn` | `ui` | A form or other fixed content. | Not for a list that can grow. | `scaffold-column` |
| `LargeToolbar` | `ui.toolbar` | The default toolbar. Pass the same `ToolbarBehavior.behavior()` to the scaffold. | Don't put more than 2 or 3 icons in it, use a menu. | `scaffold-lazy-column` |
| `SmallToolbar` | `ui.toolbar` | The title must stay short in height. Rare. | | `scaffold-column` |
| `NavigationIcon` | `feature.navigation` | The back button of a toolbar. | Don't draw your own arrow. | `scaffold-lazy-column` |
| `DefaultFab` | `ui` | The main action of the screen. `SmallFab` goes above it for a second one. | Not next to a main `Button`. | `buttons`, `template-list` |
| `Dialog` | `feature.dialog` | A short question or choice, the content of a dialog route. | Not for a form of more than a few fields. | `template-dialog` |
| `DialogContent` | `feature.dialog` | The inside of a `Dialog` without its popup: the unlock screen, a preview, a test. | | |
| `WizardScaffold`, `WizardHeader`, `WizardChoice`, `WizardBottomBar` | `ui.wizard` | A setup in steps, one decision per step. | Not for settings that people come back to. | `wizard` |
| `TwoPaneNavigationContent` | `feature.twopane` | A list that opens details. | Not for a single form. | `template-two-pane` |
| `TwoPaneScreen` | `feature.twopane` | Filters next to a list. | | |

## Lists

| Component | Import | Use when | Don't | Entry |
|---|---|---|---|---|
| `Section` | `feature.home.vault.component` | Name a group. Without a text it is the gap between two groups. | Don't name the first group with the title of the screen. | `section` |
| `SectionDivider` | `feature.home.vault.component` | A line between two parts that differ in kind, such as the account of an item and its fields. | Not between groups of similar rows, use `Section()`. | `section` |
| `LargeSection` | `feature.home.vault.component` | A chapter of a long page, with an optional trailing text. | Not inside a normal list. | `section` |
| `FlatItemSimpleExpressive` | `feature.home.vault.component` | A row with a title, a text, an icon and a trailing control. | Don't set text styles in `title` and `text`. | `list-item` |
| `FlatItemLayoutExpressive` | `feature.home.vault.component` | A row with other content. Put `FlatItemTextContent` in it for the text. | Not if the simple one is enough. | `list-item` |
| `ItemGroup` | `feature.home.vault.component` | Rows or text fields that belong together, in a column. `if (x) item { ... }` works. | Don't pass `shapeState` to its rows. | `list-group`, `text-field` |
| `itemGroup` | `feature.home.vault.component` | The same for a list of items in a `LazyListScope`. If the list has section titles between its rows, pass `isRow = { it is Item }`. | Don't call `getShapeState` in a screen. | `template-list` |
| `FlatDropdownSimpleExpressive` | `feature.home.vault.component` | A row that opens a menu. It takes a title and a text, or a `content` of your own. | Not for two choices, use a switch. | `list-dropdown` |
| `SwitchItem` | `feature.home.vault.component` | A row that turns something on or off. | In a settings pane use `KgSwitch`. | `list-toggle` |
| `CheckboxItem` | `feature.home.vault.component` | An option of a form, or some of a few choices. `boxAtEnd` puts the box at the end and highlights the checked rows, `indeterminate` is for a "Select all" row. | Not for the selection mode of a list. | `list-toggle` |
| `RadioItem` | `feature.home.vault.component` | One of a few choices. Put them in an `ItemGroup(Modifier.selectableGroup())`. | Not for more than about 6 choices, use a menu. | `list-toggle` |
| `KgSwitch`, `KgPicker`, `KgAction` | `feature.home.settings` | Rows of a settings pane. Put them in an `ItemGroup`. | | `settings-rows` |
| `ItemGrid` | `ui.grid` | Equal cells side by side, between rows and sections, in a column or in one `item { }` of a lazy list. It counts the columns and lines up with the rows without padding. Pass `minCellWidth` if a cell needs more or less room. | Don't give the cells a width or a height. Not for a list that can grow, it is not lazy. | `list-with-grid`, `grid-cards` |
| `GridCard`, `GridCardContent` | `ui.grid` | A cell of an `ItemGrid`: a few equal choices with an icon and a line of text each. | Not for more than about 6, use rows. | `grid-cards` |
| `ChevronIcon` | `ui.icons` | The row opens another screen. | Not on a row that acts in place. | `list-item` |
| `IconBox` | `ui.icons` | The leading icon of a row. | | `list-item` |
| `Avatar` | `ui` | A leading icon on a filled shape: a site, an account, a file. | Don't mix with `IconBox` in one group. | `template-list` |

## Forms

| Component | Import | Use when | Don't | Entry |
|---|---|---|---|---|
| `FlatTextField` | `ui` | Text input. The error and the hint come from `TextFieldModel`. | Don't draw the error yourself. | `text-field` |
| `UrlFlatTextField`, `EmailFlatTextField`, `PasswordFlatTextField` | `ui` | Input of that kind. They set the label, the font and the keyboard. | | `text-field-types` |
| `ConcealedFlatTextField` | `ui` | A secret that is not a password. | | |
| `SwitchItem`, `CheckboxItem`, `RadioItem` | `feature.home.vault.component` | A row to turn on, to check or to pick, see Lists. The row tells a screen reader its role and its state. | Don't put a `SwitchExpressive`, a `Checkbox` or a `RadioButton` in a plain row. | `list-toggle`, `template-form` |
| `Button`, `FilledTonalButton`, `OutlinedButton`, `TextButton`, `IconButton` | `androidx.compose.material3` | Actions, from loud to quiet. | Not two filled buttons side by side. | `buttons` |
| `ExpandedIfNotEmpty` | `ui` | Content that depends on a value. It animates and keeps the last value while it closes. `ExpandedIfNotEmptyForRow` in a `Row`. | Not a plain `if`, it jumps. | `expanded` |

## Messages and states

| Component | Import | Use when | Don't | Entry |
|---|---|---|---|---|
| `FlatSimpleNote` | `ui` | A message about the content around it: `OK`, `INFO`, `WARNING`, `ERROR`. | Not for help that is always there. | `note` |
| `InfoNote`, `InfoParagraph` | `ui` | Quiet help at the end of a screen. | Not for an error. | `info-note` |
| `StatusCard` | `ui` | The state of a flow, at the top of its screen. | Not more than one. | `status-card` |
| `EmptyView`, `EmptySearchView` | `feature` | The list is empty, or the search found nothing. | | `empty` |
| `skeletonItems`, `SkeletonItem`, `SkeletonText`, `SkeletonTextField` | `ui.skeleton` | The layout is known and the data is not there yet. Match the real rows. | Not a spinner in place of a list. | `skeletons` |
| `KeyguardLoadingIndicator` | `ui` | Work without a layout to show. | | `loading` |
| `Badge` in `BadgedBox` | `androidx.compose.material3` | A count on an icon. | | `badges` |
| `BetaBadge` | `ui` | A feature that can still change. | | `badges` |
| `FlatTextFieldBadge` | `ui` | A short state with a color: verified, expired. | Not for a sentence. | `badges` |
| `SmartBadge` | `feature.home.vault.component` | A thing that belongs to a row, such as an attachment. | | `badges` |

## Foundations

| What | Import | Entry |
|---|---|---|
| Text styles and their roles | `MaterialTheme.typography` | `type-scale` |
| Color roles, `ok`, `warning`, `info`, `selectedContainer`, `badgeContainer` | `MaterialTheme.colorScheme`, `ui.theme` | `color-roles` |
| `Dimens` and corners | `ui.theme`, `MaterialTheme.shapes` | `spacing` |
| `screenMaxWidth` 768 dp, `screenMaxWidthCompact` 480 dp | `ui` | |
| `combineAlpha`, `MediumEmphasisAlpha`, `DisabledEmphasisAlpha` | `ui.theme`, `ui` | `type-scale` |

## Templates

Copy the source of the closest one from `TemplateCatalog.kt`, then compare with the real screen.

| Entry | Real screen |
|---|---|
| `template-list` | `WordlistListScreen` |
| `template-form` | `S3SettingsScreen` |
| `template-settings` | `SettingPaneContent` |
| `template-dialog` | `ConfirmationScreen` |
| `template-two-pane` | `WordlistsScreen` |
