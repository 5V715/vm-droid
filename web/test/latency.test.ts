import { expect, test } from "vitest";
import { type PhoneStats, parsePhoneStats, PhoneReport, sample, stages } from "../src/latency";
import { encode, PHONE_STATS } from "../src/wire";

/** As Chrome reports it, without the fields that are not used. */
const report = (timestamp: number, video: object = {}, id = "IT01V1") => [
  { type: "inbound-rtp", id, kind: "video", timestamp, ...video },
  { type: "inbound-rtp", id: "IT01A2", kind: "audio", timestamp, jitterBufferDelay: 99, jitterBufferEmittedCount: 1 },
  { type: "transport", id: "T01", selectedCandidatePairId: "CP2" },
  { type: "candidate-pair", id: "CP1", currentRoundTripTime: 0.5 },
  { type: "candidate-pair", id: "CP2", currentRoundTripTime: 0.006 },
];
const FIRST = {
  jitterBufferDelay: 10, jitterBufferEmittedCount: 1000, totalDecodeTime: 2, framesDecoded: 1000,
  framesReceived: 1010, framesDropped: 5,
};
const SECOND = {
  jitterBufferDelay: 10.6, jitterBufferEmittedCount: 1050, totalDecodeTime: 2.2, framesDecoded: 1050,
  framesReceived: 1060, framesDropped: 7,
};
const phone: PhoneStats = { encodeMs: 8, fps: 50, kbits: 8000, limitation: "none" };

test("each stage comes from the difference of two samples", () => {
  const result = stages(sample(report(1000, FIRST)), sample(report(2000, SECOND))!, phone);
  expect(result.network).toBeCloseTo(6);
  expect(result.buffer).toBeCloseTo(12);
  expect(result.decode).toBeCloseTo(4);
  expect(result.fps).toBeCloseTo(50);
  expect(result.dropped).toBeCloseTo(2);
  expect(result.encode).toBe(8);
  // 8 + 6 / 2 + 12 + 4 + 1000 / 60 / 2
  expect(result.total).toBe(35);
});

test("the time between two samples need not be a second", () => {
  const result = stages(sample(report(1000, FIRST)), sample(report(3000, SECOND))!, phone);
  expect(result.fps).toBeCloseTo(25);
  expect(result.dropped).toBeCloseTo(1);
  expect(result.buffer).toBeCloseTo(12);
});

test("one sample gives only the network and what the phone says", () => {
  expect(stages(null, sample(report(1000, FIRST))!, phone)).toEqual({ network: 6, encode: 8 });
});

test("a value that is missing leaves out its stage and the sum", () => {
  for (const [missing, stage] of [
    ["jitterBufferDelay", "buffer"], ["jitterBufferEmittedCount", "buffer"], ["totalDecodeTime", "decode"],
    ["framesDecoded", "decode"],
  ] as const) {
    for (const value of [undefined, NaN, Infinity, "1", null]) {
      const result = stages(sample(report(1000, FIRST)), sample(report(2000, { ...SECOND, [missing]: value }))!, phone);
      expect([missing, result[stage], result.total]).toEqual([missing, undefined, undefined]);
    }
  }
  const before = sample(report(1000, FIRST));
  const after = report(2000, SECOND);
  expect(stages(before, sample(after)!, null)).not.toHaveProperty("total");
  expect(stages(before, sample(after.slice(0, 2))!, phone)).not.toHaveProperty("total");
  // Not a part of the sum.
  const uncounted = { ...SECOND, framesDropped: undefined, framesReceived: undefined };
  const { dropped, fps, total } = stages(before, sample(report(2000, uncounted))!, phone);
  expect([dropped, fps, total]).toEqual([undefined, undefined, 35]);
});

test("a still desktop, whose picture is repeated once a second, does not wait for the next frame", () => {
  const next = { jitterBufferDelay: 10.012, jitterBufferEmittedCount: 1001, totalDecodeTime: 2.004, framesDecoded: 1001,
    framesReceived: 1011, framesDropped: 5 };
  const result = stages(sample(report(1000, FIRST)), sample(report(2000, next))!, phone);
  expect(result.fps).toBeCloseTo(1);
  expect(result.total).toBe(35);
});

