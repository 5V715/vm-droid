// When to try again after the connection dropped.

const DELAYS_MS = [1000, 2000, 5000];
/** A connection that holds this long starts the delays over. One that drops at once does not. */
const STABLE_MS = 10_000;

export function delayFor(attempt: number): number {
  return DELAYS_MS[Math.min(attempt, DELAYS_MS.length - 1)]!;
}

export class Retry {
  private attempt = 0;
  private timer: ReturnType<typeof setTimeout> | undefined;
  private stable: ReturnType<typeof setTimeout> | undefined;
  /** A retry that waits for the page to be shown. */
  private waiting = false;

  constructor(private readonly run: () => void, private readonly visible: () => boolean) {}

  schedule() {
    this.cancel();
    this.timer = setTimeout(() => {
      if (this.visible()) this.run();
      else this.waiting = true;
    }, delayFor(this.attempt++));
  }

  connected() {
    clearTimeout(this.stable);
    this.stable = setTimeout(() => (this.attempt = 0), STABLE_MS);
  }

  visibilityChanged() {
    if (!this.waiting || !this.visible()) return;
    this.waiting = false;
    this.run();
  }

  cancel() {
    clearTimeout(this.timer);
    clearTimeout(this.stable);
    this.waiting = false;
  }
}
