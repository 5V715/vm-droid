// What fingers on the picture mean: one moves the pointer, taps to click and rests to right-click, two
// scroll. Takes the time from outside; [tick] is to be called at [deadline].

export type TouchAction =
  | { type: "move" | "leftClick" | "rightClick"; x: number; y: number }
  /** The fingers' movement in pixels. */
  | { type: "scroll"; dx: number; dy: number };

const TAP_MS = 300;
const LONG_PRESS_MS = 500;
const SLOP_PX = 10;

export class Touches {
  private fingers = new Map<number, { x: number; y: number }>();
  /** resting: down and not moved; spent: a long press has clicked. */
  private state: "resting" | "moving" | "spent" | "scrolling" = "resting";
  private start = { x: 0, y: 0, time: 0 };

  down(id: number, x: number, y: number, time: number): TouchAction[] {
    this.fingers.set(id, { x, y });
    if (this.fingers.size > 1) {
      this.state = "scrolling";
      return [];
    }
    this.state = "resting";
    this.start = { x, y, time };
    return [{ type: "move", x, y }];
  }

  move(id: number, x: number, y: number, time: number): TouchAction[] {
    const finger = this.fingers.get(id);
    if (!finger) return [];
    // A long press whose timer has not run yet.
    const late = this.tick(time);
    const dx = x - finger.x;
    const dy = y - finger.y;
    this.fingers.set(id, { x, y });
    if (this.state === "scrolling") {
      // Half, because it is the average of two fingers and each reports on its own.
      return this.fingers.size < 2 ? [] : [{ type: "scroll", dx: dx / 2, dy: dy / 2 }];
    }
    const far = Math.hypot(x - this.start.x, y - this.start.y) > SLOP_PX;
    if (this.state === "resting" && far) this.state = "moving";
    // Within the slop the pointer stays, so that a tap or long press clicks where it began. After a long
    // press it moves again only beyond it.
    if (this.state === "moving" || (this.state === "spent" && far)) return [...late, { type: "move", x, y }];
    return late;
  }

  up(id: number, time: number): TouchAction[] {
    if (!this.fingers.has(id)) return [];
    // A long press whose timer has not run yet.
    const late = this.tick(time);
    this.fingers.delete(id);
    if (late.length || this.state !== "resting" || time - this.start.time > TAP_MS) return late;
    return [{ type: "leftClick", x: this.start.x, y: this.start.y }];
  }

  cancel(id: number) {
    if (this.fingers.delete(id) && this.state === "resting") this.state = "spent";
  }

  reset() {
    this.fingers.clear();
    this.state = "resting";
  }

  tick(time: number): TouchAction[] {
    const deadline = this.deadline();
    if (deadline === null || time < deadline) return [];
    this.state = "spent";
    return [{ type: "rightClick", x: this.start.x, y: this.start.y }];
  }

  deadline(): number | null {
    return this.state === "resting" && this.fingers.size === 1 ? this.start.time + LONG_PRESS_MS : null;
  }
}
