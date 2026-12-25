import { expect, test } from "vitest";
import { Input } from "../src/input";

/** The sent messages as [type, events]. */
function recorder() {
  const sent: [number, number[][]][] = [];
  const input = new Input((frame) => {
    const view = new DataView(frame.buffer, frame.byteOffset, frame.byteLength);
    const events: number[][] = [];
    for (let at = 5; at < frame.length; at += 8) {
      events.push([view.getUint16(at), view.getUint16(at + 2), view.getInt32(at + 4)]);
    }
    sent.push([frame[0]!, events]);
    return true;
  });
  return { input, sent, take: () => sent.splice(0) };
}

test("a held key is pressed once and released once", () => {
  const { input, take } = recorder();
  input.keyDown(30);
  input.keyDown(30);
  input.keyUp(30);
  input.keyUp(30);
  input.keyUp(31);
  expect(take()).toEqual([[1, [[1, 30, 1]]], [1, [[1, 30, 0]]]]);
});

test("in absolute mode position, buttons and wheel go to the absolute pointer", () => {
  const { input, take } = recorder();
  input.moveTo([1, 2]);
  input.moveTo([3, 4]);
  input.flush();
  input.button(0x110, true, [5, 6]);
  input.button(0x110, false, null);
  input.wheel(0, -120);
  expect(take()).toEqual([
    [9, [[3, 0, 3], [3, 1, 4]]],
    [9, [[3, 0, 5], [3, 1, 6], [1, 0x110, 1]]],
    [9, [[1, 0x110, 0]]],
    [9, [[2, 11, -120], [2, 8, -1]]],
  ]);
});

test("a pointer move waiting for its frame goes out before what follows", () => {
  const { input, take } = recorder();
  input.moveTo([7, 8]);
  input.button(0x112, true, null);
  expect(take()).toEqual([[9, [[3, 0, 7], [3, 1, 8]]], [9, [[1, 0x112, 1]]]]);
});

test("in relative mode movement, buttons and wheel go to the mouse, without losing fractions", () => {
  const { input, take } = recorder();
  input.setMode("relative");
  input.moveBy(0.6, -2);
  input.flush();
  input.moveBy(0.6, 0);
  input.flush();
  input.moveTo([1, 1]);
  input.button(0x111, true, [1, 1]);
  expect(take()).toEqual([
    [1, [[2, 1, -2]]],
    [1, [[2, 0, 1]]],
    [1, [[1, 0x111, 1]]],
  ]);
});

test("small wheel movements add up to whole notches", () => {
  const { input, take } = recorder();
  input.wheel(50, 0.5);
  input.wheel(50, 0.5);
  input.wheel(50, 0);
  input.wheel(-200, 0);
  expect(take()).toEqual([
    [9, [[2, 12, 50]]],
    [9, [[2, 12, 50], [2, 11, 1]]],
    [9, [[2, 12, 50], [2, 6, 1]]],
    [9, [[2, 12, -200], [2, 6, -1]]],
  ]);
});

test("changing the mode releases buttons on the device they were pressed on", () => {
  const { input, take } = recorder();
  input.button(0x110, true, null);
  input.keyDown(29);
  take();
  input.setMode("relative");
  expect(take()).toEqual([[9, [[1, 0x110, 0]]]]);
  input.button(0x111, true, null);
  take();
  input.setMode("absolute");
  expect(take()).toEqual([[1, [[1, 0x111, 0]]]]);
});

test("releaseAll lets go of everything, at most 64 events per message", () => {
  const { input, sent, take } = recorder();
  for (let code = 1; code <= 70; code++) input.keyDown(code);
  input.button(0x110, true, null);
  input.moveTo([1, 1]);
  take();
  input.releaseAll();
  // The waiting move first: a drag ends where the pointer was.
  expect(sent.map(([type, events]) => [type, events.length])).toEqual([[9, 2], [9, 1], [1, 64], [1, 6]]);
  expect(sent.slice(1).flatMap(([, events]) => events).every((event) => event[2] === 0)).toBe(true);
  take();
  input.releaseAll();
  input.flush();
  expect(take()).toEqual([]);
});

test("a key that did not go out is not held", () => {
  let open = false;
  const sent: Uint8Array[] = [];
  const input = new Input((frame) => open && (sent.push(frame), true));
  input.keyDown(30);
  open = true;
  input.keyUp(30);
  expect(sent).toEqual([]);
});

test("a tap presses in order and releases in reverse, one event per message", () => {
  const { input, take } = recorder();
  input.tap([29, 56, 111]);
  expect(take()).toEqual(
    [[29, 1], [56, 1], [111, 1], [111, 0], [56, 0], [29, 0]].map(([code, value]) => [1, [[1, code, value]]]),
  );
});

test("a tap starts with nothing held", () => {
  const { input, take } = recorder();
  input.keyDown(29);
  take();
  input.tap([15]);
  expect(take().map(([, events]) => events[0])).toEqual([[1, 29, 0], [1, 15, 1], [1, 15, 0]]);
});

test("a click is a press and a release at the point", () => {
  const { input, take } = recorder();
  input.click(0x111, [9, 9]);
  expect(take()).toEqual([
    [9, [[3, 0, 9], [3, 1, 9], [1, 0x111, 1]]],
    [9, [[1, 0x111, 0]]],
  ]);
});

test("a button with a position replaces a waiting move", () => {
  const { input, take } = recorder();
  input.moveTo([1, 1]);
  input.button(0x110, true, [2, 2]);
  expect(take()).toEqual([[9, [[3, 0, 2], [3, 1, 2], [1, 0x110, 1]]]]);
  expect(input.dragging).toBe(true);
});
