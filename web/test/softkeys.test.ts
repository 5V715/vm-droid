import { expect, test } from "vitest";
import { diffTyped } from "../src/softkeys";

test("what was added is typed, what was removed is deleted by code point", () => {
  expect(diffTyped("", "a")).toEqual({ backspaces: 0, text: "a" });
  expect(diffTyped("teh", "the ")).toEqual({ backspaces: 2, text: "he " });
  expect(diffTyped("a😀", "a")).toEqual({ backspaces: 1, text: "" });
  expect(diffTyped("😀", "😁")).toEqual({ backspaces: 1, text: "😁" });
});
