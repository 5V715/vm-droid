import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { Client } from "../src/client";
import type { LinkEvents } from "../src/stream";

beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());

function client() {
  const state = { visible: true, reachable: true };
  const links: { events: LinkEvents; closed: boolean }[] = [];
  const shown: unknown[] = [];
  const value = new Client(
    (events) => {
      const link = { events, closed: false };
      links.push(link);
      return { send: () => true, close: () => { link.closed = true; }, stats: async () => null };
    },
    async () => state.reachable,
    {
      connecting: (text) => shown.push(["connecting", text]),
      login: () => shown.push(["login"]),
      streaming: () => shown.push(["streaming"]),
      failed: (message) => shown.push(["failed", message]),
      video: () => {},
    },
    () => state.visible,
  );
  return { value, links, shown, state };
}

test("a refused socket while the phone answers shows the login", async () => {
  const { value, links, shown } = client();
  value.start();
  links[0]!.events.closed(false);
  await vi.advanceTimersByTimeAsync(60000);
  expect(shown).toEqual([["connecting", "Connecting"], ["login"]]);
  expect(links.length).toBe(1);
});

test("an unreachable phone is tried again", async () => {
  const { value, links, shown, state } = client();
  state.reachable = false;
  value.start();
  links[0]!.events.closed(false);
  await vi.advanceTimersByTimeAsync(1000);
  expect(links.length).toBe(2);
  expect(shown.at(-1)).toEqual(["connecting", "No connection to the phone. Trying again."]);
});

test("a dropped connection is opened again and old events are ignored", async () => {
  const { value, links, shown } = client();
  value.start();
  links[0]!.events.channelOpen();
  expect(value.send(new Uint8Array())).toBe(true);
  links[0]!.events.closed(true);
  expect(value.send(new Uint8Array())).toBe(false);
  await vi.advanceTimersByTimeAsync(1000);
  expect(links.length).toBe(2);
  links[0]!.events.error("stale");
  expect(shown.map((entry) => (entry as string[])[0])).toEqual(
    ["connecting", "streaming", "connecting"],
  );
});

test("an error from the phone stops until the person tries again", async () => {
  const { value, links, shown } = client();
  value.start();
  links[0]!.events.error("This phone offers no hardware H.264 encoder.");
  await vi.advanceTimersByTimeAsync(60000);
  value.visibilityChanged();
  expect(links.length).toBe(1);
  expect(links[0]!.closed).toBe(true);
  expect(shown.at(-1)).toEqual(["failed", "This phone offers no hardware H.264 encoder."]);
  value.start();
  expect(links.length).toBe(2);
});

test("stop closes the link and ends the retries", async () => {
  const { value, links, shown, state } = client();
  state.reachable = false;
  value.start();
  links[0]!.events.closed(false);
  value.stop();
  await vi.advanceTimersByTimeAsync(60000);
  expect(links.length).toBe(1);
  value.start();
  value.stop();
  expect(links[1]!.closed).toBe(true);
  expect(shown.filter((entry) => (entry as string[])[0] === "login")).toEqual([]);
});
