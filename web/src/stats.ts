// The numbers in the toolbar, see latency.ts for where they come from.

import { codecName } from "./codec";
import { growth, type PhoneStats, type Sample, sample, type Stages, stages } from "./latency";

export interface Stats extends Stages {
  width: number;
  height: number;
  codec?: string;
  kbits?: number;
  limitation?: PhoneStats["limitation"];
}

export class StatsMeter {
  private last: Sample | null = null;

  /** Null while there is no picture. Most numbers need two calls. */
  update(entries: Iterable<any>, phone: PhoneStats | null): Stats | null {
    const all = [...entries];
    const video = all.find((entry) => entry.type === "inbound-rtp" && entry.kind === "video");
    const now = sample(all);
    if (!now || !video?.frameWidth) return null;
    const stats: Stats = { width: video.frameWidth, height: video.frameHeight, ...stages(this.last, now, phone) };
    const codec = codecName(all.find((entry) => entry.type === "codec" && entry.id === video.codecId)?.mimeType);
    if (codec) stats.codec = codec;
    const [bytes, elapsed] = [growth(this.last, now, "bytes"), growth(this.last, now, "time")];
    if (bytes !== undefined && elapsed) stats.kbits = Math.round((bytes * 8) / elapsed);
    if (phone) stats.limitation = phone.limitation;
    this.last = now;
    return stats;
  }
}

const whole = (value: number | undefined) => (value === undefined ? "–" : String(Math.round(value)));
/** Below 10 ms the tenths matter. */
const ms = (value: number | undefined) =>
  value === undefined ? "–" : `${value < 9.95 ? value.toFixed(1) : Math.round(value)} ms`;

export function describeStats(stats: Stats | null): string {
  if (!stats) return "No picture yet";
  const { limitation } = stats;
  const limited = limitation && limitation !== "none" ? ` (limited by ${limitation === "other" ? "something else" : limitation})` : "";
  return [
    [`${stats.width} × ${stats.height}`, ...(stats.codec ? [stats.codec] : []), `${whole(stats.fps)} fps`, `${whole(stats.dropped)} dropped/s`,
      `${whole(stats.kbits)} kbit/s`],
    [`Phone encode ${ms(stats.encode)}${limited}`, `Network round trip ${ms(stats.network)}`,
      `Browser buffer ${ms(stats.buffer)}`, `Decode ${ms(stats.decode)}`],
    [`Estimated delay phone → screen: ${stats.total === undefined ? "–" : `${stats.total} ms`}`],
  ].map((line) => line.join(" · ")).join("\n");
}
