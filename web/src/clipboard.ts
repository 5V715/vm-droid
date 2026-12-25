// The text clipboard between this computer and Linux. A text never goes into a log.

import type { keyboard, KeyPress } from "./keyboard";
import { linuxCode } from "./keys";
import { CLIPBOARD, CLIPBOARD_BEGIN, CLIPBOARD_END, CLIPBOARD_LIMIT, CLIPBOARD_PART, CLIPBOARD_PART_SIZE, encode,
  GUEST_CLIPBOARD, GUEST_CLIPBOARD_BEGIN, GUEST_CLIPBOARD_END, GUEST_CLIPBOARD_PART } from "./wire";

/** How long after its key a paste event is still taken to belong to it. */
const LATE_MS = 1000;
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

/**
 * What tells a text on the computer from another: the text, or for one too large to keep its length and
 * a digest (FNV-1a). The clipboard is looked at with every key and click, so the digest is only made when
 * the length does not tell the two apart. Until then the large text is kept after all.
 */
class Mark {
  private readonly length: number;
  private text: string | null;
  private digested = 0;

  constructor(text: string) {
    this.text = text.replace(/\r\n/g, "\n");
    this.length = this.text.length;
  }

  equals(other: Mark): boolean {
    if (this === other) return true;
    if (this.length !== other.length) return false;
    return this.length <= CLIPBOARD_LIMIT ? this.text === other.text : this.digest() === other.digest();
  }

  private digest(): number {
    if (this.text !== null) {
      let digest = 0x811c9dc5;
      for (let at = 0; at < this.length; at++) digest = Math.imul(digest ^ this.text.charCodeAt(at), 0x01000193);
      this.digested = digest;
      this.text = null;
    }
    return this.digested;
  }
}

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
  /** A text is too long for Linux. */
  tooLong(): void;
}

export class PageClipboard {
  /** Whether the clipboard can be read without the person pasting. */
  direct = false;
  private isDenied = false;
  private readonly guest = new GuestText();
  /** What this computer's clipboard holds, as far as the page knows. */
  private known: string | null = null;
  /** The mark of what was last seen there, sent or not. */
  private seen: Mark | null = null;
  private latest: string | null = null;
  /** Linux's text that waits for the focus. */
  private unwritten: string | null = null;
  private writing = Promise.resolve();
  private reading: Promise<boolean> | null = null;
  private received = 0;
  /** The mark of the last text that was too long, so that it is told once and not at every key. */
  private refused: Mark | null = null;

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

  /**
   * Sends this computer's clipboard if it has changed, or else writes Linux's waiting text to it. True
   * if it holds a text that is too long to send.
   */
  sync(): Promise<boolean> {
    // Linux's text is also written while the desktop is not shown, but only after a look at the computer's.
    const wanted = this.environment.active() || this.unwritten !== null;
    if (!this.direct || !wanted || !this.environment.focused()) return Promise.resolve(false);
    return (this.reading ??= this.read().finally(() => (this.reading = null)));
  }

  /** A paste event's text. True if it is too long to send. */
  pasted(text: string): boolean {
    this.seen = new Mark(text);
    // The caller tells, for this paste.
    return this.offer(text, this.seen, false);
  }

