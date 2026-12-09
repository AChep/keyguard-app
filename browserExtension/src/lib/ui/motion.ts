// Animations that play once, as an element shows or leaves. A CSS animation
// starts over each time the browser rebuilds the element's style: Safari does
// that on each resize of the popup, which it resizes again as an animation
// ends, so CSS animations looped there. An animation of the Web Animations API
// runs apart from the element's style.
import type { Attachment } from "svelte/attachments";

/** --ease-emphasized-decelerate and --ease-emphasized-accelerate of ./theme.css. */
const EASE_EMPHASIZED_DECELERATE = "cubic-bezier(0.05, 0.7, 0.1, 1)";
const EASE_EMPHASIZED_ACCELERATE = "cubic-bezier(0.3, 0, 0.8, 0.15)";

/** Plays [keyframes] once; not with reduced motion, as ./theme.css. A removed element's animation stops. */
function play(keyframes: Keyframe[], options: KeyframeAnimationOptions): Attachment<HTMLElement> {
  return (element) => {
    if (matchMedia("(prefers-reduced-motion: reduce)").matches) return;
    const animation = element.animate(keyframes, options);
    return () => animation.cancel();
  };
}

/** Animates the element from [from] to its own style over [duration] milliseconds. */
export const enter = (from: Keyframe, duration: number) =>
  play([from, {}], { duration, easing: EASE_EMPHASIZED_DECELERATE });

/** Animates the element from its own style to [to] over [duration] milliseconds, and keeps it there. */
export const exit = (to: Keyframe, duration: number) =>
  play([{}, to], { duration, easing: EASE_EMPHASIZED_ACCELERATE, fill: "forwards" });
