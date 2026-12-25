import { describe, expect, test } from "vitest";
import { linuxCode } from "../src/keys";

test("letters, digits and modifiers map to Linux codes", () => {
  const expected: Record<string, number> = {
    KeyA: 30, KeyZ: 44, Digit1: 2, Digit0: 11, Enter: 28, Escape: 1, ShiftLeft: 42, ShiftRight: 54,
    ControlLeft: 29, ControlRight: 97, AltLeft: 56, AltRight: 100, MetaLeft: 125, MetaRight: 126,
    IntlBackslash: 86, ContextMenu: 127, Delete: 111, F1: 59, F11: 87, F12: 88, NumpadEnter: 96,
  };
  for (const [code, linux] of Object.entries(expected)) expect([code, linuxCode(code)]).toEqual([code, linux]);
});

const ISO_105 = [
  "Escape", "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12",
  "PrintScreen", "ScrollLock", "Pause",
  "Backquote", "Digit1", "Digit2", "Digit3", "Digit4", "Digit5", "Digit6", "Digit7", "Digit8", "Digit9",
  "Digit0", "Minus", "Equal", "Backspace",
  "Tab", "KeyQ", "KeyW", "KeyE", "KeyR", "KeyT", "KeyY", "KeyU", "KeyI", "KeyO", "KeyP",
  "BracketLeft", "BracketRight", "Enter",
  "CapsLock", "KeyA", "KeyS", "KeyD", "KeyF", "KeyG", "KeyH", "KeyJ", "KeyK", "KeyL", "Semicolon", "Quote",
  "Backslash",
  "ShiftLeft", "IntlBackslash", "KeyZ", "KeyX", "KeyC", "KeyV", "KeyB", "KeyN", "KeyM", "Comma", "Period",
  "Slash", "ShiftRight",
  "ControlLeft", "MetaLeft", "AltLeft", "Space", "AltRight", "MetaRight", "ContextMenu", "ControlRight",
  "Insert", "Home", "PageUp", "Delete", "End", "PageDown",
  "ArrowUp", "ArrowLeft", "ArrowDown", "ArrowRight",
  "NumLock", "NumpadDivide", "NumpadMultiply", "NumpadSubtract", "Numpad7", "Numpad8", "Numpad9",
  "NumpadAdd", "Numpad4", "Numpad5", "Numpad6", "Numpad1", "Numpad2", "Numpad3", "NumpadEnter", "Numpad0",
  "NumpadDecimal",
];

describe("the ISO keyboard", () => {
  test("every code in the ISO-105 list has a mapping", () => {
    expect(new Set(ISO_105).size).toBe(105);
    expect(ISO_105.filter((code) => linuxCode(code) === undefined)).toEqual([]);
  });

  test("the mappings are different keys that the phone accepts", () => {
    const codes = ISO_105.map((code) => linuxCode(code)!);
    expect(new Set(codes).size).toBe(105);
    expect(codes.filter((code) => code < 1 || code > 248)).toEqual([]);
  });

  test("unknown codes and object properties have none", () => {
    for (const code of ["", "Unidentified", "constructor", "__proto__", "toString"]) {
      expect(linuxCode(code)).toBeUndefined();
    }
  });
});
