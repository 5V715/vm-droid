import { Client, type Others } from "./client";
import { PageClipboard } from "./clipboard";
import { FallbackNotice } from "./codec";
import { Input } from "./input";
import { linuxCode } from "./keys";
import { PhoneReport } from "./latency";
import { login, loginMessage, logout } from "./login";
import { Microphone } from "./mic";
import { canBuffer } from "./playout";
import { withTimeout } from "./request";
import { bindScreen } from "./screen";
import { bindSoftKeys } from "./softkeys";
import { Sound } from "./sound";
import { describeStats, StatsMeter } from "./stats";
import { openLink } from "./stream";
import { bindToolbar } from "./toolbar";
import { size, windowSize } from "./wire";

const RESIZE_MS = 250;
const REQUEST_MS = 5000;
const DENIED = "Clipboard access was denied in this browser. Use Ctrl+V to paste and the toolbar to copy.";
const TOO_LONG = "The copied text is too long to send to Linux (over 1 MB).";

const element = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;
const video = element<HTMLVideoElement>("screen");
const toolbarRoot = element("toolbar");
const loginRoot = element("login");
const form = loginRoot.querySelector("form")!;
const codeField = element<HTMLInputElement>("code");
const submit = form.querySelector("button")!;
const message = element("login-message");
const status = element("status");
const statusText = element("status-text");
const again = element<HTMLButtonElement>("again");
const softKeys = element<HTMLInputElement>("softkeys");
const fullscreenButton = element<HTMLButtonElement>("fullscreen");
const lockButton = element<HTMLButtonElement>("lock");
const keyboardButton = element<HTMLButtonElement>("keyboard");
const muteButton = element<HTMLButtonElement>("mute");
const smoothButton = element<HTMLButtonElement>("smooth");
const microphoneButton = element<HTMLButtonElement>("microphone");
const microphoneHint = element("microphone-hint");
const soundHint = element("sound-hint");
const soundProblem = element("sound-problem");
const statsText = element("stats");

const request = withTimeout((url, init) => fetch(url, init), REQUEST_MS);
/** Whether the desktop is shown, not the login or a message. */
let onDesktop = false;

const input = new Input((frame) => client.send(frame));
/** The size the phone was last told, on this channel. */
let sentSize = "";

function sendSize() {
  const [width, height] = windowSize(innerWidth, innerHeight, devicePixelRatio);
  if (`${width}x${height}` === sentSize) return;
  // Each new size restarts Linux's display, so only changes are sent.
  if (client.send(size(width, height))) sentSize = `${width}x${height}`;
}

/** The login, the status text or the desktop. */
function show(view: "login" | "status" | "desktop", text = "") {
  loginRoot.hidden = view !== "login";
  status.hidden = view !== "status";
  statusText.textContent = text;
  again.hidden = true;
  video.hidden = view === "login";
  toolbarRoot.hidden = view === "login";
  onDesktop = view === "desktop";
  if (!onDesktop) {
    // Or the hidden-behind-a-message desktop would still swallow Tab and F5.
    video.blur();
    desktop.release();
    if (document.pointerLockElement) document.exitPointerLock();
  }
  if (view === "login") {
    clipboard.forget();
    toolbar.close();
    softKeys.blur();
    codeField.value = "";
    codeField.focus();
  }
}

const sound = new Sound(element<HTMLAudioElement>("sound"), (state) => {
  soundHint.hidden = state !== "blocked";
  soundProblem.hidden = state !== "unsupported";
});

const microphone = new Microphone({
  // Missing in a browser that does not take this page for secure.
  capture: navigator.mediaDevices?.getUserMedia
    ? (constraints) => navigator.mediaDevices.getUserMedia(constraints)
    : null,
  attach: (track) => client.microphone(track),
  send: (frame) => client.send(frame),
  show: (state, hint) => {
    microphoneButton.setAttribute("aria-pressed", String(state === "on"));
    microphoneHint.hidden = !hint;
  },
  problem: (text) => toolbar.notice(text),
});

/** Whether the browser may hold the picture back, for a bad network. Kept until this tab is closed. */
let smooth = false;
const SMOOTH = "smooth";
try {
  smooth = sessionStorage.getItem(SMOOTH) !== null;
} catch {
  // Storage can be switched off. Then a reload forgets it.
}

