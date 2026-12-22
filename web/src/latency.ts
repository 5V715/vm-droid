// Where the time goes between Linux's picture and this screen, from two samples of
// RTCPeerConnection.getStats() and what the phone says about its encoder.

import { PHONE_STATS } from "./wire";

/** The counters of the picture's stream at one time. Whatever is missing or odd is undefined. */
export interface Sample {
  id: unknown;
  time?: number;
  /** In seconds. */
  roundTrip?: number;
  bufferDelay?: number;
  buffered?: number;
  decodeTime?: number;
  decoded?: number;
  received?: number;
  dropped?: number;
  bytes?: number;
}

/** In milliseconds, and frames per second. What is not known is left out. */
export interface Stages {
  network?: number;
  buffer?: number;
  decode?: number;
  fps?: number;
  dropped?: number;
  encode?: number;
  /** An estimate, rounded: the stages, half the round trip and [HALF_FRAME_MS]. */
  total?: number;
}

/**
 * How long a change waits for its frame on average, at the stream's nominal 60 Hz. Not at the current rate:
 * frames are made when Linux draws, so on a still desktop the next change does not wait for the repeated one.
 */
const HALF_FRAME_MS = 1000 / 60 / 2;

const count = (value: unknown) => (typeof value === "number" && Number.isFinite(value) && value >= 0 ? value : undefined);

/** Null without a stream for the picture. */
export function sample(entries: Iterable<any>): Sample | null {
  const all = [...entries];
  const video = all.find((entry) => entry.type === "inbound-rtp" && entry.kind === "video");
  if (!video) return null;
  const selected = all.find((entry) => entry.type === "transport")?.selectedCandidatePairId;
  // Firefox has no transport entry.
  const pair = all.find((entry) => entry.type === "candidate-pair" &&
    (selected ? entry.id === selected : entry.selected || (entry.nominated && entry.state === "succeeded")));
  return {
    id: video.id,
    time: count(video.timestamp),
    roundTrip: count(pair?.currentRoundTripTime),
    bufferDelay: count(video.jitterBufferDelay),
    buffered: count(video.jitterBufferEmittedCount),
    decodeTime: count(video.totalDecodeTime),
    decoded: count(video.framesDecoded),
    received: count(video.framesReceived),
    dropped: count(video.framesDropped),
    bytes: count(video.bytesReceived),
  };
}

/** How much [field] grew. Undefined if that is not known, or if the counter started again. */
export function growth(before: Sample | null, now: Sample, field: Exclude<keyof Sample, "id">): number | undefined {
  if (!before || before.id !== now.id) return undefined;
  const [from, to] = [before[field], now[field]];
  return from === undefined || to === undefined || to < from ? undefined : to - from;
}

/** Undefined instead of a division by nothing. */
function ratio(part: number | undefined, whole: number | undefined): number | undefined {
  return part === undefined || !whole ? undefined : part / whole;
}

const thousandfold = (value: number | undefined) => (value === undefined ? undefined : value * 1000);

export function stages(before: Sample | null, now: Sample, phone: PhoneStats | null): Stages {
  const grown = (field: Exclude<keyof Sample, "id">) => growth(before, now, field);
  const elapsed = grown("time");
  const result: Stages = {
    network: thousandfold(now.roundTrip),
    buffer: thousandfold(ratio(grown("bufferDelay"), grown("buffered"))),
    decode: thousandfold(ratio(grown("decodeTime"), grown("decoded"))),
    fps: thousandfold(ratio(grown("received"), elapsed)),
    dropped: thousandfold(ratio(grown("dropped"), elapsed)),
    encode: phone?.encodeMs,
  };
  const { network, buffer, decode, encode } = result;
  // Without time between them, the two samples say nothing.
  if (elapsed && network !== undefined && buffer !== undefined && decode !== undefined && encode !== undefined) {
    result.total = Math.round(encode + network / 2 + buffer + decode + HALF_FRAME_MS);
  }
  for (const key of Object.keys(result) as (keyof Stages)[]) if (result[key] === undefined) delete result[key];
  return result;
}

const LIMITATIONS = ["none", "cpu", "bandwidth", "other"] as const;

/** What the phone measures of its own side, once a second. */
export interface PhoneStats {
  /** Undefined if it encoded nothing to measure. */
  encodeMs: number | undefined;
  fps: number;
  kbits: number;
  /** What keeps the encoder from a better picture. */
  limitation: (typeof LIMITATIONS)[number];
}

/** The largest that the phone sends, see stream/StreamStats.kt. */
const MAX_FPS = 240;
const MAX_KBITS = 1_000_000;

/** Null for anything but a correct PHONE_STATS message. */
export function parsePhoneStats(frame: Uint8Array): PhoneStats | null {
  if (frame.length !== 5 + 9 || frame[0] !== PHONE_STATS) return null;
  const view = new DataView(frame.buffer, frame.byteOffset, frame.length);
  if (view.getUint32(1) !== 9) return null;
  const tenths = view.getUint16(5);
  const fps = view.getUint16(7);
  const kbits = view.getUint32(9);
  const limitation = LIMITATIONS[view.getUint8(13)];
  if (fps > MAX_FPS || kbits > MAX_KBITS || !limitation) return null;
  return { encodeMs: tenths === 0 ? undefined : tenths / 10, fps, kbits, limitation };
}

/** The phone sends once a second, so after this it has stopped. */
const FRESH_MS = 3000;

/** The phone's last statistics. */
export class PhoneReport {
  private last: { stats: PhoneStats; at: number } | null = null;

  constructor(private readonly now: () => number) {}

  /** Whether [frame] was one of these messages, also if it was a broken one. */
  receive(frame: Uint8Array): boolean {
    if (frame[0] !== PHONE_STATS) return false;
    const stats = parsePhoneStats(frame);
    if (stats) this.last = { stats, at: this.now() };
    return true;
  }

  latest(): PhoneStats | null {
    return this.last && this.now() - this.last.at < FRESH_MS ? this.last.stats : null;
  }

  /** A new connection. */
  forget() {
    this.last = null;
  }
}