test("without a new frame there is no time for one", () => {
  const result = stages(sample(report(1000, FIRST)), sample(report(2000, FIRST))!, phone);
  expect(result).toEqual({ network: 6, encode: 8, fps: 0, dropped: 0 });
});

test("counters that start again after a reconnect give nothing, never a negative number", () => {
  const small = { jitterBufferDelay: 0.1, jitterBufferEmittedCount: 10, totalDecodeTime: 0.1, framesDecoded: 10,
    framesReceived: 10, framesDropped: 0 };
  expect(stages(sample(report(1000, SECOND)), sample(report(2000, small))!, phone)).toEqual({ network: 6, encode: 8 });
  // Another stream, even if its counters are higher.
  expect(stages(sample(report(1000, FIRST)), sample(report(2000, SECOND, "IT01V9"))!, phone))
    .toEqual({ network: 6, encode: 8 });
  // The same report again, or an older one.
  for (const time of [1000, 500, NaN]) {
    const result = stages(sample(report(1000, FIRST)), sample(report(time, SECOND))!, phone);
    expect([result.fps, result.dropped, result.total]).toEqual([undefined, undefined, undefined]);
  }
});

test("without the picture's stream there is no sample", () => {
  expect(sample([])).toBeNull();
  expect(sample(report(1000).slice(1))).toBeNull();
});

function message(tenths: number, fps: number, kbits: number, limitation: number, length = 9) {
  const payload = new Uint8Array(length);
  const view = new DataView(new ArrayBuffer(9));
  view.setUint16(0, tenths);
  view.setUint16(2, fps);
  view.setUint32(4, kbits);
  view.setUint8(8, limitation);
  payload.set(new Uint8Array(view.buffer).subarray(0, length));
  return encode(PHONE_STATS, payload);
}

test("the phone's statistics are read", () => {
  // The same bytes as in PhoneStatsTest.kt.
  const bytes = Uint8Array.of(38, 0, 0, 0, 9, 0, 83, 0, 60, 0, 0, 0x1f, 0x40, 2);
  expect(parsePhoneStats(bytes)).toEqual({ encodeMs: 8.3, fps: 60, kbits: 8000, limitation: "bandwidth" });
  expect(message(83, 60, 8000, 2)).toEqual(bytes);
  // Zero is how the phone says that it encoded nothing to measure.
  expect(parsePhoneStats(message(0, 0, 0, 0))).toEqual({ encodeMs: undefined, fps: 0, kbits: 0, limitation: "none" });
  expect(parsePhoneStats(message(65535, 240, 1_000_000, 3))?.limitation).toBe("other");
});

test("phone statistics of a wrong length or out of range are ignored", () => {
  for (const wrong of [
    message(83, 60, 8000, 0, 8), message(83, 60, 8000, 0, 10), message(83, 60, 8000, 0, 0),
    message(83, 241, 8000, 0), message(83, 60, 1_000_001, 0), message(83, 60, 0xffffffff, 0), message(83, 60, 8000, 4),
    Uint8Array.of(38), new Uint8Array(),
    // The length in the header is not that of the message.
    message(83, 60, 8000, 0).subarray(0, 13),
    encode(21, new Uint8Array(9)),
  ]) expect(parsePhoneStats(wrong)).toBeNull();
});

test("the phone's statistics count only while they are fresh", () => {
  let time = 0;
  const phoneReport = new PhoneReport(() => time);
  expect(phoneReport.latest()).toBeNull();
  expect(phoneReport.receive(message(80, 50, 8000, 0))).toBe(true);
  time = 2999;
  expect(phoneReport.latest()?.encodeMs).toBe(8);
  // A broken one is taken off the clipboard's hands, and changes nothing.
  expect(phoneReport.receive(message(90, 999, 8000, 0))).toBe(true);
  expect(phoneReport.latest()?.encodeMs).toBe(8);
  time = 3000;
  expect(phoneReport.latest()).toBeNull();
  phoneReport.receive(message(80, 50, 8000, 0));
  phoneReport.forget();
  expect(phoneReport.latest()).toBeNull();
  expect(phoneReport.receive(encode(21, new Uint8Array(9)))).toBe(false);
});
