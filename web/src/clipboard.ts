// The text clipboard between this computer and Linux. A text never goes into a log.

import type { keyboard, KeyPress } from "./keyboard";
import { linuxCode } from "./keys";
import { CLIPBOARD, CLIPBOARD_BEGIN, CLIPBOARD_END, CLIPBOARD_LIMIT, CLIPBOARD_PART, CLIPBOARD_PART_SIZE, encode,
  GUEST_CLIPBOARD, GUEST_CLIPBOARD_BEGIN, GUEST_CLIPBOARD_END, GUEST_CLIPBOARD_PART } from "./wire";

/** A read of the clipboard may wait this long for its key: a permission prompt can stay open for ever. */
const READ_MS = 150;

/** The messages for [text], or null if it is empty or too long. */
export function clipboardMessages(text: string): Uint8Array[] | null {
  // Never fewer bytes than code units, so a huge text is not even encoded.
  if (!text || text.length > CLIPBOARD_LIMIT) return null;
  const bytes = new TextEncoder().encode(text);
  if (bytes.length > CLIPBOARD_LIMIT) return null;
  if (bytes.length <= CLIPBOARD_PART_SIZE) return [encode(CLIPBOARD, bytes)];
  const length = new Uint8Array(4);
  new DataView(length.buffer).setUint32(0, bytes.length);
  const messages = [encode(CLIPBOARD_BEGIN, length)];
  for (let start = 0; start < bytes.length; start += CLIPBOARD_PART_SIZE) {
    messages.push(encode(CLIPBOARD_PART, bytes.subarray(start, start + CLIPBOARD_PART_SIZE)));
  }
  messages.push(encode(CLIPBOARD_END, new Uint8Array()));
  return messages;
}

/** Linux's text from the phone's messages, whole or in parts, see stream/ClipboardParts.kt. */
export class GuestText {
  private buffer: Uint8Array | null = null;
  private filled = 0;

  reset() {
    this.buffer = null;
    this.filled = 0;
  }

  /** The text, once it is complete. Whatever is wrong drops it as a whole. */
  receive(frame: Uint8Array): string | null {
    if (frame.length < 5) return null;
    const view = new DataView(frame.buffer, frame.byteOffset, frame.length);
    if (view.getUint32(1) !== frame.length - 5) return null;
    const payload = frame.subarray(5);
    switch (frame[0]) {
      case GUEST_CLIPBOARD:
        return payload.length <= CLIPBOARD_LIMIT ? decode(payload) : null;
      case GUEST_CLIPBOARD_BEGIN: {
        this.reset();
        const length = payload.length === 4 ? view.getUint32(5) : 0;
        if (length >= 1 && length <= CLIPBOARD_LIMIT) this.buffer = new Uint8Array(length);
        return null;
      }
      case GUEST_CLIPBOARD_PART:
        if (!this.buffer) return null;
        if (payload.length > CLIPBOARD_PART_SIZE || payload.length > this.buffer.length - this.filled) this.reset();
        else {
          this.buffer.set(payload, this.filled);
          this.filled += payload.length;
        }
        return null;
      case GUEST_CLIPBOARD_END: {
        const complete = payload.length === 0 && this.filled === this.buffer?.length ? this.buffer : null;
        this.reset();
        return complete && decode(complete);
      }
      default:
        return null;
    }
  }
}

function decode(bytes: Uint8Array): string | null {
  try {
    return new TextDecoder("utf-8", { fatal: true, ignoreBOM: true }).decode(bytes) || null;
  } catch {
    return null;
  }
}

/** Windows gives a text back with its own line ends, which makes it no other text. */
const same = (text: string, other: string | null) =>
  other !== null && text.replace(/\r\n/g, "\n") === other.replace(/\r\n/g, "\n");

export interface ClipboardEnvironment {
  send(frame: Uint8Array): boolean;
  /** navigator.clipboard, or less of it. */
  api?: { readText?(): Promise<string>; writeText?(text: string): Promise<void> };
  /** For "clipboard-read". Rejects in browsers that do not know it, which ask at every read instead. */
  permission(): Promise<{ state: string; onchange: unknown }>;
  /** Whether the desktop is what the page shows. */
  active(): boolean;
  /** Whether the document has the focus, without which the clipboard cannot be used. */
  focused(): boolean;
  /** Linux's text to offer for copying by hand, or null to take the offer back. */
  linuxText(text: string | null): void;
  denied(): void;
}

export class PageClipboard {
  /** Whether the clipboard can be read without the person pasting. */
  direct = false;
  private isDenied = false;
  private readonly guest = new GuestText();
  /** What this computer's clipboard holds, as far as the page knows. */
  private known: string | null = null;
  private latest: string | null = null;
  /** Linux's text that waits for the focus. */
  private unwritten: string | null = null;
  private writing = Promise.resolve();
  private reading: Promise<void> | null = null;
  private received = 0;

  constructor(private readonly environment: ClipboardEnvironment) {
    if (!environment.api?.readText || !environment.api.writeText) return;
    environment.permission().then((status) => {
      const check = () => {
        if (status.state === "denied") this.deny();
      };
      status.onchange = check;
      this.direct = !this.isDenied;
      check();
    }, () => {});
  }

  /** Sends this computer's clipboard if it has changed. */
  sync(): Promise<void> {
    if (!this.direct || !this.environment.active() || !this.environment.focused()) return Promise.resolve();
    return (this.reading ??= this.read().finally(() => (this.reading = null)));
  }

