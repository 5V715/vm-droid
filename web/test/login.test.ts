import { expect, test } from "vitest";
import { login, loginMessage, logout } from "../src/login";

const answer = (status: number, body?: string) => async () =>
  new Response(status === 204 ? null : (body ?? ""), { status });

test("the code goes as a form field to /login", async () => {
  let request: [unknown, RequestInit | undefined] | undefined;
  await login("123 456", async (url, init) => {
    request = [url, init];
    return new Response(null, { status: 204 });
  });
  expect(request![0]).toBe("/login");
  expect(request![1]!.method).toBe("POST");
  expect(String(request![1]!.body)).toBe("code=123+456");
});

test("answers become results", async () => {
  expect(await login("1", answer(204))).toBe("ok");
  expect(await login("1", answer(401, '{"error":"wrong"}'))).toBe("wrong");
  expect(await login("1", answer(401, '{"error":"blocked"}'))).toBe("blocked");
  expect(await login("1", answer(400))).toBe("malformed");
  expect(await login("1", answer(403))).toBe("refused");
  expect(await login("1", answer(413))).toBe("refused");
  expect(await login("1", async () => { throw new TypeError(); })).toBe("offline");
});

test("the messages are the agreed ones", () => {
  expect(loginMessage("wrong")).toBe("That code is not right. Check the phone for the current one.");
  expect(loginMessage("blocked")).toBe("Logins are blocked. Tap Allow logins on the phone.");
});

test("logout succeeds also when the session had already ended", async () => {
  expect(await logout(answer(204))).toBe(true);
  expect(await logout(answer(401))).toBe(true);
  expect(await logout(answer(500))).toBe(false);
  expect(await logout(async () => { throw new TypeError(); })).toBe(false);
});