function setSmooth(value: boolean) {
  smooth = value;
  smoothButton.setAttribute("aria-pressed", String(smooth));
  client.rebuffer();
  try {
    if (smooth) sessionStorage.setItem(SMOOTH, "");
    else sessionStorage.removeItem(SMOOTH);
  } catch {}
}

const phoneReport = new PhoneReport(() => performance.now());

// The toolbar is made further down, and before any connection.
const fallbackNotice = new FallbackNotice((text) => toolbar.videoNotice(text));

/** Set until the denial has been shown: it can come while the login is what the page shows. */
let deniedUntold = false;

function tellDenied() {
  if (!deniedUntold || !onDesktop) return;
  deniedUntold = false;
  toolbar.notice(DENIED);
}

const clipboard = new PageClipboard({
  send: (frame) => client.send(frame),
  api: navigator.clipboard,
  // Async, so that a browser without navigator.permissions only rejects.
  permission: async () => navigator.permissions.query({ name: "clipboard-read" as PermissionName }),
  active: () => onDesktop,
  focused: () => document.hasFocus(),
  linuxText: (text) => toolbar.linuxText(text),
  denied: () => {
    deniedUntold = true;
    tellDenied();
  },
  tooLong: () => toolbar.notice(TOO_LONG),
});

const client = new Client(
  (events) => openLink({
    socket: () => new WebSocket(`${location.protocol === "https:" ? "wss" : "ws"}://${location.host}/signal`),
    peer: () => new RTCPeerConnection({ iceServers: [] }),
    videoCodecs: () => RTCRtpReceiver.getCapabilities?.("video")?.codecs ?? [],
    smooth: () => smooth,
  }, events),
  () => request("/", { cache: "no-store" }).then(() => true, () => false),
  {
    connecting: (text) => show("status", text),
    login: () => show("login"),
    streaming: () => {
      show("desktop");
      video.focus();
      sentSize = "";
      sendSize();
      microphone.connected();
      clipboard.connected();
      phoneReport.forget();
      fallbackNotice.connected();
      tellDenied();
    },
    message: (data) => {
      if (!fallbackNotice.receive(data) && !phoneReport.receive(data) && !microphone.receive(data)) clipboard.receive(data);
    },
    failed: (text) => {
      show("status", text);
      again.hidden = false;
      again.focus();
    },
    video: (stream) => {
      video.srcObject = stream;
      // Muted, so this is allowed without a click.
      if (stream) video.play().catch(() => {});
    },
    sound: (stream) => sound.play(stream),
    noSound: () => sound.unsupported(),
    disconnected: () => microphone.disconnected(),
  },
  () => document.visibilityState === "visible",
  typeof BroadcastChannel === "undefined" ? undefined : (new BroadcastChannel("vmdroid") as unknown as Others),
);

let statsTimer: ReturnType<typeof setInterval> | undefined;

function watchStats(open: boolean) {
  clearInterval(statsTimer);
  if (!open) return;
  const meter = new StatsMeter();
  const update = async () => {
    const report = await client.stats();
    const entries: unknown[] = [];
    report?.forEach((entry) => entries.push(entry));
    statsText.textContent = describeStats(meter.update(entries, phoneReport.latest()));
  };
  statsText.textContent = "";
  void update();
  statsTimer = setInterval(update, 1000);
}

/** Back to the desktop after using the bar, unless the on-screen keyboard is in use. */
function focusDesktop() {
  if (onDesktop && document.activeElement !== softKeys) video.focus();
}

