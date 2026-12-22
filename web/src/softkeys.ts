// The on-screen keyboard: a hidden text field whose changes are typed into Linux. Phones' keyboards
// report no usable keys, and rewrite words while they are typed, so the field's text is compared.

export function diffTyped(before: string, after: string): { backspaces: number; text: string } {
  const old = [...before];
  const now = [...after];
  let same = 0;
  while (same < old.length && old[same] === now[same]) same++;
  return { backspaces: old.length - same, text: now.slice(same).join("") };
}

/** What the field holds when idle, so that there is something for Backspace to delete. */
const FILLER = "\u200b";

export function bindSoftKeys(
  field: HTMLInputElement,
  type: { text(text: string): void; backspace(): void; enter(): void },
) {
  let before = FILLER;
  const reset = () => {
    field.value = before = FILLER;
    field.setSelectionRange(FILLER.length, FILLER.length);
  };
  const changed = (composing: boolean) => {
    const { backspaces, text } = diffTyped(before, field.value);
    before = field.value;
    for (let i = 0; i < backspaces; i++) type.backspace();
    const typed = text.replaceAll(FILLER, "");
    if (typed) type.text(typed);
    // Not while a word is composed: that would end it.
    if (!composing) reset();
  };
  field.addEventListener("focus", reset);
  field.addEventListener("input", (event) => changed((event as InputEvent).isComposing));
  field.addEventListener("compositionend", () => changed(false));
  field.addEventListener("keydown", (event) => {
    if (event.key !== "Enter" || event.isComposing) return;
    event.preventDefault();
    type.enter();
    reset();
  });
}
