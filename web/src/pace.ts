// How often the pointer's movement goes out: at once after a pause, and then at most every 4 ms. A mouse
// can report 1000 times a second, which neither the phone nor Linux has a use for.

/** 250 per second. */
export const MOVE_INTERVAL_MS = 4;

export class Pace {
  private last = -Infinity;
  private timer: ReturnType<typeof setTimeout> | undefined;

  /** Calls [send] now or as soon as the limit allows. Until then further calls change nothing. */
  request(send: () => void) {
    const wait = this.last + MOVE_INTERVAL_MS - performance.now();
    if (wait <= 0) return send();
    // Once it is due it sends in any case: some browsers make their clock coarse, and it may stand still.
    this.timer ??= setTimeout(() => {
      this.timer = undefined;
      send();
    }, Math.ceil(wait));
  }

  /** Movement went out, also if a click or a key took it along. */
  sent() {
    this.last = performance.now();
    clearTimeout(this.timer);
    this.timer = undefined;
  }
}
