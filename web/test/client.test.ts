import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { Client, type Others } from "../src/client";
import type { LinkEvents } from "../src/stream";

beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());

function client(others?: Others) {
  const state = { visible: true, reachable: true };
  const links: { events: LinkEvents; closed: boolean }[] = [];
  const shown: unknown[] = [];
  const sounds: unknown[] = [];
  const tracks: unknown[] = [];
  /** For each end of a connection, whether its link was closed by then. */
  const ends: unknown[] = [];
  const value = new Client(
    (events) => {
      const link = { events, closed: false };
      links.push(link);
      return { send: () => true, close: () => { link.closed = true; }, stats: async () => null, rebuffer: () => {}, microphone: async (track) => void tracks.push(track) };
    },
    async () => state.reachable,
    {
      connecting: (text) => shown.push(["connecting", text]),
      login: () => shown.push(["login"]),
      streaming: () => shown.push(["streaming"]),
      message: () => {},
      failed: (message) => shown.push(["failed", message]),
      video: () => {},
      sound: (stream) => sounds.push(stream),
      noSound: () => sounds.push("no sound"),
      disconnected: () => ends.push(links.at(-1)?.closed),
    },
    () => state.visible,
    others,
  );
  return { value, links, shown, sounds, tracks, ends, state };
}

test("a refused socket while the phone answers shows the login", async () => {
  const { value, links, shown } = client();
  value.start();
  links[0]!.events.closed(false);
  await vi.advanceTimersByTimeAsync(0);
  // Once more, at once: the network may only just have come back.
  expect(links.length).toBe(2);
  expect(shown).toEqual([["connecting", "Connecting"]]);
  links[1]!.events.closed(false);
  await vi.advanceTimersByTimeAsync(60000);
  expect(shown).toEqual([["connecting", "Connecting"], ["login"]]);
  expect(links.length).toBe(2);
});

test("a network that returns between the socket and the question does not ask for a code", async () => {
  const { value, links, shown } = client();
  value.start();
  // The socket failed without a network, but by the time the phone is asked, it is back: it answers.
  links[0]!.events.closed(false);
  await vi.advanceTimersByTimeAsync(0);
  links[1]!.events.opened();
  links[1]!.events.channelOpen();
  expect(shown.map((entry) => (entry as string[])[0])).toEqual(["connecting", "streaming"]);
  // And the next drop gets its second look again.
  links[1]!.events.closed(true);
  await vi.advanceTimersByTimeAsync(1000);
  links[2]!.events.closed(false);
  await vi.advanceTimersByTimeAsync(0);
  expect(links.length).toBe(4);
  expect(shown.map((entry) => (entry as string[])[0])).not.toContain("login");
});

test("a connection that never came up is not called lost", async () => {
  const { value, links, shown } = client();
  value.start();
  links[0]!.events.opened();
  links[0]!.events.closed(true);
  expect(shown.at(-1)).toEqual(["connecting", "Could not connect to the phone. Trying again."]);
  await vi.advanceTimersByTimeAsync(1000);
  links[1]!.events.channelOpen();
  links[1]!.events.closed(true);
  expect(shown.at(-1)).toEqual(["connecting", "Connection lost. Trying again."]);
});

/** Two windows' ends of a BroadcastChannel, which does not hear itself. */
function channels() {
  const make = (): Others => ({ postMessage: () => {}, onmessage: null });
  const one = make();
  const two = make();
  const queue: (() => void)[] = [];
  one.postMessage = (data) => queue.push(() => two.onmessage?.({ data }));
  two.postMessage = (data) => queue.push(() => one.onmessage?.({ data }));
  return { one, two, deliver: () => queue.splice(0).forEach((send) => send()) };
}

const elsewhere = ["failed", "Opened in another window"];

test("a window that connects takes over, and the other stops until asked", async () => {
  const { one, two, deliver } = channels();
  const first = client(one);
  const second = client(two);
  first.value.start();
  first.links[0]!.events.opened();
  deliver();
  vi.advanceTimersByTime(10);
  second.value.start();
  second.links[0]!.events.opened();
  // The phone closes the first window's socket before the message arrives.
  first.links[0]!.events.closed(true);
  deliver();
  await vi.advanceTimersByTimeAsync(60000);
  expect(first.links.length).toBe(1);
  expect(first.shown.at(-1)).toEqual(elsewhere);
  expect(second.shown).not.toContainEqual(elsewhere);

  first.value.start();
  first.links[1]!.events.opened();
  deliver();
  expect(second.shown.at(-1)).toEqual(elsewhere);
  expect(second.links[0]!.closed).toBe(true);
  expect(first.links[1]!.closed).toBe(false);
});

test("of two windows that connect at the same moment one stays", () => {
  const { one, two, deliver } = channels();
  const first = client(one);
  const second = client(two);
  first.value.start();
  second.value.start();
  first.links[0]!.events.opened();
  vi.advanceTimersByTime(10);
  second.links[0]!.events.opened();
  deliver();
  expect(first.shown.at(-1)).toEqual(elsewhere);
  expect(second.shown).not.toContainEqual(elsewhere);
  expect(second.links[0]!.closed).toBe(false);
});

test("a window that shows the login is not told about others", async () => {
  const { one, two, deliver } = channels();
  const first = client(one);
  const second = client(two);
  first.value.start();
  first.links[0]!.events.closed(false);
  await vi.advanceTimersByTimeAsync(0);
  first.links[1]!.events.closed(false);
  await vi.advanceTimersByTimeAsync(0);
  second.value.start();
  second.links[0]!.events.opened();
  deliver();
  expect(first.shown.at(-1)).toEqual(["login"]);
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

test("the sound ends with the connection, and one from an earlier connection is ignored", () => {
  const { value, links, sounds } = client();
  value.start();
  links[0]!.events.opened();
  links[0]!.events.sound("first" as never);
  expect(sounds.at(-1)).toBe("first");
  links[0]!.events.closed(true);
  expect(sounds.at(-1)).toBeNull();
  links[0]!.events.sound("late" as never);
  expect(sounds.at(-1)).toBeNull();
});

test("no sound is shown for the connection it is about, and not after it", () => {
  const { value, links, sounds } = client();
  value.start();
  links[0]!.events.opened();
  links[0]!.events.noSound();
  expect(sounds.at(-1)).toBe("no sound");
  links[0]!.events.closed(true);
  links[0]!.events.noSound();
  expect(sounds.at(-1)).toBeNull();
});

test("the end of a connection is told, whoever ends it", async () => {
  const { value, links, ends } = client();
  value.start();
  ends.length = 0;
  links[0]!.events.channelOpen();
  links[0]!.events.closed(true);
  expect(ends).toEqual([true]);
  await vi.advanceTimersByTimeAsync(1000);
  links[1]!.events.channelOpen();
  links[1]!.events.error("The connection failed.");
  expect(ends).toEqual([true, true]);
  value.start();
  links[2]!.events.channelOpen();
  value.stop();
  expect(ends.length).toBe(4);
});

test("the microphone goes to the connection there is", async () => {
  const { value, tracks } = client();
  await expect(value.microphone("track" as never)).rejects.toThrow();
  await value.microphone(null);
  expect(tracks).toEqual([]);
  value.start();
  await value.microphone("track" as never);
  await value.microphone(null);
  expect(tracks).toEqual(["track", null]);
});
