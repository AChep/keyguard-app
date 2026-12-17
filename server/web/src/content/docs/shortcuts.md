---
title: Keyboard shortcuts
description: "Global, Quick search and in-app keyboard shortcuts for the desktop app."
section: reference
type: reference
order: 30
platforms: [linux, macos, windows]
related: [quick-search, search, lock-and-unlock]
---

## Global shortcuts

Global shortcuts work in any app while Keyguard is running. On Linux, they need an X11 session. To change or turn off these shortcuts, open **Settings > Behavior > Keyboard shortcuts**.

In **Settings > Behavior** enable **Launch Keyguard at login** to start the app when you sign in.
**Start in background at login** keeps the main window closed. You can also pass
`--background` to the desktop launcher. Open Keyguard normally to reveal the window.
On Linux without a StatusNotifierItem tray, the window opens after 10 seconds.

| Linux and Windows | macOS | Action |
| :---------------- | :---- | :----- |
| Ctrl+Shift+Space | Cmd+Option+\\ | Open Quick search |
| Ctrl+Shift+L | Cmd+Shift+L | Lock the vault |

On macOS 26 and earlier, Quick search opens with Cmd+Shift+Space.

### Quick search

| Linux and Windows | macOS | Action |
| :---------------- | :---- | :----- |
| Up or Down | Up or Down | Select the previous or next result |
| Tab or Shift+Tab | Tab or Shift+Tab | Select the next or previous action |
| Enter | Enter | Run the selected action, or the first copy action. Quick search stays open. |
| Esc | Esc | Clear the search field, or close Quick search |
| Ctrl+Alt+F | Cmd+Option+F | Clear and focus the search field |
| Ctrl+C | Cmd+C | Copy the username or other main field |
| Ctrl+Shift+C | Cmd+Shift+C | Copy the password, card security code or private key |
| Ctrl+Alt+C | Cmd+Option+C | Copy the one-time password |
| Ctrl+Shift+F | Cmd+Shift+F | Open the website |

Auto-type types into the app you used before opening Quick search. See
[Auto-type a login](/docs/quick-search/#auto-type-a-login).

| Windows | macOS | Action |
| :------ | :---- | :----- |
| Ctrl+T | Cmd+T | Type the username, Tab, then the password |
| Ctrl+Shift+T | Cmd+Shift+T | Choose what to type: 1 for the username, 2 for the password, 3 for the one-time password |

## Local shortcuts

### App-wide shortcuts

| Linux and Windows | macOS | Action |
| :---------------- | :---- | :----- |
| Esc | Esc | Close a popup, clear the search field, or go back |
| Ctrl+Alt+F | Cmd+Option+F | Clear and focus the search field |
| Ctrl+N | Cmd+N | Create an item in the vault list, or a send in the send list |
| Ctrl+S or Ctrl+Enter | Cmd+S or Cmd+Return | Save the item, environment or send you're creating or editing |
| Ctrl+1 to Ctrl+9 | Cmd+1 to Cmd+9 | Open the navigation item with that number. Hold Ctrl or Cmd to show the numbers. |

## Item view

| Linux and Windows | macOS | Action |
| :---------------- | :---- | :----- |
| Ctrl+C | Cmd+C | Copy the username or other main field |
| Ctrl+Shift+C | Cmd+Shift+C | Copy the password, card security code or private key |
| Ctrl+Alt+C | Cmd+Option+C | Copy the one-time password |
| Ctrl+Shift+F | Cmd+Shift+F | Open the first URI, or its URL override |
| Ctrl+R | Cmd+R | Reveal or conceal hidden fields |
| Ctrl+E | Cmd+E | Edit the item |
| Delete | Delete | Move the item to the trash, or delete it |
| Ctrl+Delete | Cmd+Delete | Delete the item |

## Send view

| Linux and Windows | macOS | Action |
| :---------------- | :---- | :----- |
| Ctrl+C | Cmd+C | Copy the public URL |
| Ctrl+Shift+F | Cmd+Shift+F | Open the public URL |
| Delete | Delete | Delete the send |
| Ctrl+Delete | Cmd+Delete | Delete the send |

## Generator

| Linux and Windows | macOS | Action |
| :---------------- | :---- | :----- |
| Ctrl+C | Cmd+C | Copy the value, or a generated key's fingerprint |
| Ctrl+R | Cmd+R | Generate a new value |
