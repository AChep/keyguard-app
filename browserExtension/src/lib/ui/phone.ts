import { t } from "../i18n";
import type { MenuPhoneStatus } from "../page/messages";

/** Keep a URL or duration left-to-right inside a translated sentence. */
export function isolated(value: string) {
  return "\u2066" + value + "\u2069";
}

/** Label the actual limiting deadline. A short grant can expire before the review window. */
export function phoneTimer(seconds: number, deadline: MenuPhoneStatus["deadline"] | "code") {
  const time = isolated(Math.floor(seconds / 60) + ":" + String(seconds % 60).padStart(2, "0"));
  switch (deadline) {
    case "code":
      return t("browser_extension_phone_code_timer", time);
    case "review":
      return t("browser_extension_phone_review_timer", time);
    case "access":
      return t("browser_extension_phone_access_timer", time);
    default:
      return t("browser_extension_phone_setup_timer", time);
  }
}
