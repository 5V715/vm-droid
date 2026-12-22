import { expect, test } from "vitest";
import { canBuffer, setBuffer } from "../src/playout";

test("the target is set where the browser has it, in its unit", () => {
  const both = { jitterBufferTarget: null, playoutDelayHint: null };
  setBuffer(both, 0);
  expect(both).toEqual({ jitterBufferTarget: 0, playoutDelayHint: 0 });
  setBuffer(both, 40);
  expect(both).toEqual({ jitterBufferTarget: 40, playoutDelayHint: 0.04 });
  setBuffer(both, null);
  expect(both).toEqual({ jitterBufferTarget: null, playoutDelayHint: null });
  const old = { playoutDelayHint: null };
  setBuffer(old, 0);
  expect(old).toEqual({ playoutDelayHint: 0 });
});

test("a browser without them is left alone, and one that refuses does no harm", () => {
  const none = {};
  setBuffer(none, 0);
  expect(none).toEqual({});
  setBuffer(undefined, 0);
  const seen: unknown[] = [];
  const refusing = {
    get jitterBufferTarget() { return null; },
    set jitterBufferTarget(_: null) { throw new RangeError(); },
    get playoutDelayHint() { return null; },
    set playoutDelayHint(value: null) { seen.push(value); },
  };
  setBuffer(refusing, 0);
  expect(seen).toEqual([0]);
});

test("whether there is anything to set shows without touching it", () => {
  class Receiver { get jitterBufferTarget(): number { throw new TypeError("Illegal invocation"); } }
  expect(canBuffer(Receiver.prototype)).toBe(true);
  expect(canBuffer({ playoutDelayHint: null })).toBe(true);
  expect([canBuffer({}), canBuffer(undefined)]).toEqual([false, false]);
});
