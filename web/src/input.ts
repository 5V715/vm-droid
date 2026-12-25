// What is down in Linux, and on which of its devices: everything pressed gets released again, also when
// the page loses the keyboard or changes between the two kinds of pointer.

import { Pace } from "./pace";
import { ABS_INPUT, encode, EV_ABS, EV_KEY, EV_REL, INPUT, InputEvent, inputEvents, MAX_EVENTS,
  textMessages } from "./wire";

export type Mode = "absolute" | "relative";

export const BTN_LEFT = 0x110;
export const BTN_RIGHT = 0x111;
export const BTN_MIDDLE = 0x112;

const REL_X = 0;
const REL_Y = 1;
const WHEELS = [
  { whole: 6, fine: 12 }, // horizontal
  { whole: 8, fine: 11 }, // vertical
];
const MAX_WHEEL = 120 * 20;

export type Position = [number, number] | null;

export class Input {
  mode: Mode = "absolute";
  private keys = new Set<number>();
  /** Each button and the message type it was pressed with. */
  private buttons = new Map<number, number>();
  private moveAbs: Position = null;
  private moveRel = [0, 0];
  private readonly pace = new Pace();
  /** Hi-res units not yet sent, and those sent that do not make a whole step yet. */
  private wheelRest = [0, 0];
  private wheelStep = [0, 0];

  /** [send] returns false if the message did not go out. */
  constructor(private readonly send: (frame: Uint8Array) => boolean) {}

  keyDown(code: number) {
    if (this.keys.has(code)) return;
    this.flush();
    if (this.emit(INPUT, [[EV_KEY, code, 1]])) this.keys.add(code);
  }

  keyUp(code: number) {
    if (!this.keys.delete(code)) return;
    this.flush();
    this.emit(INPUT, [[EV_KEY, code, 0]]);
  }

  get dragging() {
    return this.buttons.size > 0;
  }

  holds(code: number) {
    return this.keys.has(code);
  }

  /** Presses [codes] in order and releases them in reverse, each on its own so that none is missed. */
  tap(codes: number[]) {
    this.releaseKeys();
    for (const code of codes) this.keyDown(code);
    for (const code of [...codes].reverse()) this.keyUp(code);
  }

  text(text: string) {
    this.flush();
    for (const message of textMessages(text)) this.send(message);
  }

  /** Keeps only the latest position until [flush]. */
  moveTo(position: Position) {
    if (this.mode === "absolute" && position) this.moveAbs = position;
  }

  moveBy(dx: number, dy: number) {
    if (this.mode !== "relative") return;
    this.moveRel[0]! += dx;
    this.moveRel[1]! += dy;
  }

  /** Sends the movement now, or when the limit on moves allows. Buttons, keys and the wheel take it along. */
  moveSoon() {
    if (this.moveAbs || this.moveRel.some((value) => Math.trunc(value) !== 0)) this.pace.request(() => this.flush());
  }

  flush() {
    if (this.moveAbs) {
      const events = this.at(this.moveAbs);
      this.moveAbs = null;
      this.pace.sent();
      this.emit(ABS_INPUT, events);
    }
    const events: InputEvent[] = [];
    [REL_X, REL_Y].forEach((code) => {
      const whole = Math.trunc(this.moveRel[code]!);
      if (whole === 0) return;
      this.moveRel[code]! -= whole;
      events.push([EV_REL, code, whole]);
    });
    if (!events.length) return;
    this.pace.sent();
    this.emit(INPUT, events);
  }

  /** [at] is where the absolute pointer is to be; it is ignored in relative mode. */
  button(button: number, down: boolean, at: Position) {
    const held = this.buttons.get(button);
    if (down === (held !== undefined)) return;
    const type = held ?? this.type();
    // The button's own position replaces one that is still waiting.
    if (type === ABS_INPUT && at) this.moveAbs = null;
    this.flush();
    const events = type === ABS_INPUT && at ? this.at(at) : [];
    events.push([EV_KEY, button, down ? 1 : 0]);
    const sent = this.emit(type, events);
    if (!down) this.buttons.delete(button);
    else if (sent) this.buttons.set(button, type);
  }

  click(button: number, at: Position) {
    this.button(button, true, at);
    this.button(button, false, null);
  }

  /** In 1/120 of a step, with Linux's signs. */
  wheel(horizontal: number, vertical: number) {
    const events: InputEvent[] = [];
    [horizontal, vertical].forEach((delta, axis) => {
      this.wheelRest[axis]! += Math.max(-MAX_WHEEL, Math.min(MAX_WHEEL, delta || 0));
      const fine = Math.trunc(this.wheelRest[axis]!);
      if (fine === 0) return;
      this.wheelRest[axis]! -= fine;
      events.push([EV_REL, WHEELS[axis]!.fine, fine]);
      this.wheelStep[axis]! += fine;
      const whole = Math.trunc(this.wheelStep[axis]! / 120);
      if (whole === 0) return;
      this.wheelStep[axis]! -= whole * 120;
      events.push([EV_REL, WHEELS[axis]!.whole, whole]);
    });
    if (!events.length) return;
    this.flush();
    this.emit(this.type(), events);
  }

  setMode(mode: Mode) {
    if (mode === this.mode) return;
    this.releaseButtons();
    this.moveRel = [0, 0];
    this.mode = mode;
  }

  releaseButtons() {
    // First, so that a drag ends where the pointer was.
    this.flush();
    for (const type of [INPUT, ABS_INPUT]) {
      const events: InputEvent[] = [];
      for (const [button, held] of this.buttons) if (held === type) events.push([EV_KEY, button, 0]);
      if (events.length) this.emit(type, events);
    }
    this.buttons.clear();
  }

  releaseKeys(spare: (code: number) => boolean = () => false) {
    const released = [...this.keys].filter((code) => !spare(code));
    // As with every key, the movement before it goes first.
    if (released.length) this.flush();
    for (const code of released) this.keys.delete(code);
    const events = released.map((code): InputEvent => [EV_KEY, code, 0]);
    for (let start = 0; start < events.length; start += MAX_EVENTS) {
      this.emit(INPUT, events.slice(start, start + MAX_EVENTS));
    }
  }

  releaseAll() {
    this.releaseButtons();
    // Less than a pixel.
    this.moveRel = [0, 0];
    this.releaseKeys();
  }

  private type() {
    return this.mode === "absolute" ? ABS_INPUT : INPUT;
  }

  private at([x, y]: [number, number]): InputEvent[] {
    return [[EV_ABS, 0, x], [EV_ABS, 1, y]];
  }

  private emit(type: number, events: InputEvent[]) {
    return this.send(encode(type, inputEvents(events)));
  }
}
