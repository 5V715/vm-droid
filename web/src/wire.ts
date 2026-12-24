// The data channel's messages, as BrowserControl.kt and link/Protocol.kt read them: one message is one
// frame of u8 type, u32 length and payload, all big-endian.

export const INPUT = 1;
export const TEXT = 2;
export const ABS_INPUT = 9;
export const SIZE = 30;

// A clipboard text, to Linux and from it: in one message, or BEGIN with its u32 length, PARTs and END.
export const CLIPBOARD = 6;
export const GUEST_CLIPBOARD = 21;
export const CLIPBOARD_BEGIN = 31;
export const CLIPBOARD_PART = 32;
export const CLIPBOARD_END = 33;
export const GUEST_CLIPBOARD_BEGIN = 34;
export const GUEST_CLIPBOARD_PART = 35;
export const GUEST_CLIPBOARD_END = 36;

/** From the phone: how it gets on with encoding the picture, see latency.ts. */
export const PHONE_STATS = 38;

/** From the phone: one byte, whether a program in Linux listens for a microphone (1) or not (0). */
export const MIC_WANTED = 39;
/** To the phone: one byte, whether this computer's microphone is on (1) or not (0). */
export const MIC_STATE = 40;

/** From the phone: one byte, the video codec that it wanted to send and the browser did not offer, see codec.ts. */
export const VIDEO_FALLBACK = 43;

/** In bytes of UTF-8: the largest clipboard text, and the largest part of one. */
export const CLIPBOARD_LIMIT = 1024 * 1024;
export const CLIPBOARD_PART_SIZE = 48 * 1024;

export const EV_KEY = 1;
export const EV_REL = 2;
export const EV_ABS = 3;

/** The phone drops a whole message that has more of either. */
export const MAX_EVENTS = 64;
const MAX_TEXT = 4096;

/** A Linux input event: type, code, value. */
export type InputEvent = [number, number, number];

export function encode(type: number, payload: Uint8Array): Uint8Array {
  const frame = new Uint8Array(5 + payload.length);
  const view = new DataView(frame.buffer);
  view.setUint8(0, type);
  view.setUint32(1, payload.length);
  frame.set(payload, 5);
  return frame;
}

/** The payload of INPUT and ABS_INPUT. */
export function inputEvents(events: InputEvent[]): Uint8Array {
  const payload = new Uint8Array(events.length * 8);
  const view = new DataView(payload.buffer);
  events.forEach(([type, code, value], index) => {
    view.setUint16(index * 8, type);
    view.setUint16(index * 8 + 2, code);
    view.setInt32(index * 8 + 4, value);
  });
  return payload;
}

export function size(width: number, height: number): Uint8Array {
  const payload = new Uint8Array(4);
  const view = new DataView(payload.buffer);
  view.setUint16(0, width);
  view.setUint16(2, height);
  return encode(SIZE, payload);
}

/** The window's size in physical pixels, even as H.264 needs it. The phone clamps it further. */
export function windowSize(innerWidth: number, innerHeight: number, pixelRatio: number): [number, number] {
  const even = (value: number) => Math.min(65534, Math.max(0, Math.round((value * pixelRatio) / 2) * 2));
  return [even(innerWidth), even(innerHeight)];
}

/** TEXT messages for [text], split between code points. */
export function textMessages(text: string): Uint8Array[] {
  const bytes = new TextEncoder().encode(text);
  const messages: Uint8Array[] = [];
  for (let start = 0; start < bytes.length; ) {
    let end = Math.min(start + MAX_TEXT, bytes.length);
    // Back to the first byte of a code point: the others are 10xxxxxx.
    while (end < bytes.length && (bytes[end]! & 0xc0) === 0x80) end--;
    messages.push(encode(TEXT, bytes.subarray(start, end)));
    start = end;
  }
  return messages;
}
