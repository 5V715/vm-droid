import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { askStereo, openLink, parseSignal, preferH264, type LinkEvents } from "../src/stream";

class FakeStream {
  constructor(readonly tracks: unknown[]) {}
}

beforeEach(() => {
  vi.useFakeTimers();
  vi.stubGlobal("MediaStream", FakeStream);
});
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

class FakeSocket {
  sent: Record<string, unknown>[] = [];
  readyState = 0;
  closed = false;
  onopen?: () => void;
  onclose?: () => void;
  onmessage?: (event: { data: unknown }) => void;
  send(text: string) { this.sent.push(JSON.parse(text)); }
  close() { this.closed = true; }
  open() { this.readyState = 1; this.onopen!(); }
  receive(message: unknown) { this.onmessage!({ data: JSON.stringify(message) }); }
}

class FakeChannel {
  readyState = "connecting";
  binaryType = "blob";
  sent: Uint8Array[] = [];
  onopen?: () => void;
  onclose?: () => void;
  onmessage?: (event: { data: unknown }) => void;
  send(data: Uint8Array) { this.sent.push(data); }
}

class FakePeer {
  calls: unknown[] = [];
  transceivers: Record<string, {
    currentDirection: string | null;
    sender: { replaceTrack(track: unknown): Promise<void> };
    setCodecPreferences(codecs: unknown): void;
  }> = {};
  channel = new FakeChannel();
  connectionState = "new";
  closed = false;
  onicecandidate?: (event: { candidate: unknown }) => void;
  onconnectionstatechange?: () => void;
  ontrack?: (event: unknown) => void;
  addTransceiver(kind: string, init: unknown) {
    this.calls.push(["transceiver", kind, init]);
    return this.transceivers[kind] = {
      currentDirection: null as string | null,
      sender: { replaceTrack: async (track: unknown) => void this.calls.push(["replace", kind, track]) },
      setCodecPreferences: (codecs: unknown) => this.calls.push(["codecs", codecs]),
    };
  }
  createDataChannel(label: string, init: unknown) {
    this.calls.push(["channel", label, init]);
    return this.channel;
  }
  async createOffer() { return { type: "offer", sdp: "the offer" }; }
  async setLocalDescription(description: unknown) {
    this.calls.push(["local", description]);
    // A candidate before the offer went out: the phone would not know whom it is for.
    this.onicecandidate!({ candidate: { candidate: "candidate:early", sdpMid: "0", sdpMLineIndex: 0 } });
  }
  async setRemoteDescription(description: unknown) { this.calls.push(["remote", description]); }
  async addIceCandidate(candidate: unknown) { this.calls.push(["add", candidate]); }
  close() { this.closed = true; }
}

const H264 = { mimeType: "video/H264", clockRate: 90000 };
const VP8 = { mimeType: "video/VP8", clockRate: 90000 };

function open(smooth = false) {
  const settings = { smooth };
  const streams: unknown[] = [];
  const socket = new FakeSocket();
  const peer = new FakePeer();
  const log: unknown[] = [];
  const events: LinkEvents = {
    opened: () => log.push("opened"),
    channelOpen: () => log.push("channelOpen"),
    message: (data) => log.push(["message", [...data]]),
    video: (stream) => (streams.push(stream), log.push("video")),
    sound: (stream) => (streams.push(stream), log.push("sound")),
    noSound: () => log.push("noSound"),
    error: (message) => log.push(["error", message]),
    closed: (opened) => log.push(["closed", opened]),
  };
  const link = openLink(
    {
      socket: () => socket as never,
      peer: () => peer as never,
      videoCodecs: () => [VP8, H264] as never,
      smooth: () => settings.smooth,
    },
    events,
  );
  return { socket, peer, log, link, settings, streams };
}

test("the browser offers, then candidates follow and the answer is applied", async () => {
  const { socket, peer } = open();
  socket.open();
  await vi.advanceTimersByTimeAsync(0);
  expect(peer.calls).toEqual([
    ["transceiver", "video", { direction: "recvonly" }],
    ["codecs", [H264, VP8]],
    ["transceiver", "audio", { direction: "sendrecv" }],
    ["channel", "control", { ordered: true }],
    ["local", { type: "offer", sdp: "the offer" }],
  ]);
  expect(peer.channel.binaryType).toBe("arraybuffer");
  expect(socket.sent).toEqual([
    { type: "offer", sdp: "the offer" },
    { type: "candidate", candidate: "candidate:early", sdpMid: "0", sdpMLineIndex: 0 },
  ]);

  peer.onicecandidate!({ candidate: { candidate: "", sdpMid: "0", sdpMLineIndex: 0 } });
  peer.onicecandidate!({ candidate: null });
  expect(socket.sent.length).toBe(2);

  socket.receive({ type: "answer", sdp: "the answer" });
  socket.receive({ type: "candidate", candidate: "candidate:phone", sdpMid: "0", sdpMLineIndex: 0 });
  await vi.advanceTimersByTimeAsync(0);
  expect(peer.calls.slice(5)).toEqual([
    ["remote", { type: "answer", sdp: "the answer" }],
    ["add", { candidate: "candidate:phone", sdpMid: "0", sdpMLineIndex: 0 }],
  ]);
});

