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
const CAPS_LOCK = linuxCode("CapsLock")!;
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

  return {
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
