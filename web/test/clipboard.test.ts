import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { clipboardMessages, GuestText, PageClipboard, pasteKeys } from "../src/clipboard";
import { Input } from "../src/input";
import { keyboard } from "../src/keyboard";
import { linuxCode } from "../src/keys";
import { CLIPBOARD, CLIPBOARD_BEGIN, CLIPBOARD_END, CLIPBOARD_LIMIT, CLIPBOARD_PART, CLIPBOARD_PART_SIZE,
  encode, GUEST_CLIPBOARD, GUEST_CLIPBOARD_BEGIN, GUEST_CLIPBOARD_END, GUEST_CLIPBOARD_PART } from "../src/wire";

beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());

const bytes = (text: string) => new TextEncoder().encode(text);
const fromLinux = (text: string) => encode(GUEST_CLIPBOARD, bytes(text));
const settle = () => vi.advanceTimersByTimeAsync(0);
const names = ["ControlLeft", "ShiftLeft", "MetaLeft", "KeyV", "KeyZ", "Period"];

/** A page with a computer's clipboard. What goes to the phone shows as "clip:text" and "KeyV+" or "KeyV-". */
async function page(options: { permission?: string | null; mac?: boolean; api?: boolean; readOnly?: boolean } = {}) {
  const computer = { text: "", focused: true, active: true, read: null as null | (() => Promise<string>), refuse: "" };
  const sent: string[] = [];
  const shown: (string | null)[] = [];
  const written: string[] = [];
  let denied = 0;
  let tooLong = 0;
  const send = (frame: Uint8Array) => {
    const payload = frame.subarray(5);
    if (frame[0] === CLIPBOARD) sent.push(`clip:${new TextDecoder().decode(payload)}`);
    else {
      const view = new DataView(payload.buffer, payload.byteOffset, payload.length);
      for (let at = 0; at < payload.length; at += 8) {
        const name = names.find((entry) => linuxCode(entry) === view.getUint16(at + 2))!;
        sent.push(name + (view.getInt32(at + 4) ? "+" : "-"));
      }
    }
    return true;
  };
  const status = { state: options.permission ?? "granted", onchange: null as null | (() => void) };
  const clipboard = new PageClipboard({
    send,
    api: options.api === false ? undefined : {
      readText: () => computer.read?.() ?? Promise.resolve(computer.text),
      writeText: options.readOnly ? undefined : async (text: string) => {
        if (computer.refuse) throw new DOMException("no", computer.refuse);
        computer.text = text;
        written.push(text);
      },
    },
    permission: async () => {
      if (options.permission === null) throw new TypeError("unknown permission");
      return status;
    },
    active: () => computer.active,
    focused: () => computer.focused,
    linuxText: (text) => shown.push(text),
    denied: () => denied++,
    tooLong: () => tooLong++,
  });
  await settle();
  const input = new Input(send);
  const keys = keyboard(input, options.mac ?? false);
  const pasting = pasteKeys(keys, clipboard, options.mac ?? false);
  let time = 0;
  const event = (code: string, key: string, held: { ctrlKey?: boolean; metaKey?: boolean; repeat?: boolean } = {}) =>
    ({ code, key, ctrlKey: false, metaKey: false, altKey: false, repeat: false, timeStamp: (time += 100), ...held });
  return {
    clipboard, computer, shown, written, status, input,
    denied: () => denied,
    tooLong: () => tooLong,
    down: (...args: Parameters<typeof event>) => pasting.down(event(...args)),
    up: (code: string, key = "x") => pasting.up(event(code, key)),
    pasted: (text: string) => pasting.pasted(text),
    release: () => { pasting.release(); input.releaseAll(); },
    take: () => sent.splice(0),
  };
}

test("unchanged clipboard is not sent again on focus", async () => {
  const { clipboard, computer, take } = await page();
  computer.text = "one";
  await clipboard.sync();
  await clipboard.sync();
  await clipboard.sync();
  expect(take()).toEqual(["clip:one"]);
  computer.text = "two";
  await clipboard.sync();
  computer.text = "";
  await clipboard.sync();
  expect(take()).toEqual(["clip:two"]);
});

test("nothing is read while the desktop is not shown or the page has no focus", async () => {
  const { clipboard, computer, take } = await page();
  computer.text = "secret";
  computer.active = false;
  await clipboard.sync();
  computer.active = true;
  computer.focused = false;
  await clipboard.sync();
  expect(take()).toEqual([]);
});

