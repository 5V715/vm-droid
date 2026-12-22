import { expect, test } from "vitest";
import { toAbs, toAbsClamped, wheelUnits } from "../src/pointer";

const box = { left: 0, top: 0, width: 1000, height: 1000 };

test("toAbs handles letterboxing", () => {
  expect(toAbs(500, 500, box, 1920, 1080)).toEqual([32768, 32768]);
  expect(toAbs(500, 100, box, 1920, 1080)).toBeNull();
  expect(toAbs(500, 900, box, 1920, 1080)).toBeNull();
  // The picture is 1000 x 562.5, from y = 218.75.
  expect(toAbs(0, 218.75, box, 1920, 1080)).toEqual([0, 0]);
  expect(toAbs(1000, 781.25, box, 1920, 1080)).toEqual([65535, 65535]);
});

test("toAbs handles bars at the sides and a moved element", () => {
  const moved = { left: 10, top: 20, width: 2000, height: 1000 };
  expect(toAbs(1010, 520, moved, 1000, 1000)).toEqual([32768, 32768]);
  expect(toAbs(100, 520, moved, 1000, 1000)).toBeNull();
});

test("there is no position before there is a picture", () => {
  expect(toAbs(500, 500, box, 0, 0)).toBeNull();
  expect(toAbsClamped(500, 500, box, 0, 0)).toBeNull();
});

test("a drag into the black bar stays at the picture's edge", () => {
  expect(toAbsClamped(-50, 100, box, 1920, 1080)).toEqual([0, 0]);
  expect(toAbsClamped(2000, 990, box, 1920, 1080)).toEqual([65535, 65535]);
});

test("wheel deltas become 1/120 steps with Linux's signs", () => {
  // Down in the browser is positive, up in Linux is positive.
  expect(wheelUnits(0, 100, 0)).toEqual([0, -120]);
  expect(wheelUnits(100, -50, 0)).toEqual([120, 60]);
  // Lines, as Firefox reports a mouse wheel.
  expect(wheelUnits(0, 3, 1)).toEqual([0, -120]);
  expect(wheelUnits(0, 1, 2)).toEqual([0, -360]);
});
