// The video codec of the picture: what the phone says when H.264 stands in for the wanted one, and the names that the
// statistics show.

import { VIDEO_FALLBACK } from "./wire";

/** By the phone's numbers, see stream/VideoCodec.kt. */
const WANTED = new Map([[1, "AV1"], [2, "HEVC (H.265)"], [3, "VP9"]]);

/** By the names that browsers give codecs, in lower case. Others are shown as they are. */
const NAMES = new Map([["h264", "H.264"], ["av1", "AV1"], ["h265", "HEVC (H.265)"], ["vp9", "VP9"]]);

/** What to tell the person, or null for anything but a correct VIDEO_FALLBACK message. */
export function videoNotice(frame: Uint8Array): string | null {
  if (frame.length !== 5 + 1 || frame[0] !== VIDEO_FALLBACK) return null;
  if (new DataView(frame.buffer, frame.byteOffset, frame.length).getUint32(1) !== 1) return null;
  const name = WANTED.get(frame[5]!);
  return name ? `This browser cannot play ${name}. The picture uses H.264.` : null;
}

/** The codec of a `codec` entry of the browser's statistics, from its `mimeType`, such as "video/H264". */
export function codecName(mimeType: unknown): string | undefined {
  if (typeof mimeType !== "string") return undefined;
  const name = /^video\/([A-Za-z0-9-]{1,16})$/.exec(mimeType)?.[1];
  return name && (NAMES.get(name.toLowerCase()) ?? name);
}