test("Linux's text is written to the computer and not sent back", async () => {
  const { clipboard, computer, written, take, shown } = await page();
  clipboard.receive(fromLinux("from Linux"));
  await settle();
  await clipboard.sync();
  expect(written).toEqual(["from Linux"]);
  expect(take()).toEqual([]);
  // Windows gives it back with its own line ends.
  clipboard.receive(fromLinux("a\nb"));
  await settle();
  computer.text = "a\r\nb";
  await clipboard.sync();
  expect(take()).toEqual([]);
  expect(shown.filter((text) => text !== null)).toEqual([]);
});

test("without focus Linux's text waits for it, before the computer's is read", async () => {
  const { clipboard, computer, written, take } = await page();
  computer.text = "old";
  await clipboard.sync();
  take();
  computer.focused = false;
  clipboard.receive(fromLinux("from Linux"));
  await settle();
  expect(written).toEqual([]);
  computer.focused = true;
  await clipboard.sync();
  expect(written).toEqual(["from Linux"]);
  expect(take()).toEqual([]);
});

test("a text that cannot be written is offered in the toolbar, and the old one is not sent again", async () => {
  const { clipboard, computer, shown, take } = await page();
  computer.text = "old";
  await clipboard.sync();
  take();
  computer.refuse = "DataError";
  clipboard.receive(fromLinux("from Linux"));
  await settle();
  await clipboard.sync();
  expect(shown.at(-1)).toBe("from Linux");
  expect(take()).toEqual([]);
});

test("a read that Linux's copy overtook is not sent", async () => {
  const { clipboard, computer, take } = await page();
  let answer!: (text: string) => void;
  computer.read = () => new Promise((resolve) => (answer = resolve));
  const reading = clipboard.sync();
  await settle();
  clipboard.receive(fromLinux("newer"));
  answer("older");
  await reading;
  expect(take()).toEqual([]);
});

test("a denied permission switches to the fallback once", async () => {
  const { clipboard, computer, status, denied, shown, written, take } = await page({ permission: "prompt" });
  computer.read = () => {
    status.state = "denied";
    return Promise.reject(new DOMException("denied", "NotAllowedError"));
  };
  await clipboard.sync();
  computer.read = null;
  computer.text = "text";
  await clipboard.sync();
  status.onchange?.();
  expect([denied(), clipboard.direct, take()]).toEqual([1, false, []]);
  clipboard.receive(fromLinux("from Linux"));
  await settle();
  expect([shown.at(-1), written]).toEqual(["from Linux", []]);
  await clipboard.copy();
  expect(written).toEqual(["from Linux"]);
});

test("an earlier denial is told, and browsers without the permission use the fallback", async () => {
  const earlier = await page({ permission: "denied" });
  expect([earlier.denied(), earlier.clipboard.direct]).toEqual([1, false]);
  for (const options of [{ permission: null }, { api: false }]) {
    const other = await page(options);
    expect([other.denied(), other.clipboard.direct]).toEqual([0, false]);
  }
});

test("paste fallback sends the text before the key", async () => {
  const { down, up, pasted, take } = await page({ permission: null });
  down("ControlLeft", "Control", { ctrlKey: true });
  // The browser has to do the paste, so the key is not prevented and not yet sent.
  expect(down("KeyV", "v", { ctrlKey: true })).toBe(false);
  pasted("hello");
  up("KeyV", "v");
  up("ControlLeft", "Control");
  await vi.advanceTimersByTimeAsync(1000);
  expect(take()).toEqual(["ControlLeft+", "clip:hello", "KeyV+", "KeyV-", "ControlLeft-"]);
});

test("in the fallback the key goes even if no paste event comes", async () => {
  const { down, take } = await page({ permission: null });
  down("ControlLeft", "Control", { ctrlKey: true });
  down("KeyV", "v", { ctrlKey: true });
  await vi.advanceTimersByTimeAsync(150);
  expect(take()).toEqual(["ControlLeft+", "KeyV+", "KeyV-"]);
});

test("a paste without keys presses Ctrl+V, and an unchanged text leaves Linux's clipboard alone", async () => {
  const { pasted, take, clipboard } = await page({ permission: null });
  pasted("menu");
  expect(take()).toEqual(["clip:menu", "ControlLeft+", "KeyV+", "KeyV-", "ControlLeft-"]);
  clipboard.receive(fromLinux("from Linux"));
  pasted("menu");
  expect(take()).toEqual(["ControlLeft+", "KeyV+", "KeyV-", "ControlLeft-"]);
});

