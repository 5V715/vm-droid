import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { type MicState, Microphone, NOT_CONNECTED, REFUSED } from "../src/mic";
import { encode } from "../src/wire";

beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());

class FakeTrack {
  stopped = false;
  onended: (() => void) | null = null;
  stop() { this.stopped = true; }
}

const settled = () => vi.advanceTimersByTimeAsync(0);
const ON = [40, 0, 0, 0, 1, 1];
const OFF = [40, 0, 0, 0, 1, 0];
const wanted = (value: number) => encode(39, new Uint8Array([value]));

function microphone({ supported = true } = {}) {
  const asked: { constraints: unknown; give(track?: FakeTrack): FakeTrack; refuse(): void }[] = [];
  /** What the phone and the transceiver were told, in order. */
  const log: unknown[] = [];
  const shown: { state: MicState; hint: boolean }[] = [];
  const problems: string[] = [];
  const control = { attachFails: false };
  const value = new Microphone({
    capture: supported
      ? (constraints) => new Promise((resolve, reject) => asked.push({
          constraints,
          give(track = new FakeTrack()) {
            resolve({ getTracks: () => [track], getAudioTracks: () => [track] } as never);
            return track;
          },
          refuse: () => reject(Object.assign(new Error(), { name: "NotAllowedError" })),
        }))
      : null,
    attach: async (track) => {
      log.push(track);
      if (track && control.attachFails) throw new Error();
    },
    send: (message) => (log.push([...message]), true),
    show: (state, hint) => shown.push({ state, hint }),
    problem: (text) => problems.push(text),
  });
  const state = () => shown.at(-1)?.state ?? "off";
  const hint = () => shown.at(-1)?.hint ?? false;
  return { value, asked, log, problems, control, state, hint };
}

async function switchedOn() {
  const all = microphone();
  all.value.connected();
  all.value.toggle();
  const track = all.asked[0]!.give();
  await settled();
  return { ...all, track };
}

test("a click asks, and only then the microphone is on and the phone is told", async () => {
  const { value, asked, log, state } = microphone();
  value.connected();
  value.receive(wanted(1));
  await vi.advanceTimersByTimeAsync(120_000);
  expect(asked).toEqual([]);
  value.toggle();
  // In the click itself, or browsers refuse.
  expect(asked.map((one) => one.constraints)).toEqual([
    { audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true } },
  ]);
  expect([state(), log]).toEqual(["asking", []]);
  const track = asked[0]!.give();
  await settled();
  expect([state(), log]).toEqual(["on", [track, ON]]);
  expect(track.stopped).toBe(false);
});

test("a second click stops the track and tells the phone", async () => {
  const { value, log, state, track, asked } = await switchedOn();
  log.length = 0;
  value.toggle();
  expect(track.stopped).toBe(true);
  await settled();
  expect([state(), log]).toEqual(["off", [OFF, null]]);
  value.toggle();
  expect(asked.length).toBe(2);
});

test("a refusal says so and leaves it off", async () => {
  const { value, asked, log, problems, state } = microphone();
  value.connected();
  value.toggle();
  asked[0]!.refuse();
  await settled();
  expect([state(), log, problems]).toEqual(["off", [], ["This browser did not allow the microphone."]]);
  expect(REFUSED).toBe("This browser did not allow the microphone.");
});

test("a browser without getUserMedia says the same", async () => {
  const { value, log, problems, state } = microphone({ supported: false });
  value.connected();
  value.toggle();
  await settled();
  expect([state(), log, problems]).toEqual(["off", [], [REFUSED]]);
});

test("a stream without a microphone in it is a refusal", async () => {
  const states: MicState[] = [];
  const problems: string[] = [];
  const empty = new Microphone({
    capture: async () => ({ getTracks: () => [], getAudioTracks: () => [] }) as never,
    attach: async () => { throw new Error("not to be called"); },
    send: () => { throw new Error("not to be called"); },
    show: (state) => states.push(state),
    problem: (text) => problems.push(text),
  });
  empty.connected();
  empty.toggle();
  await settled();
  expect([states, problems]).toEqual([["asking", "off"], [REFUSED]]);
});

