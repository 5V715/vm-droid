import { expect, test } from "vitest";
import { preview } from "../src/toolbar";

test("the preview is the first 200 characters, none cut in half", () => {
  expect(preview("short")).toBe("short");
  expect(preview("a".repeat(500))).toBe("a".repeat(200));
  expect(preview("a" + "👋".repeat(300))).toBe("a" + "👋".repeat(199));
});
