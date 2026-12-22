import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { delayFor, Retry } from "../src/reconnect";

beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());

test("the delays are 1, 2, 5 and then 5 seconds", () => {
  expect([0, 1, 2, 3, 20].map(delayFor)).toEqual([1000, 2000, 5000, 5000, 5000]);
});

function retry() {
  const state = { runs: 0, visible: true };
  const value = new Retry(() => state.runs++, () => state.visible);
  return { state, value };
}

test("each retry waits longer, until a connection lasts", () => {
  const { state, value } = retry();
  value.schedule();
  vi.advanceTimersByTime(999);
  expect(state.runs).toBe(0);
  vi.advanceTimersByTime(1);
  expect(state.runs).toBe(1);
  // A connection that drops at once does not start over.
  value.connected();
  vi.advanceTimersByTime(3000);
  value.schedule();
  vi.advanceTimersByTime(1999);
  expect(state.runs).toBe(1);
  vi.advanceTimersByTime(1);
  expect(state.runs).toBe(2);
  value.connected();
  vi.advanceTimersByTime(10000);
  value.schedule();
  vi.advanceTimersByTime(1000);
  expect(state.runs).toBe(3);
});

test("a hidden page retries when it is shown again", () => {
  const { state, value } = retry();
  state.visible = false;
  value.schedule();
  vi.advanceTimersByTime(60000);
  expect(state.runs).toBe(0);
  state.visible = true;
  value.visibilityChanged();
  expect(state.runs).toBe(1);
  value.visibilityChanged();
  expect(state.runs).toBe(1);
});

test("cancel stops the retry", () => {
  const { state, value } = retry();
  value.schedule();
  value.cancel();
  vi.advanceTimersByTime(10000);
  value.visibilityChanged();
  expect(state.runs).toBe(0);
});
