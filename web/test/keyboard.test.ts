import { expect, test } from "vitest";
import { Input } from "../src/input";
import { keyboard } from "../src/keyboard";
import { linuxCode } from "../src/keys";

/** Feeds browser keys through the rules and collects what reaches Linux as [code name, value]. */
function typing(mac: boolean) {
  const sent: [string, number][] = [];
  const names = ["ControlLeft", "AltRight", "ShiftLeft", "MetaLeft", "MetaRight", "KeyQ", "KeyZ", "CapsLock"];
  const input = new Input((frame) => {
    const view = new DataView(frame.buffer, frame.byteOffset);
    for (let at = 5; at < frame.length; at += 8) {
      const code = view.getUint16(at + 2);
      sent.push([names.find((name) => linuxCode(name) === code)!, view.getInt32(at + 4)]);
    }
    return true;
  });
  const keys = keyboard(input, mac);
  let time = 0;
  const event = (code: string, key: string, repeat = false, after = 100) =>
    ({ code, key, repeat, timeStamp: (time += after) });
  return {
    down: (code: string, key = "x", repeat = false, after?: number) => keys.down(event(code, key, repeat, after)),
    up: (code: string, key = "x") => keys.up(event(code, key)),
    take: () => sent.splice(0),
  };
}

test("keys go down and up, repeats and unknown keys are ignored", () => {
  const { down, up, take } = typing(false);
  down("KeyQ");
  down("KeyQ", "q", true);
  down("Unidentified");
  up("Unidentified");
  up("KeyQ");
  expect(take()).toEqual([["KeyQ", 1], ["KeyQ", 0]]);
});

test("the Control that Windows adds to AltGr goes again", () => {
  const { down, up, take } = typing(false);
  down("ControlLeft", "Control");
  down("AltRight", "AltGraph", false, 1);
  down("KeyQ", "@");
  up("KeyQ");
  up("ControlLeft");
  up("AltRight");
  expect(take()).toEqual([
    ["ControlLeft", 1], ["ControlLeft", 0], ["AltRight", 1], ["KeyQ", 1], ["KeyQ", 0], ["AltRight", 0],
  ]);
});

test("a Control that was pressed on its own stays with AltGr", () => {
  const { down, take } = typing(false);
  down("ControlLeft", "Control");
  down("AltRight", "AltGraph", false, 200);
  expect(take()).toEqual([["ControlLeft", 1], ["AltRight", 1]]);
});

test("on macOS each Command shortcut is pressed again, although no release is reported", () => {
  const { down, up, take } = typing(true);
  down("MetaLeft", "Meta");
  down("KeyZ");
  down("KeyZ");
  down("KeyZ", "z", true);
  up("MetaLeft");
  expect(take()).toEqual([
    ["MetaLeft", 1], ["KeyZ", 1], ["KeyZ", 0], ["KeyZ", 1], ["MetaLeft", 0], ["KeyZ", 0],
  ]);
});

test("on macOS releasing Command spares the modifiers that are still held", () => {
  const { down, up, take } = typing(true);
  down("ShiftLeft", "Shift");
  down("MetaLeft", "Meta");
  down("KeyZ");
  up("MetaLeft");
  expect(take().slice(3)).toEqual([["MetaLeft", 0], ["KeyZ", 0]]);
  up("ShiftLeft");
  expect(take()).toEqual([["ShiftLeft", 0]]);
});

test("elsewhere releasing the Meta key releases only it", () => {
  const { down, up, take } = typing(false);
  down("MetaLeft", "Meta");
  down("KeyZ");
  down("KeyZ");
  up("MetaLeft");
  expect(take()).toEqual([["MetaLeft", 1], ["KeyZ", 1], ["MetaLeft", 0]]);
});

test("on macOS every report of CapsLock is a whole press", () => {
  const { down, up, take } = typing(true);
  down("CapsLock", "CapsLock");
  expect(take()).toEqual([["CapsLock", 1], ["CapsLock", 0]]);
  up("CapsLock");
  expect(take()).toEqual([["CapsLock", 1], ["CapsLock", 0]]);
});

test("elsewhere CapsLock is a key like any other", () => {
  const { down, up, take } = typing(false);
  down("CapsLock", "CapsLock");
  up("CapsLock");
  expect(take()).toEqual([["CapsLock", 1], ["CapsLock", 0]]);
});