  /** A paste was not passed on to Linux. */
  tellTooLong() {
    this.environment.tooLong();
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
    if (text === null || !this.environment.api?.writeText) return;
    try {
      await this.environment.api.writeText(text);
      this.wrote(text);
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
    this.known = this.seen = this.latest = this.unwritten = this.refused = null;
    this.environment.linuxText(null);
  }

  private async read() {
    // A write that runs has to land first, or the older text would be taken for a newer one.
    await this.writing;
    const received = this.received;
    let text: string;
    try {
      // Before anything is written: what was copied on this computer meanwhile is the newer one.
      text = await this.environment.api!.readText!();
    } catch (error) {
      // Also thrown without the focus, which says nothing about the permission.
      if ((error as Error).name === "NotAllowedError" && this.environment.focused()) this.deny();
      return false;
    }
    // Linux copied meanwhile, so what was read may be older than that.
    if (received !== this.received) {
      await this.write();
      return false;
    }
    // Against what was last seen, not what was sent: not all of it can be. An image, say, reads as no
    // text and is newer all the same.
    const now = new Mark(text);
    const newer = this.seen === null ? text !== "" : !now.equals(this.seen);
    this.seen = now;
    if (newer) this.unwritten = null;
    else if (this.unwritten !== null) {
      // Not offered after this: the computer's clipboard now holds Linux's text.
      await this.write();
      return false;
    }
    return this.offer(text, now);
  }

  private wrote(text: string) {
    this.known = text;
    this.seen = new Mark(text);
  }

  /** Sends [text] unless the computer's clipboard is known to hold it already. True if it is too long. */
  private offer(text: string, mark: Mark, tell = true): boolean {
    if (!text) return false;
    if (this.refused !== null && mark.equals(this.refused)) return true;
    if (same(text, this.known)) return false;
    const messages = clipboardMessages(text);
    if (!messages) {
      this.refused = mark;
      if (tell) this.environment.tooLong();
      return true;
    }
    if (messages.every((message) => this.environment.send(message))) this.known = text;
    return false;
  }

  /** One after the other, so that the last text is the one that stays. */
  private write(): Promise<void> {
    return (this.writing = this.writing.then(async () => {
      const text = this.unwritten;
      if (text === null || !this.environment.focused()) return;
      this.unwritten = null;
      try {
        await this.environment.api!.writeText!(text);
        this.wrote(text);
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
  /** Set while a paste event may still come for a key that has already gone. */
  let late: ReturnType<typeof setTimeout> | undefined;

  const forgetLate = () => {
    clearTimeout(late);
    late = undefined;
  };

  /** By the computer's layout; layouts without Latin letters paste with the key in V's place. */
  const isV = (event: Shortcut) =>
    event.key.toLowerCase() === "v" || (event.code === "KeyV" && !/^[a-z]$/i.test(event.key));

  /** [pasted] is whether this press's paste event is what sends it, so that none is still to come. */
  const sendUnsent = (pasted = false) => {
    if (!unsent) return;
    const { code, timer } = unsent;
    unsent = null;
    clearTimeout(timer);
    keys.paste(code);
    forgetLate();
    if (!pasted) late = setTimeout(forgetLate, LATE_MS);
  };

  const pasting = {
    /** True if the browser must not act on the key itself. */
    down(event: Shortcut): boolean {
      if (waiting) {
        waiting.push(() => pasting.down(event));
        return true;
      }
      if (!event.repeat) forgetLate();
      const command = mac && event.metaKey;
      const paste = isV(event) && !event.altKey && !event.repeat;
      if (paste && clipboard.direct && (event.ctrlKey || command)) {
        const queued: (() => void)[] = (waiting = []);
        const done = (tooLong = false) => {
          if (waiting !== queued) return;
          clearTimeout(timer);
          waiting = null;
          // Linux would paste something older than what was meant.
          if (tooLong) {
            keys.withhold();
            clipboard.tellTooLong();
          }
          // Command is not Linux's paste key.
          else if (command) keys.paste(linuxCode(event.code));
          else keys.down(event);
          for (const next of queued) next();
        };
        const timer = setTimeout(() => done(), READ_MS);
        finish = () => done();
        void clipboard.sync().then(done);
        return true;
      }
      // Without the API, only the browser's own paste hands out the text. Such a browser cannot tell
      // whether that is newer than what was copied inside Linux, so it replaces that whenever it differs
      // from the text the page last sent to Linux or copied to this computer.
      if (paste && !clipboard.direct && (mac ? event.metaKey : event.ctrlKey)) {
        sendUnsent();
        // In case no paste event comes, the key still arrives.
        unsent = { code: linuxCode(event.code), timer: setTimeout(() => sendUnsent(), READ_MS) };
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
      const tooLong = clipboard.pasted(text);
      if (tooLong) clipboard.tellTooLong();
      if (unsent) {
        // An earlier press may have left its marker.
        forgetLate();
        if (!tooLong) return sendUnsent(true);
        clearTimeout(unsent.timer);
        unsent = null;
        keys.withhold();
      } else if (late !== undefined) {
        // This press has had its key.
        forgetLate();
      } else if (!tooLong) {
        keys.paste();
      }
    },

    /** Before everything is let go: what is still waiting goes out. */
    release() {
      while (waiting) finish();
      sendUnsent();
    },
  };
  return pasting;
}
