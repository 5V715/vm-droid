import { expect, test } from "vitest";
import { codecName, FallbackNotice, videoNotice } from "../src/codec";
import { encode, VIDEO_FALLBACK } from "../src/wire";

test("the phone's fallback message names the wanted codec from the page's own table", () => {
  expect(VIDEO_FALLBACK).toBe(43);
  const notice = (name: string) => `This browser cannot play ${name}. The picture uses H.264.`;
  expect(videoNotice(Uint8Array.of(43, 0, 0, 0, 1, 1))).toBe(notice("AV1"));
  expect(videoNotice(Uint8Array.of(43, 0, 0, 0, 1, 2))).toBe(notice("HEVC (H.265)"));
  expect(videoNotice(Uint8Array.of(43, 0, 0, 0, 1, 3))).toBe(notice("VP9"));
  // Also out of the middle of a buffer.
  expect(videoNotice(Uint8Array.of(9, 43, 0, 0, 0, 1, 3).subarray(1))).toBe(notice("VP9"));
});

test("anything but that exact frame is no notice", () => {
  for (const frame of [
    new Uint8Array(0),
    encode(VIDEO_FALLBACK, new Uint8Array(0)),
    encode(VIDEO_FALLBACK, Uint8Array.of(0)),
    encode(VIDEO_FALLBACK, Uint8Array.of(4)),
    encode(VIDEO_FALLBACK, Uint8Array.of(255)),
    encode(VIDEO_FALLBACK, Uint8Array.of(1, 1)),
    Uint8Array.of(43, 0, 0, 0, 2, 1),
    Uint8Array.of(43, 1, 0, 0, 1, 1),
    Uint8Array.of(39, 0, 0, 0, 1, 1),
  ]) {
    expect(videoNotice(frame), String(frame)).toBeNull();
  }
});

test("codecs are named as the app names them, and nothing odd is shown", () => {
  expect(codecName("video/H264")).toBe("H.264");
  expect(codecName("video/AV1")).toBe("AV1");
  expect(codecName("video/H265")).toBe("HEVC (H.265)");
  expect(codecName("video/vp9")).toBe("VP9");
  expect(codecName("video/VP8")).toBe("VP8");
  for (const odd of [undefined, 7, "", "audio/opus", "video/", "video/<b>", `video/${"x".repeat(40)}`, "video/constructor-of-doom-too-long"]) {
    expect(codecName(odd), String(odd)).toBeUndefined();
  }
  expect(codecName("video/constructor")).toBe("constructor");
});

test("the fallback notice is shown when the phone says so and cleared at a new connection", () => {
  const shown: (string | null)[] = [];
  const notice = new FallbackNotice((text) => shown.push(text));
  expect(notice.receive(Uint8Array.of(39, 0, 0, 0, 1, 1))).toBe(false);
  expect(shown).toEqual([]);
  expect(notice.receive(Uint8Array.of(43, 0, 0, 0, 1, 1))).toBe(true);
  expect(shown).toEqual(["This browser cannot play AV1. The picture uses H.264."]);
  notice.connected();
  expect(shown).toEqual(["This browser cannot play AV1. The picture uses H.264.", null]);
});
