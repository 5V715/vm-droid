// One connection to the phone: the signalling socket and the WebRTC peer that goes with it. The phone
// ends both together, see Peer.kt, so this does too and reports it once.

import { AUDIO_BUFFER_MS, setBuffer, VIDEO_BUFFER_MS } from "./playout";

/** The phone takes 256 candidates for a connection; a browser has a handful. */
const MAX_CANDIDATES = 64;
/** For the phone's error message, which travels beside the connection that it ends. */
const GRACE_MS = 500;
const CONNECT_MS = 15_000;

export type Signal =
  | { type: "answer"; sdp: string }
  | { type: "candidate"; candidate: string; sdpMid: string; sdpMLineIndex: number }
  | { type: "error"; message: string };

export function parseSignal(text: string): Signal | null {
  let json: any;
  try {
    json = JSON.parse(text);
  } catch {
    return null;
  }
  if (json?.type === "answer" && typeof json.sdp === "string") return { type: "answer", sdp: json.sdp };
  if (json?.type === "error" && typeof json.message === "string") return { type: "error", message: json.message };
  if (json?.type === "candidate" && typeof json.candidate === "string") {
    const { candidate, sdpMid, sdpMLineIndex } = json;
    return { type: "candidate", candidate, sdpMid, sdpMLineIndex };
  }
  return null;
}

/**
 * H.264 first, which the phone sends unless its settings ask for another codec; the phone then picks that one out of
 * the offer, wherever it stands. Null if the browser has no H.264.
 */
export function preferH264(codecs: RTCRtpCodec[]): RTCRtpCodec[] | null {
  const h264 = (codec: RTCRtpCodec) => codec.mimeType.toLowerCase() === "video/h264";
  if (!codecs.some(h264)) return null;
  return [...codecs.filter(h264), ...codecs.filter((codec) => !h264(codec))];
}

/**
 * Asks for the sound in stereo. Without this, browsers tell the phone that one channel is enough, and
 * play only one.
 */
export function askStereo(sdp: string): string {
  const opus = /^a=rtpmap:(\d+) opus\/48000\/2\r?$/im.exec(sdp)?.[1];
  if (!opus) return sdp;
  return sdp.replace(new RegExp(`^(a=fmtp:${opus} )(?!(?:.*;)?\\s*stereo=)([^\\r\\n]*)`, "m"), "$1$2;stereo=1");
}

export interface LinkEvents {
  /** The phone took the socket, and so this is now its browser. */
  opened(): void;
  /** The data channel is open: there is no picture until the phone learns the window's size. */
  channelOpen(): void;
  /** A message of the phone on the data channel. */
  message(data: Uint8Array): void;
  video(stream: MediaStream): void;
  sound(stream: MediaStream): void;
  /** The phone answered, and will send no sound: the two have no codec for it in common. */
  noSound(): void;
  /** The phone says why it cannot go on. */
  error(message: string): void;
  /** [opened] is whether the socket ever did; if not, the phone refused it or is not there. */
  closed(opened: boolean): void;
}

export interface Link {
  /** False if the channel is not open. */
  send(message: Uint8Array): boolean;
  stats(): Promise<RTCStatsReport | null>;
  /** To be called when what [Environment.smooth] says has changed. */
  rebuffer(): void;
  /** Sends this track to the phone, or none with null. Rejects if the phone does not take one. */
  microphone(track: MediaStreamTrack | null): Promise<void>;
  close(): void;
}

export interface Environment {
  socket(): WebSocket;
  peer(): RTCPeerConnection;
  videoCodecs(): RTCRtpCodec[];
  /** Whether the browser may hold the picture back to play it evenly. */
  smooth(): boolean;
}

