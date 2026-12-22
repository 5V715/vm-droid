import { expect, test } from "vitest";
import { Input } from "../src/input";
import { mouse } from "../src/mouse";
import { toAbs, toAbsClamped } from "../src/pointer";

/** A 1000 x 1000 element with a 1920 x 1080 picture: black above y = 218.75 and below 781.25. */
function pointing() {
  const sent: number[][][] = [];
  const input = new Input((frame) => {
    const view = new DataView(frame.buffer, frame.byteOffset);
    const events = [[frame[0]!]];
    for (let at = 5; at < frame.length; at += 8) events.push([view.getUint16(at + 2), view.getInt32(at + 4)]);
    sent.push(events);
    return true;
  });
  const box = { left: 0, top: 0, width: 1000, height: 1000 };
  const at = (y: number, button: number, buttons: number) => {
    mouse(input, { button, buttons, movementX: 0, movementY: 0 },
      (clamped) => (clamped ? toAbsClamped : toAbs)(500, y, box, 1920, 1080));
    input.flush();
    return sent.splice(0);
  };
  return { input, at };
}

test("a press in the black bar is nothing", () => {
  const { at } = pointing();
  expect(at(100, 0, 1)).toEqual([]);
  expect(at(100, -1, 1)).toEqual([]);
  expect(at(100, 0, 0)).toEqual([]);
});

test("a drag from the picture stays at its edge and is released there", () => {
  const { at } = pointing();
  expect(at(500, 0, 1)).toEqual([[[9], [0, 32768], [1, 32768], [0x110, 1]]]);
  expect(at(100, -1, 1)).toEqual([[[9], [0, 32768], [1, 0]]]);
  expect(at(100, 0, 0)).toEqual([[[9], [0, 32768], [1, 0], [0x110, 0]]]);
});

test("a second button that comes as a move is seen", () => {
  const { at } = pointing();
  at(500, 0, 1);
  expect(at(500, 2, 3).at(-1)).toEqual([[9], [0, 32768], [1, 32768], [0x111, 1]]);
  expect(at(500, 2, 1).at(-1)).toEqual([[9], [0, 32768], [1, 32768], [0x111, 0]]);
});

test("with the pointer locked there is no position and no black bar", () => {
  const { input, at } = pointing();
  input.setMode("relative");
  expect(at(100, 0, 1)).toEqual([[[1], [0x110, 1]]]);
});
