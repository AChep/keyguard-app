import { mount } from "svelte";
import { browser } from "wxt/browser";
import type { ObservableStorageArea } from "../../src/lib/options/store";
import { followTheme } from "../../src/lib/ui/storedTheme";
import { localizePage } from "../../src/lib/ui/pageLocale";
import "../../src/lib/ui/theme.css";
import App from "./App.svelte";

if (window === window.top) {
  localizePage(document);
  if (import.meta.env.FIREFOX) followTheme(window, browser.storage.local as unknown as ObservableStorageArea);
  mount(App, { target: document.getElementById("app")! });
}
