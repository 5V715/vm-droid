// From KeyboardEvent.code, the physical key, to Linux's input-event-codes.h. Linux applies its own
// keyboard layout, so what the browser's layout makes of a key does not matter.

const rows: [number, string[]][] = [
  [1, ["Escape", "Digit1", "Digit2", "Digit3", "Digit4", "Digit5", "Digit6", "Digit7", "Digit8", "Digit9",
    "Digit0", "Minus", "Equal", "Backspace", "Tab", "KeyQ", "KeyW", "KeyE", "KeyR", "KeyT", "KeyY", "KeyU",
    "KeyI", "KeyO", "KeyP", "BracketLeft", "BracketRight", "Enter", "ControlLeft", "KeyA", "KeyS", "KeyD",
    "KeyF", "KeyG", "KeyH", "KeyJ", "KeyK", "KeyL", "Semicolon", "Quote", "Backquote", "ShiftLeft",
    "Backslash", "KeyZ", "KeyX", "KeyC", "KeyV", "KeyB", "KeyN", "KeyM", "Comma", "Period", "Slash",
    "ShiftRight", "NumpadMultiply", "AltLeft", "Space", "CapsLock", "F1", "F2", "F3", "F4", "F5", "F6", "F7",
    "F8", "F9", "F10", "NumLock", "ScrollLock", "Numpad7", "Numpad8", "Numpad9", "NumpadSubtract", "Numpad4",
    "Numpad5", "Numpad6", "NumpadAdd", "Numpad1", "Numpad2", "Numpad3", "Numpad0", "NumpadDecimal"]],
  [86, ["IntlBackslash", "F11", "F12", "IntlRo"]],
  [96, ["NumpadEnter", "ControlRight", "NumpadDivide", "PrintScreen", "AltRight"]],
  [102, ["Home", "ArrowUp", "PageUp", "ArrowLeft", "ArrowRight", "End", "ArrowDown", "PageDown", "Insert",
    "Delete"]],
  [117, ["NumpadEqual"]],
  [119, ["Pause"]],
  [121, ["NumpadComma"]],
  [124, ["IntlYen", "MetaLeft", "MetaRight", "ContextMenu"]],
  [183, ["F13", "F14", "F15", "F16", "F17", "F18", "F19", "F20", "F21", "F22", "F23", "F24"]],
];

const codes = new Map(rows.flatMap(([first, names]) => names.map((name, index) => [name, first + index])));

export function linuxCode(code: string): number | undefined {
  return codes.get(code);
}

/** The keys of the toolbar, each pressed in order and released in reverse. */
export const COMBOS: Record<string, string[]> = {
  esc: ["Escape"],
  tab: ["Tab"],
  super: ["MetaLeft"],
  "alt-tab": ["AltLeft", "Tab"],
  "ctrl-alt-del": ["ControlLeft", "AltLeft", "Delete"],
};
