// Linux's sound, in an audio element of its own: browsers play a video with sound only after a click,
// and the picture must not wait for one.

/** [blocked] until the person clicks or types, [unsupported] if this browser cannot play it at all. */
export type SoundState = "none" | "playing" | "blocked" | "unsupported";

export class Sound {
  private state: SoundState = "none";

  constructor(private readonly player: HTMLAudioElement, private readonly show: (state: SoundState) => void) {}

  /** Null when the connection is gone. */
  play(stream: MediaStream | null) {
    if (stream !== this.player.srcObject) {
      this.player.srcObject = stream;
      if (stream) this.start();
    }
    if (!stream && this.state !== "none") this.set("none");
  }

  /** There is nothing to play on this connection, and never will be. */
  unsupported() {
    this.set("unsupported");
  }

  /** To be called right in the handler of a click or a key: only then may the browser start the sound. */
  gesture() {
    if (this.state === "blocked") this.start();
  }

  /** Returns whether it is muted now. */
  toggleMute(): boolean {
    this.player.muted = !this.player.muted;
    // A browser may have let it play only because it was muted.
    if (!this.player.muted && this.player.srcObject && this.state !== "unsupported") this.start();
    return this.player.muted;
  }

  private start() {
    const stream = this.player.srcObject;
    this.player.play().then(
      () => stream === this.player.srcObject && this.set("playing"),
      (problem) => stream === this.player.srcObject &&
        this.set(problem?.name === "NotSupportedError" ? "unsupported" : "blocked"),
    );
  }

  private set(state: SoundState) {
    this.state = state;
    this.show(state);
  }
}