test("messages go out only while the channel is open", async () => {
  const { socket, peer, log, link } = open();
  socket.open();
  await vi.advanceTimersByTimeAsync(0);
  expect(link.send(new Uint8Array([1]))).toBe(false);
  peer.channel.readyState = "open";
  peer.channel.onopen!();
  expect(log).toEqual(["opened", "channelOpen"]);
  expect(link.send(new Uint8Array([2]))).toBe(true);
  expect(peer.channel.sent).toEqual([new Uint8Array([2])]);
  peer.channel.onmessage!({ data: new Uint8Array([21, 3]).buffer });
  peer.channel.onmessage!({ data: "not binary" });
  expect(log.splice(2)).toEqual([["message", [21, 3]]]);
});

test("a socket that never opens is reported as such, once", () => {
  const { socket, log } = open();
  socket.onclose!();
  socket.onclose!();
  vi.advanceTimersByTime(60000);
  expect(log).toEqual([["closed", false]]);
});

test("the phone's error wins over the channel closing a moment earlier", async () => {
  const { socket, peer, log } = open();
  socket.open();
  await vi.advanceTimersByTimeAsync(0);
  peer.channel.onclose!();
  socket.receive({ type: "error", message: "The connection failed." });
  vi.advanceTimersByTime(60000);
  expect(log).toEqual(["opened", ["error", "The connection failed."]]);
  expect(peer.closed && socket.closed).toBe(true);
});

test("a failed peer connection closes everything and is reported", async () => {
  const { socket, peer, log } = open();
  socket.open();
  await vi.advanceTimersByTimeAsync(0);
  peer.connectionState = "failed";
  peer.onconnectionstatechange!();
  vi.advanceTimersByTime(500);
  expect(log).toEqual(["opened", ["closed", true]]);
  expect(peer.closed && socket.closed).toBe(true);
});

test("a connection that never comes up is given up", async () => {
  const { socket, log } = open();
  socket.open();
  await vi.advanceTimersByTimeAsync(20000);
  expect(log).toEqual(["opened", ["closed", true]]);
});

test("a socket that neither opens nor closes is given up", () => {
  const { socket, log } = open();
  vi.advanceTimersByTime(14999);
  expect(log).toEqual([]);
  vi.advanceTimersByTime(1);
  expect(log).toEqual([["closed", false]]);
  expect(socket.closed).toBe(true);
});

test("after close nothing is reported any more", async () => {
  const { socket, peer, log, link } = open();
  socket.open();
  await vi.advanceTimersByTimeAsync(0);
  link.close();
  socket.onclose!();
  vi.advanceTimersByTime(60000);
  expect(log).toEqual(["opened"]);
  expect(peer.closed && socket.closed).toBe(true);
});

test("only known signalling messages are taken", () => {
  for (const text of ["", "x", "null", "1", '{"type":"answer"}', '{"type":"offer","sdp":"x"}',
    '{"type":"candidate","candidate":1}']) {
    expect(parseSignal(text)).toBeNull();
  }
  expect(parseSignal('{"type":"error","message":"m"}')).toEqual({ type: "error", message: "m" });
});

test("H.264 comes first and nothing is dropped", () => {
  expect(preferH264([VP8, H264] as never)).toEqual([H264, VP8]);
  expect(preferH264([VP8] as never)).toBeNull();
});

test("picture and sound are told apart", async () => {
  const { socket, peer, log, streams } = open();
  socket.open();
  await vi.advanceTimersByTimeAsync(0);
  // The phone's different stream ids keep them apart; the page must not join them again in one element.
  const shared = [{}];
  peer.ontrack!({ track: { kind: "audio" }, streams: shared, receiver: {} });
  peer.ontrack!({ track: { kind: "video" }, streams: shared, receiver: {} });
  expect(log).toEqual(["opened", "sound", "video"]);
  expect(streams).toEqual([new FakeStream([{ kind: "audio" }]), new FakeStream([{ kind: "video" }])]);
});