test("Ctrl+V sends a changed clipboard first, and keys after it keep their order", async () => {
  const { computer, down, up, take } = await page();
  down("ControlLeft", "Control", { ctrlKey: true });
  computer.text = "fresh";
  expect(down("KeyV", "v", { ctrlKey: true })).toBe(true);
  up("KeyV", "v");
  up("ControlLeft", "Control");
  await settle();
  expect(take()).toEqual(["ControlLeft+", "clip:fresh", "KeyV+", "KeyV-", "ControlLeft-"]);
});

test("a slow clipboard does not swallow the key", async () => {
  const { computer, down, up, take } = await page();
  computer.read = () => new Promise(() => {});
  down("ControlLeft", "Control", { ctrlKey: true });
  down("KeyV", "v", { ctrlKey: true });
  up("KeyV", "v");
  await vi.advanceTimersByTimeAsync(149);
  expect(take()).toEqual(["ControlLeft+"]);
  await vi.advanceTimersByTimeAsync(1);
  expect(take()).toEqual(["KeyV+", "KeyV-"]);
});

test("losing the keyboard while the clipboard is read sends the key and then releases all", async () => {
  const { computer, down, release, take } = await page();
  computer.read = () => new Promise(() => {});
  down("ControlLeft", "Control", { ctrlKey: true });
  down("KeyV", "v", { ctrlKey: true });
  release();
  await vi.advanceTimersByTimeAsync(1000);
  expect(take()).toEqual(["ControlLeft+", "KeyV+", "ControlLeft-", "KeyV-"]);
});

test("Cmd+V on a Mac is Ctrl+V in Linux, with and without the clipboard API", async () => {
  for (const permission of ["granted", null]) {
    const { computer, down, up, pasted, take } = await page({ mac: true, permission });
    computer.text = "mac";
    down("MetaLeft", "Meta", { metaKey: true });
    down("KeyV", "v", { metaKey: true });
    if (permission === null) pasted("mac");
    await settle();
    expect(take()).toEqual(
      ["MetaLeft+", "clip:mac", "ControlLeft+", "MetaLeft-", "KeyV+", "KeyV-", "ControlLeft-", "MetaLeft+",
        // So that letting go of Command is no tap of Super.
        "ControlLeft+", "ControlLeft-"],
    );
    up("MetaLeft", "Meta");
    expect(take()).toEqual(["MetaLeft-"]);
  }
});

test("the paste key is the one the computer's layout calls V", async () => {
  const { computer, down, take } = await page();
  computer.text = "dvorak";
  down("Period", "v", { ctrlKey: true });
  await settle();
  expect(take()).toEqual(["clip:dvorak", "Period+"]);
  // And a key that types something else in the place of V is not one.
  computer.text = "more";
  expect(down("KeyV", "k", { ctrlKey: true })).toBe(true);
  expect(take()).toEqual(["KeyV+"]);
});

test("a long text goes in parts, and too long or empty ones not at all", () => {
  expect(clipboardMessages("a".repeat(CLIPBOARD_PART_SIZE))!.map((frame) => frame[0])).toEqual([CLIPBOARD]);
  const long = "é".repeat(CLIPBOARD_LIMIT / 2);
  const frames = clipboardMessages(long)!;
  expect(frames[0]![0]).toBe(CLIPBOARD_BEGIN);
  expect(new DataView(frames[0]!.buffer).getUint32(5)).toBe(CLIPBOARD_LIMIT);
  expect(frames.at(-1)).toEqual(encode(CLIPBOARD_END, new Uint8Array()));
  const parts = frames.slice(1, -1);
  expect(parts.every((frame) => frame[0] === CLIPBOARD_PART && frame.length <= 5 + CLIPBOARD_PART_SIZE)).toBe(true);
  expect(parts.reduce((sum, frame) => sum + frame.length - 5, 0)).toBe(CLIPBOARD_LIMIT);
  expect(clipboardMessages(long + "a")).toBeNull();
  expect(clipboardMessages("")).toBeNull();
});

