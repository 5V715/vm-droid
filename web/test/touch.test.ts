import { expect, test } from "vitest";
import { Touches } from "../src/touch";

const move = (x: number, y: number) => ({ type: "move", x, y });

test("a tap left-clicks where it went down", () => {
  const touch = new Touches();
  expect(touch.down(1, 100, 100, 0)).toEqual([move(100, 100)]);
  expect(touch.move(1, 105, 103, 50)).toEqual([]);
  expect(touch.up(1, 300)).toEqual([{ type: "leftClick", x: 100, y: 100 }]);
});

test("a finger lifted after the tap time but before the long press does nothing", () => {
  const touch = new Touches();
  touch.down(1, 100, 100, 0);
  expect(touch.up(1, 400)).toEqual([]);
});

test("long press becomes a right click, a moved finger does not", () => {
  const still = new Touches();
  still.down(1, 100, 100, 0);
  expect(still.deadline()).toBe(500);
  expect(still.tick(499)).toEqual([]);
  expect(still.tick(500)).toEqual([{ type: "rightClick", x: 100, y: 100 }]);
  expect(still.deadline()).toBeNull();
  expect(still.tick(900)).toEqual([]);
  expect(still.up(1, 1000)).toEqual([]);

  const moved = new Touches();
  moved.down(1, 100, 100, 0);
  expect(moved.move(1, 120, 100, 100)).toEqual([move(120, 100)]);
  expect(moved.deadline()).toBeNull();
  expect(moved.tick(600)).toEqual([]);
  // Back to the start is still no tap.
  expect(moved.move(1, 100, 100, 150)).toEqual([move(100, 100)]);
  expect(moved.up(1, 200)).toEqual([]);
});

test("a timer that comes late does not turn a long press into nothing", () => {
  const touch = new Touches();
  touch.down(1, 10, 10, 0);
  expect(touch.up(1, 700)).toEqual([{ type: "rightClick", x: 10, y: 10 }]);
});

test("a finger that moves only after the long-press time has long pressed", () => {
  const touch = new Touches();
  touch.down(1, 10, 10, 0);
  expect(touch.move(1, 40, 10, 600)).toEqual([{ type: "rightClick", x: 10, y: 10 }, move(40, 10)]);
});

test("two fingers scroll by their average movement and never click", () => {
  const touch = new Touches();
  touch.down(1, 100, 100, 0);
  expect(touch.down(2, 200, 100, 20)).toEqual([]);
  expect(touch.deadline()).toBeNull();
  expect(touch.move(1, 100, 80, 40)).toEqual([{ type: "scroll", dx: 0, dy: -10 }]);
  expect(touch.move(2, 210, 80, 41)).toEqual([{ type: "scroll", dx: 5, dy: -10 }]);
  expect(touch.up(2, 60)).toEqual([]);
  // The finger that stays does not start to move the pointer.
  expect(touch.move(1, 0, 0, 80)).toEqual([]);
  expect(touch.up(1, 90)).toEqual([]);
  // The next one is a new gesture.
  touch.down(3, 5, 5, 100);
  expect(touch.up(3, 150)).toEqual([{ type: "leftClick", x: 5, y: 5 }]);
});

test("a cancelled finger does not click", () => {
  const touch = new Touches();
  touch.down(1, 10, 10, 0);
  touch.cancel(1);
  expect(touch.deadline()).toBeNull();
  expect(touch.up(1, 20)).toEqual([]);
});