  /** The window got the focus. */
  focus(): Promise<void> {
    void this.write();
    return this.sync();
  }

  /** A paste event's text. */
  pasted(text: string) {
    this.offer(text);
  }

  /** A message from the phone. */
  receive(frame: Uint8Array) {
    const text = this.guest.receive(frame);
    if (text === null) return;
    this.received++;
    this.latest = text;
    if (!this.direct) return this.environment.linuxText(text);
    this.unwritten = text;
    void this.write();
  }

  /** The toolbar's button: from a click, every browser allows writing. */
  async copy() {
    const text = this.latest;
    if (text === null) return;
    try {
      await this.environment.api?.writeText?.(text);
      this.known = text;
    } catch {
      // The button is still there.
    }
  }

  /** A new channel: what an old one left unfinished never comes. */
  connected() {
    this.guest.reset();
  }

  /** Logged out, or the VM ended: the next one knows nothing of these. */
  forget() {
    this.guest.reset();
    this.known = this.latest = this.unwritten = null;
    this.environment.linuxText(null);
  }

  private async read() {
    // First, or the computer's older text would replace Linux's newer one.
    await this.write();
    const received = this.received;
    let text: string;
    try {
      text = await this.environment.api!.readText!();
    } catch (error) {
      // Also thrown without the focus, which says nothing about the permission.
      if ((error as Error).name === "NotAllowedError" && this.environment.focused()) this.deny();
      return;
    }
    // Linux copied meanwhile, so what was read may be older than that.
    if (received === this.received) this.offer(text);
  }

  private offer(text: string) {
    if (!text || same(text, this.known)) return;
    const messages = clipboardMessages(text);
    if (!messages || messages.every((message) => this.environment.send(message))) this.known = text;
  }

  /** One after the other, so that the last text is the one that stays. */
  private write(): Promise<void> {
    return (this.writing = this.writing.then(async () => {
      const text = this.unwritten;
      if (text === null || !this.environment.focused()) return;
      this.unwritten = null;
      try {
        await this.environment.api!.writeText!(text);
        this.known = text;
        this.environment.linuxText(null);
      } catch {
        if (this.environment.focused()) this.environment.linuxText(text);
        else this.unwritten ??= text;
      }
    }));
  }

  private deny() {
    if (this.isDenied) return;
    this.isDenied = true;
    this.direct = false;
    this.unwritten = null;
    this.environment.denied();
    if (this.latest !== null) this.environment.linuxText(this.latest);
  }
}

export interface Shortcut extends KeyPress {
  ctrlKey: boolean;
  metaKey: boolean;
  altKey: boolean;
}

/**
 * The keys on their way to Linux, with the clipboard going ahead of a paste. [mac] is whether Command
 * is the browser's paste key.
 */
export function pasteKeys(keys: ReturnType<typeof keyboard>, clipboard: PageClipboard, mac: boolean) {
  /** While the clipboard is read for a paste: what was typed since, so that it keeps its order. */
  let waiting: (() => void)[] | null = null;
  let finish = () => {};
  /** While the browser is left to paste: the key that is still to be sent. */
  let unsent: { code: number | undefined; timer: ReturnType<typeof setTimeout> } | null = null;

  /** By the computer's layout; layouts without Latin letters paste with the key in V's place. */
  const isV = (event: Shortcut) =>
    event.key.toLowerCase() === "v" || (event.code === "KeyV" && !/^[a-z]$/i.test(event.key));

  const sendUnsent = () => {
    if (!unsent) return;
    const { code, timer } = unsent;
    unsent = null;
    clearTimeout(timer);
    keys.paste(code);
  };

  const pasting = {
    /** True if the browser must not act on the key itself. */
    down(event: Shortcut): boolean {
      if (waiting) {
        waiting.push(() => pasting.down(event));
        return true;
      }
      const command = mac && event.metaKey;
      const paste = isV(event) && !event.altKey && !event.repeat;
      if (paste && clipboard.direct && (event.ctrlKey || command)) {
        const queued: (() => void)[] = (waiting = []);
        const done = () => {
          if (waiting !== queued) return;
          clearTimeout(timer);
          waiting = null;
          // Command is not Linux's paste key.
          if (command) keys.paste(linuxCode(event.code));
          else keys.down(event);
          for (const next of queued) next();
        };
        const timer = setTimeout(done, READ_MS);
        finish = done;
        void clipboard.sync().then(done);
        return true;
      }
      // Without the API, only the browser's own paste hands out the text.
      if (paste && !clipboard.direct && (mac ? event.metaKey : event.ctrlKey)) {
        sendUnsent();
        // In case no paste event comes, the key still arrives.
        unsent = { code: linuxCode(event.code), timer: setTimeout(sendUnsent, READ_MS) };
        return false;
      }
      keys.down(event);
      return true;
    },

    up(event: KeyPress) {
      if (waiting) waiting.push(() => pasting.up(event));
      else keys.up(event);
    },

    /** The browser pasted, after its key or from a menu. */
    pasted(text: string) {
      clipboard.pasted(text);
      if (unsent) sendUnsent();
      else keys.paste();
    },

    /** Before everything is let go: what is still waiting goes out. */
    release() {
      while (waiting) finish();
      sendUnsent();
    },
  };
  return pasting;
}
