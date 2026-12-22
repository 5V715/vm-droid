// A mouse's or pen's pointer event, turned into movement and buttons.

import { BTN_LEFT, BTN_MIDDLE, BTN_RIGHT, Input, Position } from "./input";

/** By MouseEvent.button, with its bit in MouseEvent.buttons. Others, such as "back", are not sent. */
const BUTTONS = [
  { code: BTN_LEFT, bit: 1 },
  { code: BTN_MIDDLE, bit: 4 },
  { code: BTN_RIGHT, bit: 2 },
];

export interface Pointing {
  button: number;
  buttons: number;
  movementX: number;
  movementY: number;
}

/** [locate] is the event's place in the picture: null beside it, or if [clamped] the nearest point. */
export function mouse(input: Input, event: Pointing, locate: (clamped: boolean) => Position) {
  // Only a drag that began on the picture follows the mouse beside it, held at the edge.
  if (input.mode === "relative") input.moveBy(event.movementX, event.movementY);
  else input.moveTo(locate(input.dragging));
  // A second button that goes down or up while one is held comes as a move, so look at every event.
  const button = BUTTONS[event.button];
  if (!button) return;
  const down = (event.buttons & button.bit) !== 0;
  const at = input.mode === "absolute" ? locate(!down) : null;
  // A press beside the picture is none.
  if (!down || at || input.mode === "relative") input.button(button.code, down, at);
}
