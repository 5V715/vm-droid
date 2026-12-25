// Keyboard, mouse and fingers on the picture, handed to Input.

import { PageClipboard, pasteKeys } from "./clipboard";
import { BTN_LEFT, BTN_RIGHT, Input, Position } from "./input";
import { keyboard } from "./keyboard";
import { hasRawMoves, latest, mouse, moved, pressed } from "./mouse";
import { toAbs, toAbsClamped, wheelUnits } from "./pointer";
import { TouchAction, Touches } from "./touch";

/** Wheel units for each pixel that two fingers move: a step for every 60. */
const SCROLL_PER_PIXEL = 2;

export interface Page {
  /** The picture was pressed. */
  pressed(): void;
  /** Whether the desktop is what the page shows, and so takes the keyboard. */
  active(): boolean;
}

export function bindScreen(video: HTMLVideoElement, input: Input, page: Page, clipboard: PageClipboard) {
  const mac = /Mac|iPhone|iPad/.test(navigator.userAgent);
  const keys = pasteKeys(keyboard(input, mac), clipboard, mac);
  const touches = new Touches();
  let longPress: ReturnType<typeof setTimeout> | undefined;

  const position = (event: { clientX: number; clientY: number }, clamped: boolean): Position =>
    (clamped ? toAbsClamped : toAbs)(
      event.clientX, event.clientY, video.getBoundingClientRect(), video.videoWidth, video.videoHeight,
    );
  const rawMoves = hasRawMoves(video);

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
        input.moveSoon();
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

  const pointed = (event: PointerEvent, handle = mouse) => {
    const at = latest(event);
    handle(input, event, (clamped) => position(at, clamped));
    input.moveSoon();
  };

  video.addEventListener("pointerdown", (event) => {
    // No text selection, scrolling or paste with the middle button.
    event.preventDefault();
    page.pressed();
    if (event.pointerType === "touch") {
      video.setPointerCapture(event.pointerId);
      touched(touches.down(event.pointerId, event.clientX, event.clientY, performance.now()));
      return;
    }
    if (page.active()) video.focus();
    if (input.mode === "absolute") video.setPointerCapture(event.pointerId);
    pointed(event);
  });
  if (rawMoves) {
    // As they happen, while pointermove waits for the next frame of the display.
    video.addEventListener("pointerrawupdate", (event) => {
      if ((event as PointerEvent).pointerType !== "touch") pointed(event as PointerEvent, moved);
    });
  }
  video.addEventListener("pointermove", (event) => {
    // The movement has come already with the raw moves, but a second button comes only here.
    if (event.pointerType !== "touch") return pointed(event, rawMoves ? pressed : mouse);
    touched(touches.move(event.pointerId, event.clientX, event.clientY, performance.now()));
  });
  video.addEventListener("pointerup", (event) => {
    if (event.pointerType !== "touch") return pointed(event);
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
    input.wheel(...wheelUnits(event));
  }, { passive: false });

  video.addEventListener("keydown", (event) => {
    // While something else is shown, Tab, F5 and the like are the browser's.
    if (!page.active()) return;
    if (!event.repeat) void clipboard.sync();
    if (keys.down(event)) event.preventDefault();
  });
  video.addEventListener("keyup", (event) => {
    if (!page.active()) return;
    event.preventDefault();
    keys.up(event);
  });

  document.addEventListener("paste", (event) => {
    // A paste into the on-screen keyboard's field is typed by it.
    if (!page.active() || event.target instanceof HTMLInputElement) return;
    event.preventDefault();
    keys.pasted(event.clipboardData?.getData("text/plain") ?? "");
  });

  return {
    /** Lets go of everything, when the page loses the keyboard. */
    release() {
      clearTimeout(longPress);
      touches.reset();
      keys.release();
      input.releaseAll();
    },
  };
}