export function openLink(environment: Environment, events: LinkEvents): Link {
  const socket = environment.socket();
  let peer: RTCPeerConnection | null = null;
  let channel: RTCDataChannel | null = null;
  /** The picture's. */
  let receiver: RTCRtpReceiver | undefined;
  /** Linux's sound in one direction, this computer's microphone in the other. */
  let audio: RTCRtpTransceiver | null = null;
  let opened = false;
  let done = false;
  let grace: ReturnType<typeof setTimeout> | undefined;
  /** From the start: in a network that drops everything, the socket neither opens nor closes. */
  let connectTimer: ReturnType<typeof setTimeout> | undefined;

  const close = () => {
    done = true;
    clearTimeout(grace);
    clearTimeout(connectTimer);
    channel = null;
    peer?.close();
    socket.close();
  };
  const fail = (message: string) => {
    if (done) return;
    close();
    events.error(message);
  };
  const drop = () => {
    if (done) return;
    close();
    events.closed(opened);
  };
  const dropSoon = () => {
    if (!done) grace ??= setTimeout(drop, GRACE_MS);
  };

  const rebuffer = () => setBuffer(receiver, environment.smooth() ? null : VIDEO_BUFFER_MS);

  const start = async () => {
    const connection = (peer = environment.peer());
    /** Candidates that came before the offer went out, which the phone would not take. */
    let early: string[] | null = [];
    let candidates = 0;

    connection.onicecandidate = ({ candidate }) => {
      if (done || !candidate?.candidate || ++candidates > MAX_CANDIDATES) return;
      const message = JSON.stringify({
        type: "candidate",
        candidate: candidate.candidate,
        sdpMid: candidate.sdpMid ?? "0",
        sdpMLineIndex: candidate.sdpMLineIndex ?? 0,
      });
      if (early) early.push(message);
      else socket.send(message);
    };
    connection.onconnectionstatechange = () => {
      if (connection.connectionState === "failed" || connection.connectionState === "closed") dropSoon();
    };
    connection.ontrack = (event) => {
      if (done) return;
      // Browsers hold the picture back to match the sound of the same stream. What keeps the two apart is that
      // the phone gives them different stream ids (StreamIds.kt); this only avoids joining them again here.
      const stream = new MediaStream([event.track]);
      if (event.track.kind === "video") {
        receiver = event.receiver;
        rebuffer();
        events.video(stream);
      } else {
        setBuffer(event.receiver, AUDIO_BUFFER_MS);
        events.sound(stream);
      }
    };
    socket.onmessage = ({ data }) => {
      const signal = typeof data === "string" ? parseSignal(data) : null;
      if (done || !signal) return;
      // These run one after the other in the peer connection, in the order of the calls.
      if (signal.type === "answer") {
        connection.setRemoteDescription({ type: "answer", sdp: signal.sdp }).then(
          () => {
            if (!done && !["sendrecv", "recvonly"].includes(audio?.currentDirection ?? "")) events.noSound();
          },
          () => fail("The phone's answer could not be used."),
        );
      } else if (signal.type === "candidate") {
        const { type: _, ...candidate } = signal;
        // One that does not work is one way less, not the end.
        connection.addIceCandidate(candidate).catch(() => {});
      } else {
        fail(signal.message);
      }
    };

    const video = connection.addTransceiver("video", { direction: "recvonly" });
    const codecs = preferH264(environment.videoCodecs());
    if (codecs) video.setCodecPreferences?.(codecs);
    // Both ways from the start, with nothing to send yet: a second offer would replace the whole connection on
    // the phone, but a track can be put here at any time without one.
    audio = connection.addTransceiver("audio", { direction: "sendrecv" });
    channel = connection.createDataChannel("control", { ordered: true });
    channel.binaryType = "arraybuffer";
    channel.onopen = () => {
      if (done) return;
      clearTimeout(connectTimer);
      events.channelOpen();
    };
    channel.onclose = dropSoon;
    channel.onmessage = ({ data }) => {
      if (!done && data instanceof ArrayBuffer) events.message(new Uint8Array(data));
    };

    const { type, sdp } = await connection.createOffer();
    const offer = { type, sdp: askStereo(sdp ?? "") };
    await connection.setLocalDescription(offer);
    if (done) return;
    socket.send(JSON.stringify({ type: "offer", sdp: offer.sdp }));
    for (const message of early) socket.send(message);
    early = null;
  };

  socket.onopen = () => {
    if (done) return;
    opened = true;
    events.opened();
    start().catch(() => fail("This browser could not set up the video connection."));
  };
  // An error message sent right before the close has been handled by then.
  socket.onclose = drop;
  connectTimer = setTimeout(drop, CONNECT_MS);

  return {
    send(message) {
      if (done || channel?.readyState !== "open") return false;
      try {
        channel.send(message as Uint8Array<ArrayBuffer>);
        return true;
      } catch {
        return false;
      }
    },
    stats: async () => (done || !peer ? null : peer.getStats().catch(() => null)),
    rebuffer,
    async microphone(track) {
      if (done || audio?.currentDirection !== "sendrecv") {
        if (track) throw new Error("the phone takes no microphone");
        return;
      }
      await audio.sender.replaceTrack(track);
    },
    close,
  };
}
