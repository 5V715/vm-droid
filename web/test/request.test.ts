import { afterEach, expect, test, vi } from "vitest";
import { withTimeout } from "../src/request";

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

/** A request into a network that drops everything: it ends only if it is aborted. */
const silent = (_: string, init?: RequestInit) =>
  new Promise<Response>((_resolve, reject) => init!.signal!.addEventListener("abort", () => reject(new Error())));

test("a request that gets no answer is given up", async () => {
  const controller = new AbortController();
  const timeout = vi.spyOn(AbortSignal, "timeout").mockReturnValue(controller.signal);
  const result = withTimeout(silent, 5000)("/", { method: "HEAD" });
  expect(timeout).toHaveBeenCalledWith(5000);
  controller.abort();
  await expect(result).rejects.toThrow();
});

test("also in a browser without AbortSignal.timeout", async () => {
  vi.useFakeTimers();
  vi.stubGlobal("AbortSignal", {});
  let ended = false;
  const result = withTimeout(silent, 5000)("/").catch(() => (ended = true));
  await vi.advanceTimersByTimeAsync(4999);
  expect(ended).toBe(false);
  await vi.advanceTimersByTimeAsync(1);
  await result;
  expect(ended).toBe(true);
});