test("Linux's parts are put together within their bounds", () => {
  const text = new GuestText();
  const begin = (total: number) => {
    const payload = new Uint8Array(4);
    new DataView(payload.buffer).setUint32(0, total);
    return text.receive(encode(GUEST_CLIPBOARD_BEGIN, payload));
  };
  const part = (payload: Uint8Array) => text.receive(encode(GUEST_CLIPBOARD_PART, payload));
  const end = () => text.receive(encode(GUEST_CLIPBOARD_END, new Uint8Array()));
  const all = bytes("Grüße");
  begin(all.length);
  part(all.subarray(0, 3));
  part(all.subarray(3));
  expect(end()).toBe("Grüße");
  for (const total of [0, CLIPBOARD_LIMIT + 1, 0xffffffff]) {
    begin(total);
    part(bytes("a"));
    expect(end()).toBeNull();
  }
  part(bytes("a"));
  expect(end()).toBeNull();
  begin(1);
  part(bytes("ab"));
  part(bytes("a"));
  expect(end()).toBeNull();
  begin(2);
  part(bytes("a"));
  expect(end()).toBeNull();
  begin(1);
  part(Uint8Array.of(0xff));
  expect(end()).toBeNull();
  begin(CLIPBOARD_PART_SIZE + 1);
  part(new Uint8Array(CLIPBOARD_PART_SIZE + 1));
  expect(end()).toBeNull();
  // A new beginning discards what was unfinished, and so does a new connection.
  begin(5);
  part(bytes("old"));
  begin(1);
  part(bytes("n"));
  expect(end()).toBe("n");
  begin(1);
  part(bytes("n"));
  text.reset();
  expect(end()).toBeNull();
  expect(text.receive(fromLinux("short"))).toBe("short");
  expect(text.receive(encode(GUEST_CLIPBOARD, Uint8Array.of(0xff)))).toBeNull();
  expect(text.receive(encode(GUEST_CLIPBOARD, new Uint8Array(CLIPBOARD_LIMIT + 1)))).toBeNull();
  expect(text.receive(Uint8Array.of(GUEST_CLIPBOARD, 0, 0, 0, 9, 97))).toBeNull();
});

test("a paste event that comes after the key has gone only brings the text", async () => {
  const { down, up, pasted, take } = await page({ permission: null });
  down("ControlLeft", "Control", { ctrlKey: true });
  down("KeyV", "v", { ctrlKey: true });
  await vi.advanceTimersByTimeAsync(151);
  // Repeats of the held key are no new press.
  down("KeyV", "v", { ctrlKey: true, repeat: true });
  pasted("fresh");
  expect(take()).toEqual(["ControlLeft+", "KeyV+", "KeyV-", "clip:fresh"]);
  up("KeyV", "v");
  // A later paste from a menu presses the keys again, after another key or a while.
  down("KeyZ", "z", { ctrlKey: true });
  take();
  pasted("menu");
  expect(take()).toContain("KeyV+");
  up("KeyZ", "z");
  down("KeyV", "v", { ctrlKey: true });
  await vi.advanceTimersByTimeAsync(150 + 1000);
  take();
  pasted("later");
  expect(take()).toContain("KeyV+");
});

test("a text over 1 MiB is told and not pasted, with and without the clipboard API", async () => {
  const huge = "é".repeat(CLIPBOARD_LIMIT / 2 + 1);
  const direct = await page();
  direct.computer.text = huge;
  await direct.clipboard.sync();
  await direct.clipboard.sync();
  expect([direct.tooLong(), direct.take()]).toEqual([1, []]);
  direct.down("ControlLeft", "Control", { ctrlKey: true });
  direct.down("KeyV", "v", { ctrlKey: true });
  direct.up("KeyV", "v");
  direct.up("ControlLeft", "Control");
  await settle();
  expect([direct.tooLong(), direct.take()]).toEqual([2, ["ControlLeft+", "ControlLeft-"]]);

  const fallback = await page({ permission: null });
  fallback.down("ControlLeft", "Control", { ctrlKey: true });
  fallback.down("KeyV", "v", { ctrlKey: true });
  fallback.pasted(huge);
  await vi.advanceTimersByTimeAsync(1000);
  fallback.pasted(huge);
  expect([fallback.tooLong(), fallback.take()]).toEqual([2, ["ControlLeft+"]]);
});

test("copying without a way to write records nothing", async () => {
  const { clipboard, pasted, take } = await page({ readOnly: true });
  clipboard.receive(fromLinux("from Linux"));
  await clipboard.copy();
  pasted("from Linux");
  expect(take()).toContain("clip:from Linux");
});

