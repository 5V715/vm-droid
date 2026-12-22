import { expect, test } from "vitest";
import { Sound, type SoundState } from "../src/sound";

class FakePlayer {
  srcObject: unknown = null;
  muted = false;
  playing = false;
  /** What the browser says to the next play(). */
  refusal: string | null = null;
  async play() {
    if (this.refusal) throw Object.assign(new Error(), { name: this.refusal });
    this.playing = true;
  }
}

const settled = () => new Promise((done) => setTimeout(done));

function sound(refusal: string | null = null) {
  const player = new FakePlayer();
  player.refusal = refusal;
  const states: SoundState[] = [];
  return { player, states, value: new Sound(player as never, (state) => states.push(state)) };
}

test("a browser that allows it plays at once", async () => {
  const { player, states, value } = sound();
  value.play("stream" as never);
  await settled();
  expect(player.srcObject).toBe("stream");
  expect(states).toEqual(["playing"]);
});

test("a browser that waits for a click is asked again with each one until it plays", async () => {
  const { player, states, value } = sound("NotAllowedError");
  value.play("stream" as never);
  await settled();
  value.gesture();
  await settled();
  expect(states).toEqual(["blocked", "blocked"]);
  player.refusal = null;
  value.gesture();
  await settled();
  expect(states.at(-1)).toBe("playing");
  player.playing = false;
  value.gesture();
  await settled();
  expect(player.playing).toBe(false);
});

test("without a sound a click does nothing", async () => {
  const { player, states, value } = sound();
  value.gesture();
  await settled();
  expect(player.playing).toBe(false);
  expect(states).toEqual([]);
});

test("a browser that cannot play it says so, and a click does not hide that", async () => {
  const { states, value } = sound("NotSupportedError");
  value.play("stream" as never);
  await settled();
  value.gesture();
  await settled();
  expect(states).toEqual(["unsupported"]);
});

test("an answer about an earlier stream does not count", async () => {
  const { player, states, value } = sound("AbortError");
  value.play("first" as never);
  player.refusal = null;
  value.play("second" as never);
  await settled();
  expect(states).toEqual(["playing"]);
  value.play(null);
  await settled();
  expect(player.srcObject).toBeNull();
  expect(states).toEqual(["playing", "none"]);
});

test("muting lasts across connections, and unmuting is a click that may start the sound", async () => {
  const { player, states, value } = sound("NotAllowedError");
  value.play("stream" as never);
  await settled();
  expect(value.toggleMute()).toBe(true);
  value.play("next" as never);
  expect(player.muted).toBe(true);
  player.refusal = null;
  expect(value.toggleMute()).toBe(false);
  await settled();
  expect(player.muted).toBe(false);
  expect(states.at(-1)).toBe("playing");
});

test("a connection without sound says so until it ends", async () => {
  const { states, value } = sound();
  value.unsupported();
  value.gesture();
  await settled();
  expect(states).toEqual(["unsupported"]);
  value.play(null);
  expect(states).toEqual(["unsupported", "none"]);
  value.play(null);
  expect(states).toEqual(["unsupported", "none"]);
});
