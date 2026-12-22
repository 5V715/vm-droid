// Keyboard, mouse and fingers on the picture, handed to Input.

import { BTN_LEFT, BTN_MIDDLE, BTN_RIGHT, Input, Position } from "./input";
import { linuxCode } from "./keys";
import { toAbs, toAbsClamped, wheelUnits } from "./pointer";
import { TouchAction, Touches } from "./touch";

/** By MouseEvent.button, with its bit in MouseEvent.buttons. Others, such as "back", are not sent. */
const BUTTONS = [
  { code: BTN_LEFT, bit: 1 },
  { code: BTN_MIDDLE, bit: 4 },
  { code: BTN_RIGHT, bit: 2 },
];
/** Wheel units for each pixel that two fingers move: a step for every 60. */
const SCROLL_PER_PIXEL = 2;

const CONTROL_LEFT = linuxCode("ControlLeft")!;
const META = [linuxCode("MetaLeft")!, linuxCode("MetaRight")!];

export function bindScreen(video: HTMLVideoElement, input: Input, pressed: () => void) {
  const touches = new Touches();
  let longPress: ReturnType<typeof setTimeout> | undefined;
  let frame = 0;
  /** When the left Control key went down. */
  let controlDownAt = 0;

  const position = (event: { clientX: number; clientY: number }, clamped: boolean): Position =>
    (clamped ? toAbsClamped : toAbs)(
      event.clientX, event.clientY, video.getBoundingClientRect(), video.videoWidth, video.videoHeight,
    );
  /** At most one pointer message for each frame of the display. */
  const flushSoon = () => {
    frame ||= requestAnimationFrame(() => {
      frame = 0;
      input.flush();
    });
  };

  const touched = (actions: TouchAction[]) => {
    for (const action of actions) {
      if (action.type === "scroll") {
        // The content follows the fingers.
        input.wheel(-action.dx * SCROLL_PER_PIXEL, action.dy * SCROLL_PER_PIXEL);
        continue;
      }
      const at = position({ clientX: action.x, clientY: action.y }, false);
      if (!at && input.mode === "absolute") continue;
      if (action.type === "move") {
        input.moveTo(at);
        flushSoon();
      } else {
        input.click(action.type === "leftClick" ? BTN_LEFT : BTN_RIGHT, at);
      }
    }
    clearTimeout(longPress);
    const deadline = touches.deadline();
    if (deadline !== null) {
      longPress = setTimeout(() => touched(touches.tick(performance.now())), deadline - performance.now());
    }
  };

  const mouse = (event: PointerEvent) => {
    // Only a drag that began on the picture follows the mouse beside it, held at the edge.
    if (input.mode === "relative") input.moveBy(event.movementX, event.movementY);
    else input.moveTo(position(event, input.dragging));
    // A second button that goes down or up while one is held comes as a move, so look at every event.
    const button = BUTTONS[event.button];
    if (button) {
      const down = (event.buttons & button.bit) !== 0;
      const at = input.mode === "absolute" ? position(event, !down) : null;
      // A press beside the picture is none.
      if (!down || at || input.mode === "relative") input.button(button.code, down, at);
    }
    flushSoon();
  };

  video.addEventListener("pointerdown", (event) => {
    // No text selection, scrolling or paste with the middle button.
    event.preventDefault();
    pressed();
    if (event.pointerType === "touch") {
      video.setPointerCapture(event.pointerId);
      touched(touches.down(event.pointerId, event.clientX, event.clientY, performance.now()));
      return;
    }
    video.focus();
    if (input.mode === "absolute") video.setPointerCapture(event.pointerId);
    mouse(event);
  });
  video.addEventListener("pointermove", (event) => {
    if (event.pointerType !== "touch") return mouse(event);
    touched(touches.move(event.pointerId, event.clientX, event.clientY, performance.now()));
  });
  video.addEventListener("pointerup", (event) => {
    if (event.pointerType !== "touch") return mouse(event);
    touched(touches.up(event.pointerId, performance.now()));
  });
  video.addEventListener("pointercancel", (event) => {
    if (event.pointerType !== "touch") return input.releaseButtons();
    touches.cancel(event.pointerId);
    touched([]);
  });
  video.addEventListener("lostpointercapture", (event) => {
    if (event.pointerType !== "touch" && input.mode === "absolute") input.releaseButtons();
  });
  for (const type of ["contextmenu", "auxclick", "mousedown", "mouseup", "dragstart"]) {
    video.addEventListener(type, (event) => event.preventDefault());
  }
  video.addEventListener("wheel", (event) => {
    event.preventDefault();
    input.wheel(...wheelUnits(event.deltaX, event.deltaY, event.deltaMode));
  }, { passive: false });

  video.addEventListener("keydown", (event) => {
    event.preventDefault();
    // Linux repeats held keys itself.
    const code = linuxCode(event.code);
    if (event.repeat || code === undefined) return;
    // Windows reports AltGr as a left Control and a right Alt at once. Linux would read Ctrl+AltGr,
    // which types nothing, so the Control goes again.
    if (event.key === "AltGraph" && input.holds(CONTROL_LEFT) && event.timeStamp - controlDownAt < 10) {
      input.keyUp(CONTROL_LEFT);
    }
    if (code === CONTROL_LEFT) controlDownAt = event.timeStamp;
    input.keyDown(code);
  });
  video.addEventListener("keyup", (event) => {
    event.preventDefault();
    const code = linuxCode(event.code);
    if (code === undefined) return;
    // macOS reports no release of keys that were let go while Command was down.
    if (META.includes(code) && /Mac|iPhone|iPad/.test(navigator.userAgent)) input.releaseKeys();
    else input.keyUp(code);
  });

  return {
    /** Lets go of everything, when the page loses the keyboard. */
    release() {
      clearTimeout(longPress);
      touches.reset();
      input.releaseAll();
    },
  };
}
