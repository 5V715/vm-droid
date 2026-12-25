import { expect, test } from "vitest";
import { encode, inputEvents, size, textMessages, windowSize } from "../src/wire";

test("encode frames a payload with type and big-endian length", () => {
  expect([...encode(2, new Uint8Array([104, 105]))]).toEqual([2, 0, 0, 0, 2, 104, 105]);
});

test("inputEvents packs big-endian u16,u16,i32", () => {
  expect([...inputEvents([[1, 0x110, 1], [2, 8, -1]])]).toEqual([
    0, 1, 1, 0x10, 0, 0, 0, 1,
    0, 2, 0, 8, 0xff, 0xff, 0xff, 0xff,
  ]);
});

test("size message is type 30 with two u16", () => {
  expect([...size(1920, 1080)]).toEqual([30, 0, 0, 0, 4, 0x07, 0x80, 0x04, 0x38]);
});

test("the window size is in physical pixels, even and within u16", () => {
  expect(windowSize(1001, 501, 1)).toEqual([1002, 502]);
  expect(windowSize(390, 844, 3)).toEqual([1170, 2532]);
  expect(windowSize(1280, 720, 1.25)).toEqual([1600, 900]);
  expect(windowSize(100000, 0, 1)).toEqual([65534, 0]);
});

const decode = (frame: Uint8Array) => new TextDecoder("utf-8", { fatal: true }).decode(frame.subarray(5));

test("long text is split between code points into messages of at most 4096 bytes", () => {
  const text = "a" + "€".repeat(3000) + "😀".repeat(2000);
  const messages = textMessages(text);
  expect(messages.length).toBeGreaterThan(1);
  for (const message of messages) {
    expect(message[0]).toBe(2);
    expect(message.length - 5).toBeLessThanOrEqual(4096);
    expect(new DataView(message.buffer, message.byteOffset).getUint32(1)).toBe(message.length - 5);
  }
  expect(messages.map(decode).join("")).toBe(text);
});

test("no text is no message, and half a surrogate pair stays valid UTF-8", () => {
  expect(textMessages("")).toEqual([]);
  expect(decode(textMessages("\ud800")[0]!)).toBe("\ufffd");
});