const toolbar = bindToolbar(toolbarRoot, {
  combo(codes) {
    input.tap(codes);
    focusDesktop();
  },
  fullscreen() {
    const change = document.fullscreenElement ? document.exitFullscreen() : document.documentElement.requestFullscreen();
    change.catch(() => {});
    focusDesktop();
  },
  lock() {
    if (!onDesktop) return;
    toolbar.close();
    video.focus();
    // Some browsers return a promise, which rejects if the lock is not given.
    Promise.resolve(video.requestPointerLock()).catch(() => {});
  },
  keyboard() {
    // Has to happen right in the click, or phones do not show the keyboard.
    if (document.activeElement === softKeys) softKeys.blur();
    else softKeys.focus();
    focusDesktop();
  },
  mute() {
    muteButton.setAttribute("aria-pressed", String(sound.toggleMute()));
    focusDesktop();
  },
  microphone() {
    // Has to happen right in the click.
    microphone.toggle();
    focusDesktop();
  },
  smooth() {
    setSmooth(!smooth);
    focusDesktop();
  },
  async logout() {
    client.stop();
    show("status", "Logging out");
    const ended = await logout(request);
    show("login");
    message.textContent = ended ? "" : "No connection to the phone, so the session there was not ended.";
  },
  copy() {
    // Has to happen right in the click.
    void clipboard.copy();
    focusDesktop();
  },
  opened: watchStats,
});

const desktop = bindScreen(video, input, {
  pressed: () => {
    toolbar.close();
    void clipboard.sync();
  },
  active: () => onDesktop,
}, clipboard);

bindSoftKeys(softKeys, {
  text: (text) => input.text(text),
  backspace: () => input.tap([linuxCode("Backspace")!]),
  enter: () => input.tap([linuxCode("Enter")!]),
});
softKeys.addEventListener("focus", () => keyboardButton.setAttribute("aria-pressed", "true"));
softKeys.addEventListener("blur", () => keyboardButton.setAttribute("aria-pressed", "false"));

// Buttons for what this browser cannot do are left out, as on an iPhone.
fullscreenButton.hidden = !document.documentElement.requestFullscreen;
smoothButton.hidden = typeof RTCRtpReceiver === "undefined" || !canBuffer(RTCRtpReceiver.prototype);
smoothButton.setAttribute("aria-pressed", String(smooth));
lockButton.hidden = !video.requestPointerLock || !matchMedia("(any-pointer: fine)").matches;

document.addEventListener("fullscreenchange", () => {
  const full = document.fullscreenElement !== null;
  fullscreenButton.setAttribute("aria-pressed", String(full));
  // Keys such as Escape and Alt+Tab then reach the page. Not in every browser.
  const keyboard = (navigator as { keyboard?: { lock?(): Promise<void>; unlock?(): void } }).keyboard;
  if (full) keyboard?.lock?.().catch(() => {});
  else keyboard?.unlock?.();
});
document.addEventListener("pointerlockchange", () => {
  const locked = document.pointerLockElement === video;
  input.setMode(locked ? "relative" : "absolute");
  lockButton.setAttribute("aria-pressed", String(locked));
});

// Which of these a browser takes for a gesture depends on the browser and on mouse, touch or key. The
// hint in the bar needs nothing of its own: a click on it is one of these.
for (const type of ["pointerdown", "pointerup", "click", "keydown"]) {
  window.addEventListener(type, () => sound.gesture(), { capture: true });
}

video.addEventListener("blur", desktop.release);
window.addEventListener("blur", desktop.release);
window.addEventListener("focus", () => void clipboard.sync());
document.addEventListener("visibilitychange", () => {
  desktop.release();
  client.visibilityChanged();
  microphone.visibilityChanged(document.visibilityState === "visible");
});
window.addEventListener("pagehide", desktop.release);

let resizeTimer: ReturnType<typeof setTimeout> | undefined;
window.addEventListener("resize", () => {
  clearTimeout(resizeTimer);
  resizeTimer = setTimeout(sendSize, RESIZE_MS);
});

form.addEventListener("submit", async (event) => {
  event.preventDefault();
  submit.disabled = true;
  const result = await login(codeField.value, request);
  submit.disabled = false;
  if (result === "ok") {
    message.textContent = "";
    client.start();
  } else {
    message.textContent = loginMessage(result);
    codeField.select();
  }
});
again.addEventListener("click", () => client.start());

if (typeof RTCPeerConnection === "undefined") {
  show("status", "This browser has no WebRTC, so it cannot show the desktop.");
  toolbarRoot.hidden = true;
  video.hidden = true;
} else {
  // Whether this browser is logged in shows only in whether the socket opens.
  client.start();
}
