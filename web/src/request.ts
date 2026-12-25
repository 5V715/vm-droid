// fetch, given up after a while: in a network that drops everything, the browser waits for minutes.

export type Fetch = (url: string, init?: RequestInit) => Promise<Response>;

export function withTimeout(request: Fetch, ms: number): Fetch {
  return (url, init) => request(url, { ...init, signal: timeoutSignal(ms) });
}

function timeoutSignal(ms: number): AbortSignal {
  if (AbortSignal.timeout) return AbortSignal.timeout(ms);
  // Browsers from before 2022.
  const controller = new AbortController();
  setTimeout(() => controller.abort(), ms);
  return controller.signal;
}
