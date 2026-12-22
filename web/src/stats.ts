// The numbers in the toolbar, from RTCPeerConnection.getStats().

export interface Stats {
  width: number;
  height: number;
  fps?: number;
  kbits?: number;
  rtt?: number;
}

export class StatsMeter {
  private last: { time: number; bytes: number; frames: number } | null = null;

  /** Null while there is no picture. Rates need two calls. */
  update(entries: Iterable<any>): Stats | null {
    const all = [...entries];
    const video = all.find((entry) => entry.type === "inbound-rtp" && entry.kind === "video");
    if (!video?.frameWidth) return null;
    const stats: Stats = { width: video.frameWidth, height: video.frameHeight };
    const now = { time: video.timestamp, bytes: video.bytesReceived ?? 0, frames: video.framesDecoded ?? 0 };
    const elapsed = this.last ? now.time - this.last.time : 0;
    if (elapsed > 0 && now.bytes >= this.last!.bytes) {
      stats.fps = Math.round(((now.frames - this.last!.frames) * 1000) / elapsed);
      stats.kbits = Math.round(((now.bytes - this.last!.bytes) * 8) / elapsed);
    }
    this.last = now;
    const selected = all.find((entry) => entry.type === "transport")?.selectedCandidatePairId;
    // Firefox has no transport entry.
    const pair = all.find((entry) => entry.type === "candidate-pair" &&
      (selected ? entry.id === selected : entry.selected || (entry.nominated && entry.state === "succeeded")));
    if (pair?.currentRoundTripTime !== undefined) stats.rtt = Math.round(pair.currentRoundTripTime * 1000);
    return stats;
  }
}

export function describeStats(stats: Stats | null): string {
  if (!stats) return "No picture yet";
  return [
    `${stats.width} × ${stats.height}`,
    stats.fps !== undefined && `${stats.fps} fps`,
    stats.kbits !== undefined && `${stats.kbits} kbit/s`,
    stats.rtt !== undefined && `${stats.rtt} ms`,
  ].filter(Boolean).join(" · ");
}
