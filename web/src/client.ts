// Keeps a connection to the phone while the person is logged in: opens it, opens it again when it drops,
// and finds out when to ask for the code instead.

import { Retry } from "./reconnect";
import type { Link, LinkEvents } from "./stream";

export interface View {
  connecting(text: string): void;
  login(): void;
  streaming(): void;
  message(data: Uint8Array): void;
  /** Nothing more happens until the person asks for it. */
  failed(message: string): void;
  video(stream: MediaStream | null): void;
  sound(stream: MediaStream | null): void;
  noSound(): void;
  /** After every connection, also after one that never came up. */
  disconnected(): void;
}

/** The other windows of this browser, which share its session: a BroadcastChannel. */
export interface Others {
  postMessage(message: { at: number }): void;
  onmessage: ((event: { data: { at: number } }) => void) | null;
}

export class Client {
  private link: Link | null = null;
  private isOpen = false;
  private readonly retry: Retry;
  /** Between [start] and whatever ends it: connected, connecting or waiting to try again. */
  private running = false;
  /** When this window's socket opened, while it is open. */
  private openedAt: number | null = null;
  /** The socket did not open although the phone answers, and is being tried once more. */
  private secondLook = false;
  /** Counts up with every start and stop, so that what belongs to an earlier one is ignored. */
  private generation = 0;

  constructor(
    private readonly openLink: (events: LinkEvents) => Link,
    /** Whether the phone answers at all. */
    private readonly reachable: () => Promise<boolean>,
    private readonly view: View,
    visible: () => boolean,
    private readonly others?: Others,
  ) {
    this.retry = new Retry(() => this.connect(), visible);
    // The phone serves one socket, so two windows would take it from each other for ever.
    if (others) others.onmessage = ({ data }) => this.takenOver(data.at);
  }

  start() {
    this.stop();
    this.running = true;
    this.view.connecting("Connecting");
    this.connect();
  }

  stop() {
    this.running = false;
    this.secondLook = false;
    this.retry.cancel();
    this.drop();
    this.nothingToPlay();
  }

  send(message: Uint8Array): boolean {
    return this.isOpen && this.link!.send(message);
  }

  stats(): Promise<RTCStatsReport | null> {
    return this.link?.stats() ?? Promise.resolve(null);
  }

  /** Smooth playback was switched. */
  rebuffer() {
    this.link?.rebuffer();
  }

  /** See [Link.microphone]. */
  async microphone(track: MediaStreamTrack | null) {
    if (this.link) await this.link.microphone(track);
    else if (track) throw new Error("not connected");
  }

  visibilityChanged() {
    this.retry.visibilityChanged();
  }

  private takenOver(at: number) {
    // Of two that open at once, each hears of the other: the later one stays.
    if (!this.running || (this.openedAt !== null && this.openedAt > at)) return;
    this.stop();
    this.view.failed("Opened in another window");
  }

  private nothingToPlay() {
    this.view.video(null);
    this.view.sound(null);
    this.view.disconnected();
  }

  private drop() {
    this.generation++;
    this.isOpen = false;
    this.openedAt = null;
    this.link?.close();
    this.link = null;
  }

  private connect() {
    this.drop();
    const generation = this.generation;
    const current = () => generation === this.generation;
    try {
      this.link = this.openLink({
        opened: () => {
          if (!current()) return;
          this.openedAt = Date.now();
          this.others?.postMessage({ at: this.openedAt });
        },
        channelOpen: () => {
          if (!current()) return;
          this.isOpen = true;
          this.retry.connected();
          this.view.streaming();
        },
        message: (data) => current() && this.view.message(data),
        video: (stream) => current() && this.view.video(stream),
        sound: (stream) => current() && this.view.sound(stream),
        noSound: () => current() && this.view.noSound(),
        error: (message) => {
          if (!current()) return;
          this.stop();
          this.view.failed(message);
        },
        closed: (opened) => current() && void this.closed(opened),
      });
    } catch {
      this.view.failed("This browser could not open a connection to the phone.");
    }
  }

  private async closed(opened: boolean) {
    const wasConnected = this.isOpen;
    this.drop();
    const generation = this.generation;
    this.nothingToPlay();
    if (opened) {
      this.secondLook = false;
      this.view.connecting(
        wasConnected ? "Connection lost. Trying again." : "Could not connect to the phone. Trying again.",
      );
    } else {
      // A browser does not say why a socket did not open: 401 and no network look the same.
      const reachable = await this.reachable();
      if (generation !== this.generation) return;
      if (reachable && !this.secondLook) {
        // The network may have come back between the socket and the question, so ask the socket again.
        this.secondLook = true;
        return this.connect();
      }
      this.secondLook = false;
      if (reachable) {
        this.running = false;
        return this.view.login();
      }
      this.view.connecting("No connection to the phone. Trying again.");
    }
    this.retry.schedule();
  }
}
