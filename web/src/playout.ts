// How long the browser holds picture and sound back to play them evenly. These are wishes: what it really
// does shows in the statistics.

/** The picture is shown as soon as it is there. */
export const VIDEO_BUFFER_MS = 0;
/** Sound with gaps is worse than sound that is a little late. */
export const AUDIO_BUFFER_MS = 40;

interface Buffering {
  /** In milliseconds. Null is the browser's own choice. */
  jitterBufferTarget?: number | null;
  /** The older one of Chromium, in seconds. */
  playoutDelayHint?: number | null;
}

export function canBuffer(receiver: object | undefined): boolean {
  return receiver !== undefined && ("jitterBufferTarget" in receiver || "playoutDelayHint" in receiver);
}

/** Null leaves it to the browser. Does nothing where the browser has no such setting. */
export function setBuffer(receiver: object | undefined, ms: number | null) {
  if (!receiver) return;
  const target: Buffering = receiver;
  // Each on its own: a browser that refuses one still plays.
  try {
    if ("jitterBufferTarget" in target) target.jitterBufferTarget = ms;
  } catch {}
  try {
    if ("playoutDelayHint" in target) target.playoutDelayHint = ms === null ? null : ms / 1000;
  } catch {}
}
