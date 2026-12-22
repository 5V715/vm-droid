import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { Input } from "../src/input";
import { MOVE_INTERVAL_MS } from "../src/pace";
import { EV_KEY, EV_REL } from "../src/wire";

beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());

/** What is sent, with its time: the message type and its events. */
function recorder() {
  const sent: { at: number; type: number; events: number[][] }[] = [];
  const start = performance.now();
  const input = new Input((frame) => {
    const view = new DataView(frame.buffer);
    const events: number[][] = [];
    for (let at = 5; at + 8 <= frame.length; at += 8) {
      events.push([view.getUint16(at), view.getUint16(at + 2), view.getInt32(at + 4)]);
    }
    sent.push({ at: performance.now() - start, type: frame[0]!, events });
    return true;
  });
  const move = (x: number) => {
    input.moveTo([x, x]);
    input.moveSoon();
  };
  return { input, sent, move };
}

const position = (x: number) => [[3, 0, x], [3, 1, x]];

test("the limit is 250 moves per second", () => {
  expect(MOVE_INTERVAL_MS).toBe(4);
});

test("a move after a pause goes at once", () => {
  const { sent, move } = recorder();
  move(1);
  expect(sent).toEqual([{ at: 0, type: 9, events: position(1) }]);
  vi.advanceTimersByTime(100);
  move(2);
  expect(sent.length).toBe(2);
});

test("1000 moves in a second become about 250 messages, never closer than 4 ms, and the last one arrives", () => {
  const { sent, move } = recorder();
  for (let at = 0; at < 1000; at++) {
    move(at);
    vi.advanceTimersByTime(1);
  }
  vi.advanceTimersByTime(MOVE_INTERVAL_MS);
  expect(sent.length).toBeGreaterThanOrEqual(249);
  expect(sent.length).toBeLessThanOrEqual(251);
  expect(sent.slice(1).every(({ at }, index) => at - sent[index]!.at >= MOVE_INTERVAL_MS)).toBe(true);
  expect(sent.at(-1)!.events).toEqual(position(999));
});

test("nothing is sent while nothing moves", () => {
  const { sent, move } = recorder();
  move(1);
  vi.advanceTimersByTime(1);
  move(2);
  vi.advanceTimersByTime(10_000);
  expect(sent.map(({ at }) => at)).toEqual([0, 4]);
  expect(vi.getTimerCount()).toBe(0);
});

test("a click, a key or the wheel right after a move does not wait, and goes after it", () => {
  for (const act of [
    (input: Input) => input.button(0x110, true, null),
    (input: Input) => input.keyDown(30),
    (input: Input) => input.wheel(0, 120),
    (input: Input) => input.text("a"),
  ]) {
    const { input, sent, move } = recorder();
    move(1);
    vi.advanceTimersByTime(1);
    move(2);
    act(input);
    expect(sent.map(({ at }) => at)).toEqual([0, 1, 1]);
    expect(sent[1]!.events).toEqual(position(2));
    // And the limit counts from that move.
    vi.advanceTimersByTime(1);
    move(3);
    vi.advanceTimersByTime(100);
    expect([sent.length, sent[3]!.at]).toEqual([4, 5]);
  }
});

test("a tap lets go of held keys only after a waiting move", () => {
  const { input, sent, move } = recorder();
  input.keyDown(30);
  move(1);
  move(2);
  sent.splice(0);
  input.tap([15]);
  expect(sent.map(({ events }) => events)).toEqual(
    [position(2), [[EV_KEY, 30, 0]], [[EV_KEY, 15, 1]], [[EV_KEY, 15, 0]]],
  );
});

test("a click with its own position carries it", () => {
  const { input, sent, move } = recorder();
  move(1);
  move(2);
  input.button(0x110, true, [3, 3]);
  vi.advanceTimersByTime(100);
  expect(sent.slice(1).map(({ events }) => events)).toEqual([[...position(3), [EV_KEY, 0x110, 1]]]);
});

test("with the pointer locked, what moves between two messages is added up", () => {
  const { input, sent } = recorder();
  input.setMode("relative");
  for (let step = 0; step < 1000; step++) {
    input.moveBy(1, -0.5);
    input.moveSoon();
    vi.advanceTimersByTime(1);
  }
  vi.advanceTimersByTime(MOVE_INTERVAL_MS);
  const sum = (code: number) => sent.flatMap(({ events }) => events)
    .filter((event) => event[0] === EV_REL && event[1] === code).reduce((total, event) => total + event[2]!, 0);
  expect([sum(0), sum(1)]).toEqual([1000, -500]);
  expect(sent.length).toBeLessThanOrEqual(251);
});

test("a button that is let go by losing the page is let go where the pointer was", () => {
  const { input, sent, move } = recorder();
  input.button(0x110, true, [1, 1]);
  move(2);
  input.releaseAll();
  expect(sent.slice(1).map(({ events }) => events)).toEqual([position(2), [[EV_KEY, 0x110, 0]]]);
});

test("a clock that stands still, as some browsers make it, holds no move back", () => {
  const { sent, move } = recorder();
  const now = performance.now();
  vi.spyOn(performance, "now").mockReturnValue(now);
  move(1);
  move(2);
  vi.advanceTimersByTime(MOVE_INTERVAL_MS);
  expect(sent.at(-1)!.events).toEqual(position(2));
  vi.restoreAllMocks();
});
