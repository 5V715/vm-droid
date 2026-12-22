// Logging in with the one-time code, and out again.

export type LoginResult = "ok" | "wrong" | "blocked" | "malformed" | "refused" | "offline";

type Fetch = (url: string, init?: RequestInit) => Promise<Response>;

export async function login(code: string, request: Fetch): Promise<LoginResult> {
  try {
    const response = await request("/login", { method: "POST", body: new URLSearchParams({ code }) });
    if (response.status === 204) return "ok";
    if (response.status === 400) return "malformed";
    if (response.status !== 401) return "refused";
    const { error } = await response.json();
    return error === "blocked" ? "blocked" : "wrong";
  } catch {
    return "offline";
  }
}

const MESSAGES: Record<Exclude<LoginResult, "ok">, string> = {
  wrong: "That code is not right. Check the phone for the current one.",
  blocked: "Logins are blocked. Tap Allow logins on the phone.",
  malformed: "Enter the six digits shown on the phone.",
  refused: "The phone refused the request. Reload the page and try again.",
  offline: "No connection to the phone.",
};

export function loginMessage(result: Exclude<LoginResult, "ok">): string {
  return MESSAGES[result];
}

/** False if the phone's session may still be open. */
export async function logout(request: Fetch): Promise<boolean> {
  try {
    const { status } = await request("/logout", { method: "POST" });
    // 401: it had ended already.
    return status === 204 || status === 401;
  } catch {
    return false;
  }
}
