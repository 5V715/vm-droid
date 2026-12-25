// This computer's microphone, for programs in Linux. It is asked for only by a click on the button, never
// because Linux wants it: that only shows a hint.

import { encode, MIC_STATE, MIC_WANTED } from "./wire";

const HIDDEN_MS = 60_000;

export const REFUSED = "This browser did not allow the microphone.";
export const NOT_CONNECTED = "The microphone could not be connected to Linux.";

/** [asking] while the browser asks the person. */
export type MicState = "off" | "asking" | "on";

export interface MicEnvironment {
  /** getUserMedia, or null where there is none. */
  capture: ((constraints: MediaStreamConstraints) => Promise<MediaStream>) | null;
  /** Puts the track on the connection, or takes it away with null. Rejects if the phone does not take one. */
  attach(track: MediaStreamTrack | null): Promise<void>;
  send(message: Uint8Array): boolean;
  /** [hint] is whether to say that a program in Linux is waiting for a microphone. */
  show(state: MicState, hint: boolean): void;
  problem(text: string): void;
}

export class Microphone {
  private state: MicState = "off";
  private open = false;
  private wanted = false;
  private track: MediaStreamTrack | null = null;
  /** Counts up with every switching on and off, so that a late answer of the browser is recognised. */
  private turn = 0;
  /** Set while the tab is hidden. */
  private timer: ReturnType<typeof setTimeout> | undefined;

  constructor(private readonly environment: MicEnvironment) {}

  connected() {
    this.open = true;
  }

  disconnected() {
    this.open = false;
    this.wanted = false;
    this.off();
  }

  /** Only to be called right in the handler of a click on the button. */
  toggle() {
    if (this.state !== "off") this.off();
    else if (!this.open) return;
    else if (this.environment.capture) void this.on(this.environment.capture);
    else this.environment.problem(REFUSED);
  }

  /** Whether [frame] was the phone's message about this, also if it was a broken one. */
  receive(frame: Uint8Array): boolean {
    if (frame[0] !== MIC_WANTED) return false;
    const value = frame[5];
    const whole = frame.length === 6 && frame[1] === 0 && frame[2] === 0 && frame[3] === 0 && frame[4] === 1;
    if (whole && (value === 0 || value === 1)) {
      this.wanted = value === 1;
      this.show(this.state);
    }
    return true;
  }

  visibilityChanged(visible: boolean) {
    if (visible) {
      clearTimeout(this.timer);
      this.timer = undefined;
    } else {
      this.timer ??= setTimeout(() => this.off(), HIDDEN_MS);
    }
  }

  private async on(capture: NonNullable<MicEnvironment["capture"]>) {
    const turn = ++this.turn;
    this.show("asking");
    let stream: MediaStream;
    try {
      stream = await capture({ audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true } });
    } catch {
      if (turn === this.turn) this.fail(REFUSED);
      return;
    }
    // Nobody waits for it any more.
    if (turn !== this.turn) return stream.getTracks().forEach((track) => track.stop());
    const track = stream.getAudioTracks()[0];
    if (!track) return this.fail(REFUSED);
    this.track = track;
    // Unplugged, or the permission was taken back.
    track.onended = () => this.track === track && this.off();
    try {
      await this.environment.attach(track);
    } catch {
      if (turn === this.turn) this.fail(NOT_CONNECTED);
      return;
    }
    // If it was switched off meanwhile, that has stopped the track too.
    if (turn !== this.turn) return;
    if (this.tell(true)) this.show("on");
    else this.fail(NOT_CONNECTED);
  }

  private off() {
    this.turn++;
    const track = this.track;
    this.track = null;
    if (track) {
      track.onended = null;
      track.stop();
      if (this.state === "on") this.tell(false);
      this.environment.attach(null).catch(() => {});
    }
    this.show("off");
  }

  private fail(problem: string) {
    this.off();
    this.environment.problem(problem);
  }

  private tell(on: boolean): boolean {
    return this.environment.send(encode(MIC_STATE, new Uint8Array([on ? 1 : 0])));
  }

  private show(state: MicState) {
    this.state = state;
    this.environment.show(state, this.wanted && state === "off");
  }
}
