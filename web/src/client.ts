// Keeps a connection to the phone while the person is logged in: opens it, opens it again when it drops,
// and finds out when to ask for the code instead.

import { Retry } from "./reconnect";
import type { Link, LinkEvents } from "./stream";

export interface View {
  connecting(text: string): void;
  login(): void;
  streaming(): void;
  /** Nothing more happens until the person asks for it. */
  failed(message: string): void;
  video(stream: MediaStream | null): void;
}

export class Client {
  private link: Link | null = null;
  private isOpen = false;
  private readonly retry: Retry;
  /** Counts up with every start and stop, so that what belongs to an earlier one is ignored. */
  private generation = 0;

  constructor(
    private readonly openLink: (events: LinkEvents) => Link,
    /** Whether the phone answers at all. */
    private readonly reachable: () => Promise<boolean>,
    private readonly view: View,
    visible: () => boolean,
  ) {
    this.retry = new Retry(() => this.connect(), visible);
  }

  start() {
    this.stop();
    this.view.connecting("Connecting");
    this.connect();
  }

  stop() {
    this.retry.cancel();
    this.drop();
    this.view.video(null);
  }

  send(message: Uint8Array): boolean {
    return this.isOpen && this.link!.send(message);
  }

  stats(): Promise<RTCStatsReport | null> {
    return this.link?.stats() ?? Promise.resolve(null);
  }

  visibilityChanged() {
    this.retry.visibilityChanged();
  }

  private drop() {
    this.generation++;
    this.isOpen = false;
    this.link?.close();
    this.link = null;
  }

  private connect() {
    this.drop();
    const generation = this.generation;
    const current = () => generation === this.generation;
    try {
      this.link = this.openLink({
        channelOpen: () => {
          if (!current()) return;
          this.isOpen = true;
          this.retry.connected();
          this.view.streaming();
        },
        video: (stream) => current() && this.view.video(stream),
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
    this.drop();
    const generation = this.generation;
    this.view.video(null);
    if (opened) {
      this.view.connecting("Connection lost. Trying again.");
    } else {
      // A browser does not say why a socket did not open: 401 and no network look the same.
      const reachable = await this.reachable();
      if (generation !== this.generation) return;
      if (reachable) return this.view.login();
      this.view.connecting("No connection to the phone. Trying again.");
    }
    this.retry.schedule();
  }
}
