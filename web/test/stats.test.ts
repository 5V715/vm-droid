import { expect, test } from "vitest";
import { describeStats, StatsMeter } from "../src/stats";

const report = (timestamp: number, bytes: number, frames: number) => [
  { type: "inbound-rtp", id: "v", kind: "video", timestamp, bytesReceived: bytes, framesReceived: frames,
    frameWidth: 1920, frameHeight: 1080 },
  { type: "transport", id: "t", selectedCandidatePairId: "p2" },
  { type: "candidate-pair", id: "p1", currentRoundTripTime: 0.5 },
  { type: "candidate-pair", id: "p2", currentRoundTripTime: 0.012 },
];

const phone = { encodeMs: 8.34, fps: 30, kbits: 2000, limitation: "none" } as const;

test("rates come from two reports, round-trip time from the selected pair", () => {
  const meter = new StatsMeter();
  expect(meter.update(report(1000, 0, 0), null)).toEqual({ width: 1920, height: 1080, network: 12 });
  expect(meter.update(report(2000, 250_000, 30), null))
    .toEqual({ width: 1920, height: 1080, network: 12, fps: 30, kbits: 2000 });
});

test("everything known is shown, with the sum as an estimate", () => {
  expect(describeStats({ width: 1920, height: 1080, kbits: 2000, network: 12, fps: 29.7, dropped: 1.2, buffer: 14.6,
    decode: 3.21, encode: 8.34, total: 49, limitation: "none" })).toBe([
    "1920 × 1080 · 30 fps · 1 dropped/s · 2000 kbit/s",
    "Phone encode 8.3 ms · Network round trip 12 ms · Browser buffer 15 ms · Decode 3.2 ms",
    "Estimated delay phone → screen: 49 ms",
  ].join("\n"));
});

test("what is missing shows as a dash", () => {
  expect(describeStats({ width: 1920, height: 1080 })).toBe([
    "1920 × 1080 · – fps · – dropped/s · – kbit/s",
    "Phone encode – · Network round trip – · Browser buffer – · Decode –",
    "Estimated delay phone → screen: –",
  ].join("\n"));
});

test("what holds the phone's encoder back is named", () => {
  const meter = new StatsMeter();
  const stats = meter.update(report(1000, 0, 0), { ...phone, limitation: "bandwidth" });
  expect(describeStats(stats)).toContain("Phone encode 8.3 ms (limited by bandwidth) ·");
  expect(describeStats(meter.update(report(2000, 0, 0), phone))).toContain("Phone encode 8.3 ms ·");
});

test("no bitrate from another stream's counter", () => {
  const meter = new StatsMeter();
  meter.update(report(1000, 5000, 5), null);
  expect(meter.update(report(2000, 100, 1), null)).not.toHaveProperty("kbits");
  const [video, ...rest] = report(3000, 9000, 9);
  expect(meter.update([{ ...video, id: "other" }, ...rest], null)).not.toHaveProperty("kbits");
});

test("without a picture there is nothing to show", () => {
  expect(describeStats(new StatsMeter().update([], null))).toBe("No picture yet");
});

test("without a transport entry the succeeded nominated pair counts", () => {
  const entries = report(1000, 0, 0).filter((entry) => entry.type !== "transport");
  entries.push({ type: "candidate-pair", id: "p3", currentRoundTripTime: 0.02, nominated: true,
    state: "succeeded" } as never);
  expect(new StatsMeter().update(entries, null)?.network).toBe(20);
});

test("the codec in use is read from the stream's own codec entry and shown next to the size", () => {
  const [video, ...rest] = report(1000, 0, 0);
  const entries = [
    { ...video, codecId: "c2" }, ...rest,
    { type: "codec", id: "c1", mimeType: "video/VP8" },
    { type: "codec", id: "c2", mimeType: "video/H265" },
  ];
  const stats = new StatsMeter().update(entries, null);
  expect(stats?.codec).toBe("HEVC (H.265)");
  expect(describeStats(stats)).toContain("1920 × 1080 · HEVC (H.265) · ");
  // Without one that says, nothing stands there.
  expect(new StatsMeter().update(report(1000, 0, 0), null)).not.toHaveProperty("codec");
  expect(new StatsMeter().update([{ ...video, codecId: "gone" }, ...rest], null)).not.toHaveProperty("codec");
});
