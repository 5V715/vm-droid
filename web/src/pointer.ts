// From the browser's coordinates and wheel deltas to Linux's.

export interface Box {
  left: number;
  top: number;
  width: number;
  height: number;
}

/** The absolute pointer's range is 0..65535 on both axes. */
const MAX = 65535;

/** The position in the picture as fractions, which lie outside 0..1 beside it. */
function fractions(clientX: number, clientY: number, box: Box, videoWidth: number, videoHeight: number) {
  if (!(videoWidth > 0 && videoHeight > 0 && box.width > 0 && box.height > 0)) return null;
  // As object-fit: contain places the picture in its element.
  const scale = Math.min(box.width / videoWidth, box.height / videoHeight);
  const width = videoWidth * scale;
  const height = videoHeight * scale;
  return [
    (clientX - box.left - (box.width - width) / 2) / width,
    (clientY - box.top - (box.height - height) / 2) / height,
  ] as const;
}

/** Null outside the picture. */
export function toAbs(
  clientX: number, clientY: number, videoRect: Box, videoWidth: number, videoHeight: number,
): [number, number] | null {
  const at = fractions(clientX, clientY, videoRect, videoWidth, videoHeight);
  if (!at || at.some((value) => value < 0 || value > 1)) return null;
  return [Math.round(at[0] * MAX), Math.round(at[1] * MAX)];
}

/** The nearest point of the picture, for a drag that leaves it. */
export function toAbsClamped(
  clientX: number, clientY: number, videoRect: Box, videoWidth: number, videoHeight: number,
): [number, number] | null {
  const at = fractions(clientX, clientY, videoRect, videoWidth, videoHeight);
  if (!at) return null;
  const clamp = (value: number) => Math.round(Math.min(1, Math.max(0, value)) * MAX);
  return [clamp(at[0]), clamp(at[1])];
}

/** A step of a mouse wheel in pixels and in lines, and the units of 1/120 step that Linux counts in. */
const PIXELS_PER_NOTCH = 100;
const LINES_PER_NOTCH = 3;
const PAGE_NOTCHES = 3;

/** [horizontal, vertical] for Linux, where up is positive, from a WheelEvent, where down is. */
export function wheelUnits(event: { deltaX: number; deltaY: number; deltaMode: number }): [number, number] {
  // Before the deltas: Firefox gives lines only to who asks for the unit first, and pixels to others.
  const mode = event.deltaMode;
  const notches = mode === 1 ? 1 / LINES_PER_NOTCH : mode === 2 ? PAGE_NOTCHES : 1 / PIXELS_PER_NOTCH;
  // 0 - y, not -y, which would make a negative zero.
  return [event.deltaX * notches * 120, 0 - event.deltaY * notches * 120];
}
