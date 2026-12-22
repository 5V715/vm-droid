// The bar behind the handle at the top edge: opened by resting the mouse on the handle or by pressing it,
// closed by leaving it or by going back to the desktop.

import { COMBOS, linuxCode } from "./keys";

const HOVER_OPEN_MS = 200;
const LEAVE_CLOSE_MS = 500;

export interface ToolbarActions {
  combo(codes: number[]): void;
  fullscreen(): void;
  lock(): void;
  keyboard(): void;
  mute(): void;
  logout(): void;
  /** Whether it is open, for the statistics. */
  opened(open: boolean): void;
}

export interface Toolbar {
  close(): void;
}

export function bindToolbar(root: HTMLElement, actions: ToolbarActions): Toolbar {
  const find = <T extends HTMLElement>(selector: string) => root.querySelector<T>(selector)!;
  const handle = find<HTMLButtonElement>("#handle");
  let open = false;
  /** Opened by a press, so it stays when the mouse leaves. */
  let pinned = false;
  let timer: ReturnType<typeof setTimeout> | undefined;

  const show = (value: boolean) => {
    clearTimeout(timer);
    if (!value) pinned = false;
    if (value === open) return;
    open = value;
    root.classList.toggle("open", open);
    handle.setAttribute("aria-expanded", String(open));
    actions.opened(open);
  };
  const later = (value: boolean, ms: number) => {
    clearTimeout(timer);
    timer = setTimeout(() => show(value), ms);
  };

  handle.addEventListener("click", () => {
    const value = !(open && pinned);
    show(value);
    pinned = value;
  });
  // Touch has no hovering: its pointer "enters" with the press that the click handles.
  handle.addEventListener("pointerenter", (event) => event.pointerType === "mouse" && later(true, HOVER_OPEN_MS));
  root.addEventListener("pointerover", (event) => {
    if (event.pointerType === "mouse" && open) clearTimeout(timer);
  });
  root.addEventListener("pointerout", (event) => {
    if (event.pointerType !== "mouse" || root.contains(event.relatedTarget as Node | null)) return;
    clearTimeout(timer);
    if (!pinned) later(false, LEAVE_CLOSE_MS);
  });
  // A button of the bar must not take the focus from the on-screen keyboard.
  root.addEventListener("pointerdown", (event) => event.preventDefault());

  for (const button of root.querySelectorAll<HTMLButtonElement>("[data-combo]")) {
    const codes = COMBOS[button.dataset.combo!]!.map((code) => linuxCode(code)!);
    button.addEventListener("click", () => actions.combo(codes));
  }
  find("#fullscreen").addEventListener("click", actions.fullscreen);
  find("#lock").addEventListener("click", actions.lock);
  find("#keyboard").addEventListener("click", actions.keyboard);
  find("#mute").addEventListener("click", actions.mute);
  find("#logout").addEventListener("click", actions.logout);

  return { close: () => show(false) };
}
