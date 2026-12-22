import { expect, test } from "vitest";
import { describeStats, StatsMeter } from "../src/stats";

const report = (timestamp: number, bytes: number, frames: number) => [
  { type: "inbound-rtp", id: "v", kind: "video", timestamp, bytesReceived: bytes, framesDecoded: frames,
    frameWidth: 1920, frameHeight: 1080 },
  { type: "transport", id: "t", selectedCandidatePairId: "p2" },
  { type: "candidate-pair", id: "p1", currentRoundTripTime: 0.5 },
  { type: "candidate-pair", id: "p2", currentRoundTripTime: 0.012 },
];

test("rates come from two reports, round-trip time from the selected pair", () => {
  const meter = new StatsMeter();
  expect(meter.update(report(1000, 0, 0))).toEqual({ width: 1920, height: 1080, rtt: 12 });
  const second = meter.update(report(2000, 250_000, 30));
  expect(second).toEqual({ width: 1920, height: 1080, rtt: 12, fps: 30, kbits: 2000 });
  expect(describeStats(second)).toBe("1920 × 1080 · 30 fps · 2000 kbit/s · 12 ms");
});

test("without a picture there is nothing to show", () => {
  expect(describeStats(new StatsMeter().update([]))).toBe("No picture yet");
});

test("without a transport entry the succeeded nominated pair counts", () => {
  const entries = report(1000, 0, 0).filter((entry) => entry.type !== "transport");
  entries.push({ type: "candidate-pair", id: "p3", currentRoundTripTime: 0.02, nominated: true,
    state: "succeeded" } as never);
  expect(new StatsMeter().update(entries)?.rtt).toBe(20);
});
