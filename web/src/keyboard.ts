// What the browser reports about keys, turned into what is pressed in Linux. Where browsers and systems
// report something else than what the hands did, it is put right here.

import type { Input } from "./input";
import { linuxCode } from "./keys";

export interface KeyPress {
  code: string;
  key: string;
  repeat: boolean;
  timeStamp: number;
}

const codes = (...names: string[]) => names.map((name) => linuxCode(name)!);
const CONTROL_LEFT = linuxCode("ControlLeft")!;
const CONTROL_RIGHT = linuxCode("ControlRight")!;
const CAPS_LOCK = linuxCode("CapsLock")!;
const KEY_V = linuxCode("KeyV")!;
const META = codes("MetaLeft", "MetaRight");
const MODIFIERS = codes("ControlLeft", "ControlRight", "ShiftLeft", "ShiftRight", "AltLeft", "AltRight",
  "MetaLeft", "MetaRight");
/** Windows sends the Control that it adds to AltGr in the same instant. */
const ALTGR_MS = 10;

/** [mac] is whether the browser runs on macOS or iOS. */
export function keyboard(input: Input, mac: boolean) {
  /** When the left Control key went down. */
  let controlDownAt = 0;

  const press = (code: number) => {
    input.keyDown(code);
    input.keyUp(code);
  };
  const controlHeld = () => input.holds(CONTROL_LEFT) || input.holds(CONTROL_RIGHT);
  /** While Command is down, so that Linux does not take letting go of it for a tap of Super. */
  const noTap = () => {
    if (META.some((meta) => input.holds(meta)) && !controlHeld()) press(CONTROL_LEFT);
  };

  return {
    /** A paste's key is held back, though Command, if that was used, has reached Linux. */
    withhold: noTap,

    /** Ctrl+V in Linux, with [code] as the key that is V, whatever else is or is not held. */
    paste(code = KEY_V) {
      const control = !controlHeld();
      const command = META.filter((meta) => input.holds(meta));
      // Before Command goes, so that Linux does not take that for a tap of Super.
      if (control) input.keyDown(CONTROL_LEFT);
      for (const meta of command) input.keyUp(meta);
      input.keyUp(code);
      press(code);
      if (control) input.keyUp(CONTROL_LEFT);
      // Still held by the hand.
      for (const meta of command) input.keyDown(meta);
      noTap();
    },

    down(event: KeyPress) {
      const code = linuxCode(event.code);
      // Linux repeats held keys itself.
      if (event.repeat || code === undefined) return;
      // macOS reports CapsLock going on as a press and going off as a release, each one a whole press.
      if (mac && code === CAPS_LOCK) return press(code);
      // Windows reports AltGr as a left Control and a right Alt at once. Linux would read Ctrl+AltGr,
      // which types nothing, so the Control goes again.
      if (event.key === "AltGraph" && input.holds(CONTROL_LEFT) && event.timeStamp - controlDownAt < ALTGR_MS) {
        input.keyUp(CONTROL_LEFT);
      }
      if (code === CONTROL_LEFT) controlDownAt = event.timeStamp;
      // macOS reports no release of a key let go while Command is down: pressed again, it was let go.
      if (mac && META.some((meta) => input.holds(meta))) input.keyUp(code);
      input.keyDown(code);
    },

    up(event: KeyPress) {
      const code = linuxCode(event.code);
      if (code === undefined) return;
      if (mac && code === CAPS_LOCK) return press(code);
      input.keyUp(code);
      // Those releases that were not reported. Modifiers report theirs.
      if (mac && META.includes(code)) input.releaseKeys((held) => MODIFIERS.includes(held));
    },
  };
}