test("the picture is not held back, the sound by 40 ms, on every connection", async () => {
  for (let connection = 0; connection < 2; connection++) {
    const { socket, peer } = open();
    socket.open();
    await vi.advanceTimersByTimeAsync(0);
    const [sound, picture] = [{ jitterBufferTarget: null }, { jitterBufferTarget: null, playoutDelayHint: null }];
    peer.ontrack!({ track: { kind: "audio" }, streams: [], receiver: sound });
    peer.ontrack!({ track: { kind: "video" }, streams: [], receiver: picture });
    expect(sound).toEqual({ jitterBufferTarget: 40 });
    expect(picture).toEqual({ jitterBufferTarget: 0, playoutDelayHint: 0 });
  }
});

test("smooth playback leaves the picture's buffer to the browser, at once and on the next connection", async () => {
  const { socket, peer, link, settings } = open();
  // Before there is a picture.
  link.rebuffer();
  socket.open();
  await vi.advanceTimersByTimeAsync(0);
  const picture = { jitterBufferTarget: null };
  const sound = { jitterBufferTarget: null };
  peer.ontrack!({ track: { kind: "video" }, streams: [], receiver: picture });
  peer.ontrack!({ track: { kind: "audio" }, streams: [], receiver: sound });
  settings.smooth = true;
  link.rebuffer();
  expect([picture, sound]).toEqual([{ jitterBufferTarget: null }, { jitterBufferTarget: 40 }]);
  settings.smooth = false;
  link.rebuffer();
  expect(picture).toEqual({ jitterBufferTarget: 0 });

  const next = open(true);
  next.socket.open();
  await vi.advanceTimersByTimeAsync(0);
  const other = { jitterBufferTarget: 7 };
  next.peer.ontrack!({ track: { kind: "video" }, streams: [], receiver: other });
  expect(other).toEqual({ jitterBufferTarget: null });
});

test("Opus is asked for in stereo, once, and nothing else changes", () => {
  const sdp = (opus: string) => [
    "m=audio 9 UDP/TLS/RTP/SAVPF 111 63", "a=rtpmap:111 opus/48000/2", `a=fmtp:111 ${opus}`,
    "a=rtpmap:63 red/48000/2", "a=fmtp:63 111/111", "m=video 9 UDP/TLS/RTP/SAVPF 96", "a=fmtp:96 profile-level-id=42e01f", "",
  ].join("\r\n");
  const stereo = sdp("minptime=10;useinbandfec=1;stereo=1");
  expect(askStereo(sdp("minptime=10;useinbandfec=1"))).toBe(stereo);
  expect(askStereo(stereo)).toBe(stereo);
  // Firefox asks by itself.
  expect(askStereo(sdp("maxplaybackrate=48000;stereo=1;useinbandfec=1"))).toBe(sdp("maxplaybackrate=48000;stereo=1;useinbandfec=1"));
  expect(askStereo(sdp("sprop-stereo=1"))).toBe(sdp("sprop-stereo=1;stereo=1"));
  expect(askStereo("the offer")).toBe("the offer");
});

test("an answer without sound is reported, one with it is not", async () => {
  for (const [direction, expected] of [["sendrecv", ["opened"]], ["recvonly", ["opened"]], ["inactive", ["opened", "noSound"]], [null, ["opened", "noSound"]]] as const) {
    const { socket, peer, log } = open();
    socket.open();
    await vi.advanceTimersByTimeAsync(0);
    expect(log).toEqual(["opened"]);
    peer.transceivers.audio!.currentDirection = direction;
    socket.receive({ type: "answer", sdp: "the answer" });
    await vi.advanceTimersByTimeAsync(0);
    expect(log).toEqual(expected);
  }
});

test("the microphone goes on the sound's transceiver, once the phone has agreed to take it", async () => {
  const { socket, peer, link } = open();
  await expect(link.microphone("track" as never)).rejects.toThrow();
  socket.open();
  await vi.advanceTimersByTimeAsync(0);
  const calls = () => peer.calls.filter((call) => (call as unknown[])[0] === "replace");
  for (const direction of [null, "recvonly", "inactive"]) {
    peer.transceivers.audio!.currentDirection = direction;
    await expect(link.microphone("track" as never)).rejects.toThrow();
  }
  expect(calls()).toEqual([]);
  peer.transceivers.audio!.currentDirection = "sendrecv";
  await link.microphone("track" as never);
  await link.microphone(null);
  expect(calls()).toEqual([["replace", "audio", "track"], ["replace", "audio", null]]);
  link.close();
  await expect(link.microphone("track" as never)).rejects.toThrow();
  // To take it away is always possible.
  await link.microphone(null);
  expect(calls().length).toBe(2);
});

test("a connection closed while the answer is applied reports nothing", async () => {
  const { socket, log, link } = open();
  socket.open();
  await vi.advanceTimersByTimeAsync(0);
  socket.receive({ type: "answer", sdp: "the answer" });
  link.close();
  await vi.advanceTimersByTimeAsync(0);
  expect(log).toEqual(["opened"]);
});
