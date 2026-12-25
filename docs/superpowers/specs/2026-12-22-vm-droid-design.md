# VM Droid design

**Intent:** carry a hardware-accelerated Linux desktop on the phone and use it from any browser
nearby. The phone runs the VM (as in [glass-vm](https://github.com/5V715/glass-vm)) and serves it as a
web page; the browser is the screen, keyboard and mouse. Everything Linux stores is encrypted on the
phone and opens only with the owner's fingerprint or another strong biometric. (Android does not let an app
insist on a fingerprint, so "fingerprint" below means any biometric that Android calls strong.)

**Why:** a personal machine that is always in the pocket, needs no cable or display of its own, and
leaves nothing on the computer it is used from.

## Decided by Silas

- Based on glass-vm's work: Android Virtualization Framework (AVF), GPU rendering, the Debian guest.
- The outlet is a web endpoint served by the phone, usable from any browser.
- Storage is encrypted. Starting the VM needs a biometric check on the phone.
- The browser logs in with a one-time code that the phone generates.
- WebRTC for the stream, one page over HTTPS, resolution follows the browser window.
- A relay that makes phones reachable over the internet, with a list of VMs, comes later.

Everything else below is Claude's call and open to correction.

## Goals (milestone 1)

1. Tap Start on the phone, confirm with a fingerprint, and the encrypted VM boots.
2. The phone shows an address and a one-time code. A browser on the same network opens the address,
   enters the code and gets the desktop in the full window.
3. Picture as H.264 from the phone's hardware encoder, keyboard and mouse from the browser, sound
   from Linux in the browser, the microphone of the browser's computer in Linux, text clipboard both ways.
4. The desktop takes the size of the browser window and follows when it changes.
5. The VM keeps running with the phone's screen off and when the browser disconnects. Stopping the
   VM locks the storage again.
6. The app shows which renderer is really active, as glass-vm does.

**Later, in this order:** controllers in the browser; file upload and download in the page;
a trusted certificate for LAN addresses; the relay with a VM list; several VMs.

**Non-goals:** external display output and the phone as touchpad (that is glass-vm), x86 programs.

**Anti-goals:**
- Silently falling back to software rendering or to software video encoding.
- Any way to reach the desktop without the one-time code, or to start the VM without the fingerprint.
- Key material or disk contents readable in the phone's storage while the VM is stopped. Two files hold key
  material, both encrypted: `disk.key`, the wrapped disk key, and `web.p12`, the web server's certificate with its
  private key. The password of `web.p12` is an HMAC-SHA-256 of a fixed text by a second Android Keystore key. That
  key never leaves the Keystore and needs no biometric, so that a start needs one prompt only. It
  protects the server's identity, not the disk.

## Constraints

- All AVF constraints of glass-vm hold: Android 16+, ARM64, non-protected VMs, two permissions granted
  with ADB plus the hidden-API exemption, `customMemoryBackingFiles` for the picture, the gfxstream
  findings and guest patches. See glass-vm's design document; that work is copied, not redone.
- A browser cannot read shared memory, so the picture must be encoded. That adds latency and
  compression that glass-vm does not have.
- Clipboard access, capturing all keys and the microphone need a secure context, so the page must be
  HTTPS. A phone on a LAN address has no publicly trusted certificate.
- The VM is not a protected VM: while it runs, its memory (and so the disk key) is visible to
  Android's system. The encryption protects data at rest, not a running VM against a rooted phone.
- AVF takes disks as plain files, so encryption cannot sit between the file and the VM on the
  Android side. It has to happen inside the guest.

## Approaches

**Stream**

| | Trade-off |
| --- | --- |
| **A. WebRTC from the app (chosen)** | Hardware H.264, congestion control, always encrypted (DTLS-SRTP), sound and data channels in one connection, and the relay later needs only signalling plus TURN. Costs a large native library in the app. |
| B. WebSocket + WebCodecs | Small and simple, but WebCodecs exists only in secure contexts, TCP stalls on packet loss, and a relay would have to carry all the video itself. |
| C. Remote desktop server in the guest (VNC/RDP/Selkies + web client) | No app work for the stream, but the guest has no hardware encoder, so the CPU encodes. Slow and hot. |

**Encryption**

| | Trade-off |
| --- | --- |
| **A. LUKS2 in the guest, key from the Android Keystore over vsock (chosen)** | Standard format, the key never touches storage unwrapped, works with AVF's plain disk files. Needs an early-boot step in the guest. |
| B. Rely on Android's file-based encryption | No work, but an unlocked phone gives access, and there is no tie to the fingerprint. Rejected: Silas wants encrypted storage with biometric start. |
| C. Passphrase typed in the browser | No Keystore, but the secret is typed on foreign computers. Rejected in favour of the fingerprint. |

## Design

```
guest: labwc > screencopy > glassvm-present > shared memory            (unchanged from glass-vm)
phone: shared memory > Surface of a SurfaceTexture > libwebrtc hardware encoder > WebRTC video
phone: Linux sound (vsock 7001) > WebRTC audio
browser: keys / pointer / clipboard > WebRTC data channel > vsock 7000 > agent > uinput
phone: Keystore (fingerprint) > disk key > vsock 7003 > initramfs > LUKS
```

### Repository

- `app/` and `guest/` start as a copy of glass-vm at commit `77444cf`, with its history squashed
  into one import commit that names that commit. The scion-avf credit stays in the README.
- App id and package `dev.silas.vmdroid`, app name "VM Droid".
- Inside the guest the `glassvm` names (services, paths, boot parameters) stay in milestone 1, so that
  GPU fixes can be carried over from glass-vm by patch. Renaming is a later, separate change.
- Removed from the app: `display/GlassesPresentation`, `display/Presenter` as a display sink,
  `input/` views and gestures, `Gamepads`, `MicInput`, the external-display audio routing and the
  touchpad UI. Kept: `avf/`, `vm/`, `link/`, `files/`, `SharedFramebuffer`, `framebuffer.c`, `Keys`.
- New: `web/` (the page, TypeScript, no framework, bundled with esbuild into the app's assets).
- CI as in glass-vm: one workflow for the app, one for the guest image.
- **Builds and signing:** the build to install is the release build: not debuggable, not shrunk (there are no
  R8 keep rules for libwebrtc), signed with Silas's own key. The key is not in the repository; CI gets it from
  the repository's secrets. CI has two jobs, so that no third-party code runs with the key. `build` has no secrets:
  it tests, lints and makes an unsigned release APK (`-PvmdroidUnsigned=true`). `sign`, on a fresh runner, signs it
  with the Android SDK tools found there. It has no checkout, no Gradle, no npm and only GitHub's own download and
  upload actions. All actions are pinned to commits. A local release build reads the key from `VMDROID_KEYSTORE`,
  `VMDROID_KEYSTORE_PASSWORD` and `VMDROID_KEY_ALIAS`, and fails without them. `sign` checks the package, that it is
  not debuggable, that it has no permission to record, and the certificate's SHA-256
  (`F7:EC:AF:5B:65:9B:91:67:B1:F2:09:32:4E:95:44:B7:5A:43:3A:C3:E7:5F:72:CB:26:10:2A:30:EB:78:95:D2`)
  and uploads `vm-droid.apk`. Without the secrets, as in a fork, there is only the unsigned APK. The debug build is
  for development: app id `dev.silas.vmdroid.debug`, name "VM Droid (debug)", signed with the key in the
  repository, so it cannot be installed over the real app. Approved by Silas on 23 December 2026.

### Encrypted storage

- The image from CI (`vmlinuz`, `initrd.img`, `rootfs.img`) contains nothing personal and stays
  unencrypted. It becomes a **read-only system disk** (`/dev/vda`).
- The app creates a second, sparse **data disk** (`/dev/vdb`, 16 GiB by default, a setting before
  first start). It holds a LUKS2 container (aes-xts-plain64, 512-bit key) with an ext4 file system.
- **First start ("install"):** the initramfs finds no LUKS header on the data disk, formats it,
  copies the system disk's contents into it, and boots from it. Expected to take a minute or two; the
  app shows progress. From then on `/` is the encrypted data disk, so packages, settings, browser
  profiles and home are all encrypted. The system disk is only read again for a reinstall.
- **Importing a new image keeps the data.** The kernel and initramfs always come from the imported
  image. At every boot, after unlocking, the initramfs compares `/etc/glassvm/version` on the system
  disk with the installed one. If the system disk is newer, it copies the parts this project owns
  from the system disk into the encrypted root before switching to it: the kernel's module tree
  (with the patched `virtio-gpu.ko`), `/usr/local/lib/glassvm`, `/etc/glassvm`, and the project's other
  files one by one, from a list written by `guest/build.sh`. Paths in the installed list that the new
  one no longer has are deleted. Everything else stays, also what the person put into `/usr/local`.
  Debian's own packages are left to apt.
  "Reinstall" (erases Linux) stays as a separate, confirmed action in the settings. The QEMU tests
  cover an update from an older installed version.
- **Disk key:** 64 random bytes made on the phone at first start. Stored only wrapped: AES-256-GCM
  with an Android Keystore key that is hardware-backed (StrongBox when the phone has it), requires
  `BIOMETRIC_STRONG` for every use, and is invalidated when any new strong biometric is enrolled.
- **Start:** `BiometricPrompt` with the cipher as `CryptoObject` unwraps the key. No device-PIN
  fallback. The VM is created only after the prompt succeeded.
- **Hand-over:** the initramfs listens on vsock port 7003 and accepts only the host (CID 2). Messages
  use glass-vm's framing (`u8 type, u32 BE length, payload`): guest sends 24 DISK_STATE
  (`blank` | `locked`), phone answers 25 DISK_FORMAT (key + recovery key) or 26 DISK_UNLOCK (key), guest
  reports 27 DISK_PROGRESS (percent) and 28 DISK_RESULT (ok or an error text). The app sends
  DISK_FORMAT only when it has itself never installed onto this data disk; a `blank` report for a
  disk the app knows as installed is an error shown to the person, never a silent reformat.
- **One fingerprint per start, not per boot.** glass-vm's Automatic graphics mode may boot the VM
  several times in a row (it tries GPU modes and restarts one that crashes in its first 60 seconds).
  The app keeps the unwrapped key in memory, never on storage, for that start sequence only, and
  overwrites it 60 seconds after the guest reported the disk open, or when the start has failed. The clock
  does not depend on anything that the guest says later, and starts anew with each boot of that sequence
  that opens the disk; a boot that has not opened its disk yet keeps the key until it ends. Any later boot
  needs the person again, and so does a reboot from inside Linux at any time, also in the first 60 seconds.
  Automatic may end in software rendering as in glass-vm: allowed, but always shown.
- **Recovery key:** at install the app also generates a recovery key (160 bits, shown once as groups
  of letters and digits, with the advice to store it in a password manager). It is a second LUKS key
  slot with argon2id. "Unlock with recovery key" in the app (typed on the phone, never in the
  browser) starts the VM with it: 29 DISK_RECOVER (recovery key, and a new disk key when one can be
  made). If a strong biometric is enrolled, the app first makes a new Keystore key and disk key, and
  the guest replaces the old disk key slot. If none is usable (sensor broken, nothing enrolled), the
  recovery key unlocks that one start only and has to be typed again next time. This is the single
  exception to "no start without the fingerprint". Approved by Silas on 22 December 2026.
- **When the VM is off:** when its process exits, or 2 seconds after the kernel's last line on the console
  (`reboot: Power down`, `reboot: Restarting system` or `reboot: System halted`), whether or not the app asked
  for it. Android does not notice the end on every phone. Any program in Linux can forge the line; the only
  effect is that this VM ends. A guest that was asked to shut down and hangs before that line is turned off
  after 30 seconds.
- Discard requests pass through LUKS (`allow-discards`) so the data disk file stays sparse. That
  reveals which blocks are unused; accepted.
- No swap in the guest. Android's backup and its transfer to another phone exclude all of the app's data.
- The shared phone folder of glass-vm stays as an option and is **off by default**, with a note that
  files there are outside the encrypted disk.

### Web endpoint and login

- A foreground service runs an HTTPS server on port 8443 while the VM runs. It holds a Wi-Fi lock and a
  partial wake lock.
- **Where it answers:** only on addresses of local networks: Wi-Fi, hotspot, Wi-Fi Direct, Ethernet, USB
  tethering and Bluetooth, told by the interface's name. The socket is bound to the wildcard address, and a
  connection whose address on the phone belongs to any other interface (mobile data, a VPN, the VM's own
  network, an unknown name) is closed before TLS. The same rule decides which addresses the app shows and
  which ICE candidates the browser gets. If there is no local network, the app says so and lists nothing.
  A second rule looks at the caller: a call to a local address is also closed before TLS if the caller's address
  lies in the subnet of an interface that is not local, so that Linux in the VM cannot reach the login page
  through the phone's Wi-Fi address. That is to be checked on the phone. If the subnets overlap, the local one
  wins, so that no real browser is locked out. A caller in no subnet of the phone is answered, and so is one from
  an interface whose subnet Android does not tell.
- **Certificate:** self-signed, made at first start (ECDSA P-256, ten years, no address names, so a
  changed address needs no new certificate). The browser warns once per computer and address. The app shows the certificate's SHA-256
  fingerprint so it can be compared. A publicly trusted certificate comes with the relay milestone.
- The app's main screen while running: each address (`https://<ip>:8443`) with its kind (Wi-Fi, Hotspot,
  USB and so on, from the interface's name), the current one-time code,
  who is connected (browser and address), Disconnect, Stop.
- The server is also announced by mDNS as the `_https._tcp` service "vm-droid", for discovery only:
  Android gives an app no way to choose a host name, so the address to type is the IP shown on the
  phone.
- **One-time code:** 6 digits from `SecureRandom`, shown only on the phone. A code is valid for
  60 seconds and for one login; a new one appears automatically. Three wrong attempts invalidate the
  current code; ten wrong attempts in a row block logins until the person taps "Allow logins" on the
  phone. Codes are compared in constant time.
- **Session:** a successful login sets a random 256-bit token as a `Secure`, `HttpOnly`,
  `SameSite=Strict` session cookie. One session at a time: a new login ends the previous one. A
  session ends with Log out in the page, Disconnect or Stop on the phone, or after 30 minutes without
  a connection. Nothing else is stored in the browser, except whether "Smooth playback" is on, in
  `sessionStorage`, which ends with the tab.
- **Endpoints:** `GET /` (page and assets, no secrets in them), `POST /login`, `POST /logout`, and a
  WebSocket `/signal` that needs the session and carries the WebRTC offer, answer and ICE candidates.
  Everything else is 404. Strict CSP, no third-party resources.
- **Known limit, stated in the README:** with a self-signed certificate, an attacker who controls the
  network and whose certificate warning is accepted could relay the code and take over the session.
  The phone's "who is connected" line and the fingerprint comparison are the defence in milestone 1.
  A code-authenticated key exchange (PAKE) that binds the code to the WebRTC fingerprints is the
  planned hardening; the relay's trusted certificate also closes it.

### Stream

- **Library:** a prebuilt libwebrtc for Android, `io.github.webrtc-sdk:android` (BSD-3-Clause, 16 KB
  pages; newer than `io.getstream:stream-webrtc-android`, which has the same API).
- **Video:** a custom capturer owns a `SurfaceTextureHelper`. glass-vm's native presenter writes the
  shared framebuffer to that helper's Surface exactly as it wrote to the glasses' Surface, so the
  guest stays as it is; `framebuffer.c` only also reports the frames' size. Frames are produced only
  when the guest's frame counter advances. While the picture is still, the current frame is repeated
  about once a second, so that a frame dropped by the encoder or the network cannot stay missing; a
  still desktop sends nearly nothing. H.264 (or the codec of the setting
  below) from the hardware encoder
  (`HardwareVideoEncoderFactory`); if the phone offers none, the app says so instead of encoding in
  software. Up to 60 fps. Bitrate adapts, 2 to 20 Mbit/s, starting at 8. Content hint "detail" in the
  browser and degradation preference "maintain resolution" on the phone, because text matters more
  than smooth motion.
- **Video codec:** an app setting, "Video codec": H.264 (default), AV1, HEVC (H.265), VP9. It can be changed while
  Linux runs and is read for each new browser connection ("Applies when a browser connects next."). A codec without a
  hardware encoder is greyed out with "No hardware encoder on this phone.", one that the library cannot drive with
  "Not supported by this app's video library." (none at present).
  - **The library** (spike, from the bytecode and native strings of `io.github.webrtc-sdk:android:150.7871.10`; nothing
    was run): `VideoCodecMimeType` is VP8, VP9, H264, AV1, H265, and `HardwareVideoEncoderFactory.getSupportedCodecs`
    goes through all five. For each it takes the first encoder of `MediaCodecList(ALL_CODECS)` that has the type, one
    of its YUV colour formats, and, from Android 10 on, `isHardwareAccelerated()`. Vendor name prefixes and per-codec
    SDK levels count only below Android 10 (there AV1 is never offered), so not with this app's minSdk. H.264 alone
    also gets a High profile entry, only for `OMX.Exynos.` names. The native library has the H.265, AV1 and VP9 RTP
    packetizers, and the Java encoder keeps the parameter sets for H.265 as for H.264. The library goes by Android's
    flag and no name, so the app also gives it a filter that leaves out software-only encoders and the names
    `c2.android.*` and `OMX.google.*`. What the factory offers is asked once per app process.
  - **Choice:** the page's offer has all the browser's codecs. The phone takes the other video codecs (and their RTX)
    out of the **offer** before libwebrtc reads it, leaving `red`, `ulpfec` and `flexfec-03`, so that libwebrtc's own
    answer, which is not edited for this, can only name the chosen one. `RtpTransceiver.setCodecPreferences` exists in
    the library and was not used: the text of the offer can be tested on the JVM, the native call cannot. The answer
    is then checked: its sending video section must name the chosen codec and, besides it, only `rtx`, `red`,
    `ulpfec` and `flexfec-03`. Otherwise the browser gets "This browser cannot show the phone's <codec> video." and the
    Log `Video codec: the answer did not match the choice`, without any SDP text.
  - **What "offers" means:** in a form the phone's encoder sends: VP9 `profile-id=0`, AV1 `profile=0`, HEVC
    `profile-id=1`, `tier-flag=0`, `tx-mode=SRST`, each also when the parameter is left out. A codec offered only
    otherwise counts as not offered. H.264 goes by its name, and libwebrtc matches its profiles as before.
  - **Fallback, never silent:** a browser that does not offer the chosen codec gets H.264, the Log says `Video codec:
    this browser does not offer <codec>, using H.264`, and the page gets 43 VIDEO_FALLBACK on `control` when it opens
    (`u8`: 1 AV1, 2 HEVC, 3 VP9) and shows "This browser cannot play <codec>. The picture uses H.264." Without H.264
    in the offer too, the error is the one of H.264. A chosen codec that the phone cannot encode (which the settings
    do not let one choose) is an error.
  - **Failure:** `FALLBACK_SOFTWARE` from the encoder, or no encoder made at all, gives `Video encoder for <codec>
    failed` and an error to the browser, for H.264 too. No other codec is tried.
  - The Log has `Video codec: <codec>` and then `Video encoder: <name>` for each connection. Bitrates are the same
    for all codecs. The page's statistics show the codec, from the `mimeType` of the browser's `codec` report.
    Only H.264 has been seen to work on a phone (Pixel 9a).
- **Size:** the page sends its window size times the device pixel ratio, rounded to even numbers and
  capped (default 1920x1200, setting up to 3840x2160). The app sends glass-vm's STOP and START with
  the new size, at most twice a second while the window is being resized. The video element letterboxes
  meanwhile.
- **Sound:** the agent's 48 kHz stereo PCM (vsock 7001) goes out as a WebRTC Opus track at 96 kbit/s.
  Outcome of the spike: in `io.github.webrtc-sdk:android:150.7871.10`,
  `JavaAudioDeviceModule.setAudioRecordEnabled(false)` keeps libwebrtc from ever making an
  `AudioRecord`. Its recording thread then only calls the `AudioBufferCallback`, which fills in the
  guest's PCM and sets the pace. So the app needs no `RECORD_AUDIO`, and the microphone stays closed.
  The fallback (Opus from `MediaCodec` over a data channel, decoded with WebCodecs) was not needed; the
  track also brings the browser's own jitter buffer and works without WebCodecs. The phone keeps no
  sound in reserve: it waits up to 40 ms for the next piece before it fills in silence. After 200 ms of silence it pauses the track's encoding. libwebrtc's filters for
  voices are off. Browsers get stereo only if the offer says `stereo=1`, so the page adds it. Picture and
  sound are separate streams, because a browser holds the picture back to match the sound of the same
  stream. The page plays the sound in its own audio element, which may need a first click.
- **Microphone:** the browser's microphone comes back on the same audio transceiver. The page offers it
  `sendrecv` from the start with no track, and the phone answers `sendrecv`, so switching the microphone on
  is only a `replaceTrack`: a second offer would replace the whole connection. Outcome of the spike, from
  the bytecode and the native code of `io.github.webrtc-sdk:android:150.7871.10`: with
  `PeerConnection.setAudioPlayout(false)`, set before the offer is taken in, libwebrtc should make no
  `android.media.AudioTrack` at all, and a timer of its own should ask for the received sound every 10 ms
  instead. (Not confirmed on a phone yet; the phone checklist has the check.) An `AudioTrackSink` on the receiver's track therefore still gets it (16-bit PCM in the
  decoder's rate and channels, on a thread of libwebrtc). `setSpeakerMute(true)` is set as well, so that
  even an output opened by mistake would be silent. The app makes 48 kHz mono pieces of 20 ms and sends
  them as 8 MIC on vsock 7001, at most 200 ms waiting, only while the guest has said 22 MIC_ON and the page
  says that its microphone is on. If Linux does not take a piece within 2 seconds, the app closes the audio
  connection and connects again. It waits with `poll` and writes without blocking, because Android refuses
  `shutdown` on the VM's connections (seen on a Pixel 9a, Android 17), and closing one does not wake a
  blocked writer. If Android refuses that waiting too, the Log says so once, and a Linux that hangs can
  leave one waiting thread per reconnect. (Not confirmed on a phone yet.) On `control`: 39 MIC_WANTED to the page (`u8`, whether a program in Linux
  listens; when the channel opens and on a change; only the latest value counts, and it is repeated until the channel takes it) and 40 MIC_STATE from the page (`u8`, 1 on, 0 off).
  The page asks for the microphone only on a click on its button, and stops it when the connection ends or
  the tab was hidden for 60 seconds. Echo cancellation is the browser's. Nothing is recorded or logged, the
  phone's own microphone stays closed, and the app has no `RECORD_AUDIO`.
- **Latency:** the page asks the browser to hold the picture back by 0 ms and the sound by 40 ms
  (`jitterBufferTarget`, and Chromium's older `playoutDelayHint`). These are hints; the statistics show
  the browser's real buffer. "Smooth playback" in the toolbar gives the picture's buffer back to the
  browser, for bad networks, until the tab is closed. While connected, the phone sends 38 PHONE_STATS on
  `control` once a second: `u16 BE` encode time in tenths of a ms (0 if unknown), `u16 BE` frames encoded
  per second, `u32 BE` kbit/s, `u8` limitation (0 none, 1 cpu, 2 bandwidth, 3 other). The page checks length
  and ranges. The open toolbar shows each stage and an estimate of the delay from phone to screen: encode +
  half the round trip + browser buffer + decode + half a frame at the nominal 60 Hz (8 ms). The current frame
  rate does not count, as frames are made when Linux draws. The estimate leaves out what
  happens before the encoder (Linux drawing, the copy of the picture), the pacing of packets on the phone,
  the computer's display, and the way of the input.
- **Encoder settings:** checked in the bytecode of `HardwareVideoEncoder` in
  `io.github.webrtc-sdk:android:150.7871.10`. It sets the bitrate, constant bitrate mode, colour format, frame
  rate, a key frame every 3600 s (others on request), for High profile also profile High and level 3, and
  the encoding statistics level where supported. It does not set `latency`, `low-latency`, `priority`,
  `operating-rate` or `max-bframes`, and takes no further keys from the app: neither
  `HardwareVideoEncoderFactory` nor `VideoEncoder.Settings` has a place for them. So nothing was changed. The native library knows a
  field trial `WebRTC-ForceSendPlayoutDelay`, not an encoder setting, which was not tried because what it
  does cannot be shown from the bytecode.
- **ICE:** host candidates only in milestone 1 (same network). No STUN or TURN servers are contacted.
  libwebrtc's network monitor is off: it knows only the networks that the phone itself uses, and makes
  libwebrtc ignore every other interface, such as USB tethering. The browser gets only the candidates of
  local networks (see "Where it answers"), also none with a name in place of an address. The app's log names
  the interfaces and the addresses offered.
  The monitor also binds each socket to the network of its address. Without it, replies follow the phone's
  default network, so the stream over Wi-Fi may fail when Wi-Fi is not the default: without internet while
  mobile data is on, or with a VPN. The phone checklist has a step for each.
- **The stream in the Log:** from the statistics that the app reads once a second anyway. None of it changes the stream.
  - `Stream path: ncm0 10.202.95.96:50801 udp to 10.202.95.12`: the pair of addresses in use, when the connection is up and when
    it changes, at most every 5 seconds. Four changes in 30 seconds give "Stream path keeps changing" and then 60 seconds of
    silence. Only addresses for private use appear (IPv4 of private networks, link-local and CGNAT; IPv6 in fc00::/7), and only of
    local networks. For another one the line has the phone's interface with "(public address)" or, if it is not local,
    "(address not shown)", and for the browser "a browser on wlan0's network" or, outside every local network, "another
    network". The last is also said of every browser that is not reached through a local interface. Where libwebrtc does not
    give the browser's address (browsers that offer an mDNS name instead), it is "a browser that hides its address".
  - `Stream: 1920x1080, 58 fps, 5200 kbit/s, limited by nothing, round trip 4 ms, room for 9000 kbit/s`: once, 10 seconds after the
    connection is up. "Room" is libwebrtc's estimate for the network, averaged over 5 seconds on the same path. What is not known is left out.
  - `Stream changed: …`: another limitation, less than half or more than twice the room last logged, or a round trip that went
    from under 50 ms to over 150 ms or back. At most every 10 seconds.
  - `Stream is slow: …, 7% lost`: Linux drew at least 10 pictures per second for 5 seconds, and fewer than half were sent.
    `Stream recovered: …` after 10 good seconds; seconds in which the desktop is still do not count.
  - `Phone temperature: moderate`: Android's thermal status, at the start of a run of the VM and when it changes, or
    "not available".
- **Reconnect:** the page reconnects by itself while its session is valid. The VM and its programs
  are unaffected by disconnects. With no browser connected the app sends STOP, so the guest stops
  copying frames.

### Priority for the VM's CPUs (experimental)

Linux loses much of a frame's time while an idle virtual CPU waits to get its physical core back from Android
(measured on the Pixel 9a). A setting, off by default and changeable only while Linux is off, asks Android to
prioritise the VM's CPUs (crosvm's `--boost-uclamp`). AOSP's `main` branch copies the flag of
`VirtualMachineConfig.Builder.setShouldBoostUclamp` into app configs, but not into the raw config that a custom image
like this one becomes. So the app calls that method, where it exists, and also sets the `boostUclamp` field of the raw
config on its way to the service, where it already adds the display memory. Without method and field the VM starts as
before, the Log says so and the setting is greyed out. A field that cannot be set is logged and the VM starts without
the priority. A refusal later, when the VM is created or started, is a failed start like any other. These lines come for each start
of the VM, so several times when Automatic tries several GPU modes. When crosvm's arguments arrive in the system log,
after the VM has ended, the Log says that Android passed the priority on, that it did not (only if the arguments are
complete), or that it could not tell. Each run also logs, once, which options of this kind the two config builders and
the raw config have.

Unproven on a phone: whether Android 17 honours the field, and whether the flag changes anything.

### Screen on, huge pages and the Log's times (experimental)

On the Pixel 9a the same program in Linux ran several times faster for some seconds than the rest of the time. The
guess is that Android slows the VM while the phone's screen is off. It is not shown.

- **Keep the screen on while a browser is connected:** off by default, changeable at any time (so Settings is reachable
  while Linux runs, with the VM's settings disabled). With the setting on, a browser connected and the activity in
  front, the app's window has `FLAG_KEEP_SCREEN_ON`, brightness 0.01 and a black surface over everything, for the
  OLED panel. A touch or key brings normal brightness and the app back until 10 seconds after the last one; a gesture,
  key press or Back that comes on the black surface reaches nothing under it. Volume, media and headset keys are the
  exception: they wake it and reach Android too. The system's brightness setting is not
  touched. The phone does not lock meanwhile, and the app says so: the setting's line is "Android may run Linux faster
  while the phone's screen is on. The screen is black and at its lowest brightness. The phone does not lock meanwhile.
  Uses more battery.", the black surface "Screen kept on. The phone is not locked. Touch to show VM Droid.", the
  running screen "The screen stays on while a browser is connected. The phone does not lock meanwhile." With another app in front, the notification asks to open VM Droid.
- **The screen in the Log:** `Phone screen: on/off`, from the state of the default display (`DisplayManager`, no
  permission), at the start of a run and on every change while it runs, with the setting off too.
- **Huge pages:** a VM setting, off by default, handled like the CPU priority: `setShouldUseHugepages` where the
  builder has it, the raw config's `hugePages` where it has that, and a line on whether crosvm got `--hugepages`. A
  boot with it on that ends before Linux is up also says so. There is no retry without it. Such a boot counts for
  the GPU fallback like any other.
- **Times:** every line of the app's Log starts with `mm:ss ` since the run's first line, or with `HH:mm:ss ` outside a
  run. Android's system log gets the lines without it.

### Input and clipboard

- One ordered, reliable data channel `control` carries glass-vm's control messages unchanged in
  format, so `ControlLink` forwards them to vsock 7000 after checking type and length. Allowed from
  the browser: INPUT, TEXT, CLIPBOARD, the new size request and MIC_STATE. SHUTDOWN is not accepted from the page.
- **Keyboard:** `KeyboardEvent.code` maps to Linux key codes (a table in `web/`, tested against
  glass-vm's `Keys`). Linux applies the layout, set in the app's settings as in glass-vm. In full
  screen the page uses the Keyboard Lock API where the browser has it (Chromium), so Esc, Alt+Tab and
  Super reach Linux; elsewhere a small toolbar offers those keys. All held keys are released when the
  page loses focus or the channel closes.
- **Pointer:** absolute. The agent gets a second uinput device (an absolute pointer, `EV_ABS` X/Y in
  0..65535) next to glass-vm's relative one; the page sends positions scaled to the video. The
  browser's own cursor is hidden over the video and Linux draws its cursor in the picture. A toolbar
  switch turns on Pointer Lock with relative motion for programs that need it. Wheel events become
  scroll events. Moves go out as they happen (`pointerrawupdate` where the browser has it, otherwise
  `pointermove`), at most one every 4 ms; the newest position wins, relative motion adds up, and a button,
  key or wheel step takes a waiting move along. Touch screens: one finger moves and taps, two fingers scroll, long press is a right
  click; a toolbar button opens the device's soft keyboard and sends TEXT.
- **The phone's own clipboard:** the desktop's clipboard never touches it, in either direction. The app writes to
  it in two places only, both on a tap: "Copy" for the recovery key and "Copy log". The recovery key is
  marked as sensitive and removed again when its screen is left and 60 seconds after it was copied, if the
  clipboard still holds it; if the app is not in front then, when it is the next time. A keyboard or another
  app that keeps a clipboard history may have its own copy.
- **Clipboard:** text, with glass-vm's messages. Where the browser allows the asynchronous clipboard
  API, copy in Linux arrives in the computer's clipboard and the computer's clipboard is sent on
  focus. Elsewhere Ctrl+V in the page sends the pasted text first, and a toolbar button shows the
  last text copied in Linux. A limit of those browsers: they cannot tell the page whether the
  computer's clipboard is new, so Ctrl+V pastes the computer's clipboard whenever it differs from
  the text the page last sent to Linux or copied to this computer, also when something newer was
  copied inside Linux. To paste that, use Linux's own paste, such as the application's menu (the
  middle mouse button pastes what is selected).
- **Page layout:** the video fills the window. A small handle at the top edge opens the toolbar:
  full screen, pointer mode, special keys, soft keyboard, clipboard, smooth playback, statistics
  (resolution, codec, fps, dropped frames, bitrate, the delay of each stage), Log out.

### Security summary

- At rest: disk key only wrapped by a biometric-bound hardware key; recovery key only with the person.
- Start: fingerprint on the phone. Login: one-time code from the phone, rate limited, one session.
- In transit: HTTPS for the page and signalling, DTLS-SRTP for the stream.
- The guest stays untrusted towards the app, as in glass-vm: every message and framebuffer field is
  checked. The browser is untrusted towards the app in the same way.
- The installed build is not debuggable, so ADB's `run-as` does not reach the app's files and no debugger attaches.
  It is signed with a private key, so an update built by someone else does not install over it. Its data is
  excluded from backup and transfer (`allowBackup="false"` and the data-extraction rules), so `adb backup` does not get it.
- Not covered: a rooted or compromised phone while the VM runs; key loggers or screen capture on the
  computer whose browser is used; an unlocked phone with USB debugging on and an authorised computer, which can
  install other apps and read the screen; someone who has the signing key or can change the code or the builds; the
  build's dependencies and actions, which do not see the key but can change what goes into the APK that is signed.

## Expected performance (to be measured on the Pixel 9a)

- Linux itself as in glass-vm ("GPU for apps": programs on the GPU, the desktop drawn by the CPU).
- 1080p at up to 60 fps. Added delay from encoding, Wi-Fi and decoding: roughly 30 to 70 ms on a good
  5 GHz network, estimated before the browser's buffer was turned down; not measured since. Fine for desktop
  work, noticeable in fast games. The sound may be up to about 50 ms behind the picture.
- Text slightly softer than glass-vm's direct picture, most visible on coloured text, because browsers
  decode H.264 with halved colour resolution.
- Disk encryption uses the CPU's AES instructions and should not be the bottleneck.
- Battery and heat: VM, encoder and Wi-Fi together are a heavy load. Unknown until measured.

The toolbar's statistics give the delay of each stage; the app's statistics line and the Log give the rest.

## Testing

- App unit tests: code generation, attempt limits and session rules; key wrapping with a fake
  Keystore; validation of messages from the page; the disk hand-over protocol against a fake guest.
- Web unit tests: key code table, pointer scaling, message encoding.
- Guest in QEMU (CI): install onto a blank data disk, reboot, unlock with the key, wrong key
  refused, recovery key works, then glass-vm's existing boot tests on the encrypted root.
- Not testable in CI, checked on the phone: biometric prompt, hardware encoder, the stream end to
  end, latency. CI has no AVF.

## Left to the builder

- The HTTPS/WebSocket server library (must do TLS on Android; Ktor is preferred if an engine fits).
- How the initramfs step is built (initramfs-tools hook, a small C or shell helper for vsock).
- The audio path chosen after the spike (done: a WebRTC track, see Stream).
- If the stream over Wi-Fi fails when Wi-Fi is not the phone's default network (see ICE): **untried** idea.
  Leave libwebrtc's network monitor on and disable its field trial
  `WebRTC-AndroidNetworkMonitor-IsAdapterAvailable`, whose name is in the native library used here. By libwebrtc's
  current source, interfaces that Android does not report then count as available, so USB and hotspot
  addresses would be offered while Wi-Fi sockets stay bound to their network. Whether this build then uses an
  unbound socket for USB and the hotspot has to be tried on the phone.
- The order of work inside milestone 1, as long as the first deliverable is: encrypted boot with
  fingerprint, login with code, picture and input. Sound and clipboard may follow as a second step.
