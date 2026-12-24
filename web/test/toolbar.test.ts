import { expect, test } from "vitest";
import { bindToolbar, preview } from "../src/toolbar";

test("the preview is the first 200 characters, none cut in half", () => {
  expect(preview("short")).toBe("short");
  expect(preview("a".repeat(500))).toBe("a".repeat(200));
  expect(preview("a" + "👋".repeat(300))).toBe("a" + "👋".repeat(199));
});

/** Just what bindToolbar touches. */
function toolbarRoot() {
  const elements = new Map<string, { hidden: boolean; textContent: string }>();
  const element = (selector: string) => {
    if (!elements.has(selector)) {
      elements.set(selector, { hidden: true, textContent: "", addEventListener() {}, setAttribute() {} } as never);
    }
    return elements.get(selector)!;
  };
  const root = { querySelector: element, querySelectorAll: () => [], addEventListener() {}, classList: { toggle() {} } };
  return { toolbar: bindToolbar(root as never, { opened() {} } as never), element };
}

test("the video's notice and another are both there, until the bar is closed", () => {
  const { toolbar, element } = toolbarRoot();
  toolbar.notice("Clipboard access was denied.");
  toolbar.videoNotice("This browser cannot play AV1.");
  for (const [selector, text] of [
    ["#clipboard-notice", "Clipboard access was denied."],
    ["#video-notice", "This browser cannot play AV1."],
  ] as const) {
    expect(element(selector)).toMatchObject({ hidden: false, textContent: text });
  }
  toolbar.close();
  expect(element("#clipboard-notice").hidden).toBe(true);
  expect(element("#video-notice").hidden).toBe(true);
});

test("a new connection takes the video's notice away", () => {
  const { toolbar, element } = toolbarRoot();
  toolbar.videoNotice("This browser cannot play VP9.");
  toolbar.videoNotice(null);
  expect(element("#video-notice").hidden).toBe(true);
});