test("without a connection a click does nothing", () => {
  const { value, asked, state } = microphone();
  value.toggle();
  value.connected();
  value.disconnected();
  value.toggle();
  expect([asked, state()]).toEqual([[], "off"]);
});

test("a click while the browser still asks takes it back", async () => {
  const { value, asked, log, state, problems } = microphone();
  value.connected();
  value.toggle();
  value.toggle();
  expect(state()).toBe("off");
  const track = asked[0]!.give();
  await settled();
  expect(track.stopped).toBe(true);
  expect([state(), log, problems]).toEqual(["off", [], []]);
});

test("a late refusal of an earlier click does not touch the next one", async () => {
  const { value, asked, state, problems } = microphone();
  value.connected();
  value.toggle();
  value.toggle();
  value.toggle();
  asked[0]!.refuse();
  await settled();
  expect([state(), problems]).toEqual(["asking", []]);
  asked[1]!.give();
  await settled();
  expect(state()).toBe("on");
});

test("the end of the connection switches it off, also while the browser asks", async () => {
  const { value, state, track, asked } = await switchedOn();
  value.disconnected();
  expect([state(), track.stopped]).toEqual(["off", true]);
  value.connected();
  expect(state()).toBe("off");
  value.toggle();
  value.disconnected();
  value.connected();
  const late = asked[1]!.give();
  await settled();
  expect([state(), late.stopped]).toEqual(["off", true]);
});

test("a track that cannot be sent is stopped, and the phone hears nothing", async () => {
  const { value, asked, log, problems, state, control } = microphone();
  control.attachFails = true;
  value.connected();
  value.toggle();
  const track = asked[0]!.give();
  await settled();
  expect([state(), track.stopped, problems]).toEqual(["off", true, [NOT_CONNECTED]]);
  expect(log).not.toContainEqual(ON);
});

test("a microphone that is unplugged or taken away is off", async () => {
  const { log, state, track } = await switchedOn();
  log.length = 0;
  track.onended!();
  await settled();
  expect([state(), log]).toEqual(["off", [OFF, null]]);
});

test("after 60 seconds in a hidden tab it is off", async () => {
  const { value, state, track, log } = await switchedOn();
  value.visibilityChanged(false);
  vi.advanceTimersByTime(59_000);
  value.visibilityChanged(true);
  vi.advanceTimersByTime(59_000);
  expect(state()).toBe("on");
  value.visibilityChanged(false);
  vi.advanceTimersByTime(59_999);
  // Another report of the same does not start it anew.
  value.visibilityChanged(false);
  expect(state()).toBe("on");
  vi.advanceTimersByTime(1);
  expect([state(), track.stopped]).toEqual(["off", true]);
  expect(log).toContainEqual(OFF);
});

test("the hint shows while a program listens and the microphone is off", async () => {
  const { value, hint, asked, state } = microphone();
  value.connected();
  expect(hint()).toBe(false);
  expect(value.receive(wanted(1))).toBe(true);
  expect(hint()).toBe(true);
  value.toggle();
  asked[0]!.give();
  await settled();
  expect([state(), hint()]).toEqual(["on", false]);
  value.toggle();
  expect(hint()).toBe(true);
  value.receive(wanted(0));
  expect(hint()).toBe(false);
  value.receive(wanted(1));
  value.disconnected();
  expect(hint()).toBe(false);
});

test("only one byte of 0 or 1 is taken, and other messages are left alone", () => {
  const { value, hint } = microphone();
  value.connected();
  value.receive(wanted(1));
  const wrongLength = wanted(0);
  wrongLength[4] = 2;
  for (const bad of [new Uint8Array([39]), encode(39, new Uint8Array()), encode(39, new Uint8Array([0, 0])),
    wanted(2), wanted(255), wrongLength]) {
    expect(value.receive(bad)).toBe(true);
    expect(hint()).toBe(true);
  }
  expect(value.receive(encode(38, new Uint8Array([0])))).toBe(false);
  expect(value.receive(new Uint8Array())).toBe(false);
  expect(hint()).toBe(true);
});