test("a newer copy on the computer wins over Linux's waiting text", async () => {
  const { clipboard, computer, written, take } = await page();
  computer.text = "old";
  await clipboard.sync();
  take();
  computer.focused = false;
  clipboard.receive(fromLinux("from Linux"));
  await settle();
  computer.text = "newer";
  computer.focused = true;
  await clipboard.sync();
  await clipboard.sync();
  expect([take(), written, computer.text]).toEqual([["clip:newer"], [], "newer"]);
  // Something that is no text is newer too.
  computer.focused = false;
  clipboard.receive(fromLinux("again"));
  await settle();
  computer.text = "";
  computer.focused = true;
  await clipboard.sync();
  expect([take(), written]).toEqual([[], []]);
});

test("Linux's waiting text is written while the desktop is not shown, unless the computer has a newer one", async () => {
  const { clipboard, computer, written } = await page();
  computer.focused = false;
  clipboard.receive(fromLinux("from Linux"));
  await settle();
  computer.focused = true;
  computer.active = false;
  await clipboard.sync();
  expect(written).toEqual(["from Linux"]);
});

test("a computer clipboard that was never sent is not taken for a newer one for ever", async () => {
  for (const held of ["é".repeat(CLIPBOARD_LIMIT / 2 + 1), "", "a".repeat(CLIPBOARD_LIMIT + 1)]) {
    const { clipboard, computer, written, take } = await page();
    computer.text = held;
    await clipboard.sync();
    computer.focused = false;
    clipboard.receive(fromLinux("from Linux"));
    await settle();
    computer.focused = true;
    await clipboard.sync();
    expect([written, computer.text, take()]).toEqual([["from Linux"], "from Linux", []]);
  }
});

test("a different text that is too long is newer", async () => {
  const { clipboard, computer, written } = await page();
  computer.text = "a".repeat(CLIPBOARD_LIMIT + 1);
  await clipboard.sync();
  computer.focused = false;
  clipboard.receive(fromLinux("from Linux"));
  await settle();
  computer.text = "a".repeat(CLIPBOARD_LIMIT) + "b";
  computer.focused = true;
  await clipboard.sync();
  expect(written).toEqual([]);
});

test("a menu paste soon after a paste that was in time presses V", async () => {
  for (const second of [false, true]) {
    const { down, up, pasted, take } = await page({ permission: null });
    down("ControlLeft", "Control", { ctrlKey: true });
    down("KeyV", "v", { ctrlKey: true });
    // Or a second press before the first one's paste event.
    if (second) down("KeyV", "v", { ctrlKey: true });
    pasted("fresh");
    up("KeyV", "v");
    up("ControlLeft", "Control");
    await vi.advanceTimersByTimeAsync(300);
    take();
    pasted("menu");
    expect(take()).toEqual(["clip:menu", "ControlLeft+", "KeyV+", "KeyV-", "ControlLeft-"]);
  }
});

test("a refused Cmd+V is no tap of Super in Linux", async () => {
  const huge = "a".repeat(CLIPBOARD_LIMIT + 1);
  for (const permission of ["granted", null]) {
    const { computer, down, up, pasted, take } = await page({ mac: true, permission });
    computer.text = huge;
    down("MetaLeft", "Meta", { metaKey: true });
    down("KeyV", "v", { metaKey: true });
    if (permission === null) pasted(huge);
    await settle();
    up("MetaLeft", "Meta");
    await vi.advanceTimersByTimeAsync(1000);
    expect(take()).toEqual(["MetaLeft+", "ControlLeft+", "ControlLeft-", "MetaLeft-"]);
  }
});

test("a very large clipboard is digested once per look, and not at all when its length says enough", async () => {
  const { clipboard, computer, tooLong } = await page();
  const { imul } = Math;
  let steps = 0;
  Math.imul = (a, b) => (steps++, imul(a, b));
  const looked = async () => {
    steps = 0;
    await clipboard.sync();
    return steps;
  };
  try {
    const size = CLIPBOARD_LIMIT + 1;
    computer.text = "a".repeat(size);
    expect(await looked()).toBe(0);
    // The first look's text is digested now, and let go.
    expect(await looked()).toBe(2 * size);
    expect(await looked()).toBe(size);
    expect(tooLong()).toBe(1);
    computer.text = "a".repeat(size + 1);
    expect(await looked()).toBe(0);
    expect(tooLong()).toBe(2);
    computer.text = "a".repeat(size) + "b";
    expect(await looked()).toBe(2 * (size + 1));
    expect(tooLong()).toBe(3);
  } finally {
    Math.imul = imul;
  }
});
