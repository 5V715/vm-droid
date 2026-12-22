# VM Droid Milestone 1 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** an Android app that boots glass-vm's Linux VM from a fingerprint-unlocked encrypted disk and serves its desktop to a browser on the same network after a one-time-code login.

**Architecture:** the app and guest start as a copy of glass-vm. The guest gains an early-boot step that installs onto and unlocks a LUKS data disk with a key the app sends over vsock. The app replaces the external display with an HTTPS server (login, signalling, static page) and a WebRTC peer that encodes the existing shared framebuffer in hardware and bridges a data channel to the existing control link.

**Tech Stack:** Kotlin, Jetpack Compose, AVF by reflection (from glass-vm), androidx.biometric, Android Keystore, Ktor server (Netty engine) with BouncyCastle for the self-signed certificate, libwebrtc (`io.getstream:stream-webrtc-android`), TypeScript + esbuild + vitest for the page, Debian 13 guest with cryptsetup, Python tests in QEMU.

**Spec:** `docs/superpowers/specs/2026-12-22-vm-droid-design.md`. glass-vm's own design (linked there) explains everything that is copied.

## Global Constraints

- Source of the copy: `https://github.com/5V715/glass-vm` at commit `77444cf0999fb53c38057fc3be58f55c7de00eb3`.
- App id and package `dev.silas.vmdroid`, app name "VM Droid", `minSdk = 36`, `arm64-v8a` only, `allWarningsAsErrors = true` stays on.
- Every native library in the APK must have 16 KB LOAD alignment; the copied CI step checks it and now also covers libwebrtc.
- Inside the guest all `glassvm` names (paths, services, boot parameters, Python modules) stay unchanged.
- Wire framing everywhere: `u8 type, u32 BE length, payload`, maximum 8 MiB (`link/Protocol.kt`, `guest/agent/glassvm_agent.py`).
- Ports: vsock 7000 control, 7001 audio, 7002 files, 7003 disk. HTTPS 8443.
- The guest and the browser are untrusted: every length, type and field from them is checked before use.
- No software fallbacks that stay silent: software rendering is shown; a missing hardware H.264 encoder is an error.
- No key material in logs, preferences or files, except the disk key wrapped by the Keystore.
- The page loads nothing from other origins. Texts in the app and page are English.
- Local verification commands: app `./gradlew testDebugUnitTest lintDebug assembleDebug`; page `npm --prefix web test && npm --prefix web run build`; guest `python3 -m unittest -v` in `guest/agent`, and the QEMU tests on an ARM64 host (CI: `ubuntu-24.04-arm`). Where the Android SDK or an ARM64 host is missing locally, the pushed branch's CI run is the verification, read with `gh run watch`.
- The phone cannot be reached from CI. Each task that needs it says so and adds a line to `docs/phone-checklist.md` instead of claiming it works.

## Review Focus

1. The phone's address changes while the VM runs (Wi-Fi roam, hotspot switched on): the app shows the new address and keeps serving. Test in Task 6.
2. The browser sends garbage, unknown types or oversized messages on the data channel or WebSocket: dropped, nothing reaches the guest, no crash. Tests in Tasks 6 and 8.
3. The browser vanishes with keys or buttons held: Linux gets the releases. Test in Task 8.
4. The fingerprint key is gone (new fingerprint enrolled, app data restored): the app offers the recovery key; it never reformats and never crashes. Tests in Tasks 3 and 4.
5. The window size is tiny, huge, odd or zero: clamped to an even size within limits, never forwarded raw. Tests in Tasks 7 and 8.

---

### Task 1: Import glass-vm as VM Droid

**Files:**
- Create: everything under `app/`, `guest/`, `gradle/`, `.github/workflows/`, root Gradle files, `.gitignore`, `README.md` (short stub, replaced in Task 13)
- Delete after copying: `app/.../display/GlassesPresentation.kt`, `input/InputViews.kt`, `input/Pointer.kt`, `input/TouchpadGestures.kt`, `input/Gamepads.kt`, `audio/` (whole package), class `Keyboard` in `input/Keys.kt`, class `MicStreamer` in `link/AudioLink.kt`, their tests, glass-vm's `docs/`
- Modify: every Kotlin file (package), `app/build.gradle.kts`, `settings.gradle.kts`, `AndroidManifest.xml`, `strings.xml`, both workflows, `guest/build.sh`

**Interfaces:**
- Produces: package `dev.silas.vmdroid`; `VmDroidApp` with `val Context.vmDroid: VmDroidApp`; `versionCode = 1`, `versionName = "0.1.0"`; image file `vm-droid-guest.zip`; CI artefacts `vm-droid-apk` and `vm-droid-guest`; guest hostname `vm-droid`.
- Produces: `AudioLink(ready: () -> Boolean, connect: (Long) -> ParcelFileDescriptor, onPcm: (ByteArray) -> Unit, log: (String) -> Unit)`. `onPcm` gets each AUDIO payload (empty means silence). MIC_ON/MIC_OFF are read and ignored. It is constructed but not started until Task 11.
- Produces: `display/Presenter.kt` keeps the native presenter wrapper but no longer knows a `Presentation`; Task 7 drives it.
- Keeps unchanged: `Avf`, `VmSpec`, `VmController` (minus audio devices and microphone), `ControlLink`, `Protocol`, `FileLink`, `FileServer`, `SharedFramebuffer`, `framebuffer.c`, `Fallback`, `SettingsStore` (minus touch, mouse and audio settings), `Key`, `KeyCodes`.

- [ ] **Step 1:** Copy the tree of the named commit (without `.git` and `docs/`), commit it untouched as `Import glass-vm at 77444cf` so the later diff shows only our changes.
- [ ] **Step 2:** Rename packages, ids, names and artefacts as listed. Error texts say "VM Droid image". Remove the manifest's microphone permission and service type.
- [ ] **Step 3:** Delete the listed files and tests. Replace the main screen with a temporary one: import image, Start, Shut down, log. `MainActivity` no longer handles displays, keys or mice.
- [ ] **Step 4:** Run the app verification command. Expected: tests pass, lint clean, APK built.
- [ ] **Step 5:** Run `python3 -m unittest -v` in `guest/agent`. Expected: all pass.
- [ ] **Step 6:** Commit, push, and confirm both workflows are green (`gh run watch`).

### Task 2: Guest: encrypted data disk in the initramfs

**Files:**
- Create: `guest/disk/vmdroid-disk.c` (stream endpoint + protocol), `guest/disk/Makefile`, `guest/disk/disk.sh` (cryptsetup, install, update), `guest/disk/hook` and `guest/disk/local-top` (initramfs-tools), `guest/disk/test_protocol.py`, `guest/disk_test.py`
- Modify: `guest/build.sh`, `guest/packages.txt` (+ `cryptsetup-bin`, `rsync`), `guest/overlay/etc/glassvm/version` (27), `guest/boot_test.py` and `guest/gpu_apps_test.py` (boot through the disk step), `.github/workflows/guest.yml`

**Interfaces:**
- Boot parameters: `root=/dev/mapper/vmdroid`, `glassvm.data=/dev/vdb` (the data disk), `glassvm.disk=vsock` (default: listen on vsock 7003, accept only CID 2) or `glassvm.disk=port` (tests: use `/dev/virtio-ports/vmdroid.disk`).
- Messages on that stream, one request at a time:
  - guest → phone `24 DISK_STATE`: UTF-8 `blank` (no LUKS header on the data disk) or `locked`.
  - phone → guest `25 DISK_FORMAT`: `u16 n, disk key (n = 64 bytes), u16 m, recovery key (UTF-8)`. Only valid after `blank`.
  - phone → guest `26 DISK_UNLOCK`: the 64-byte disk key. Only valid after `locked`.
  - phone → guest `29 DISK_RECOVER`: `u16 m, recovery key, u16 n, new disk key (n = 64 or 0)`. Only valid after `locked`. With a new key: remove key slot 0, add the new key as slot 0.
  - guest → phone `27 DISK_PROGRESS`: `u8 percent` during install and update.
  - guest → phone `28 DISK_RESULT`: empty for success, otherwise UTF-8 error text. After an error the guest sends `24` again and waits; after success it closes the stream and boots.
- LUKS2, `aes-xts-plain64`, 512-bit volume key. Slot 0: disk key, `pbkdf2` with forced 1000 iterations (the key is random). Slot 1: recovery key, `argon2id` with cryptsetup's defaults. Opened as `vmdroid` with `--allow-discards`. File system ext4 labelled `vmdroid`, mounted `noatime,discard`.
- Install: after formatting, copy the mounted read-only system disk (`/dev/vda`) into the new file system with `rsync -aHAX --info=progress2`, progress forwarded as `27`.
- Update: after unlocking, if `/etc/glassvm/version` on `/dev/vda` is greater than the installed one, `rsync` the paths listed in `/usr/share/glassvm/owned-files` from the system disk (deleting within those paths), then the version file. `guest/build.sh` writes that list: `/usr/local`, `/etc/glassvm`, `/lib/modules/<kernel>`, and every file of `guest/overlay` and `guest/disk` outside those. `/etc/fstab` on the system disk already names `/dev/mapper/vmdroid`.
- Keys are passed to cryptsetup on stdin or a pipe, never as arguments or files, and the helper's buffers are zeroed after use.
- `rootfs.img` is no longer grown: `x-systemd.growfs` goes away, the file system is created for the data disk's size.

- [ ] **Step 1: Write `guest/disk/test_protocol.py`** (runs the helper built for the host against a socketpair with a fake `disk.sh`):

```python
def test_state_then_unlock_ok(self):      # fake reports locked; 26 with 64 bytes -> 28 with empty payload
def test_format_refused_when_locked(self): # 25 after "locked" -> 28 "not blank", then 24 again
def test_wrong_key_can_retry(self):        # fake fails once -> 28 with text, 24 "locked", second 26 -> 28 empty
def test_bad_lengths(self):                # 26 with 63 bytes, 25 with n != 64, length > 8 MiB -> 28 error, no script call
def test_unknown_type(self):               # type 99 -> 28 "unexpected message 99"
```

- [ ] **Step 2:** Run it. Expected: fails, helper missing.
- [ ] **Step 3:** Implement the helper, `disk.sh`, the hook and the `local-top` script; build them in `guest/build.sh` and add them to the initramfs (with `cryptsetup`, `rsync`, `dm_crypt`, the vsock and virtio-console modules).
- [ ] **Step 4:** Run `test_protocol.py`. Expected: pass.
- [ ] **Step 5: Write `guest/disk_test.py`** (QEMU, system disk read-only, a sparse 6 GiB data disk, a `virtserialport` named `vmdroid.disk` on a Unix socket). It asserts, in this order:

```python
# 1. blank disk: 24 "blank"; 25 -> progress reaches 100, 28 ok; agent says HELLO; `findmnt /` shows /dev/mapper/vmdroid
# 2. reboot: 24 "locked"; 26 with a wrong key -> 28 error and 24 again; 26 with the right key -> HELLO
# 3. reboot: 29 with the recovery key and a new key -> HELLO; reboot: the old key fails, the new key works
# 4. a file written in step 1 under /home/glass is still there in step 3
# 5. update: boot with a system disk whose version is one higher and a marker file in /usr/local -> marker and version present, the /home file kept
# 6. the data disk file's allocated size is below 5 GiB after install (it stayed sparse)
```

- [ ] **Step 6:** Change `boot_test.py` and `gpu_apps_test.py` to create a data disk and answer the disk step with a shared helper (`guest/agent/fake_phone.py: open_disk(path, key)`), so every existing test runs on the encrypted root.
- [ ] **Step 7:** Add `disk_test.py` and `test_protocol.py` to `guest.yml`. Push; expected: the guest workflow is green.
- [ ] **Step 8:** Commit.

### Task 3: App: disk key storage and recovery key

**Files:**
- Create: `app/src/main/java/dev/silas/vmdroid/keys/DiskKeys.kt`, `keys/KeystoreWrapper.kt`, `keys/RecoveryKey.kt`, `keys/BiometricGate.kt`
- Test: `app/src/test/java/dev/silas/vmdroid/DiskKeysTest.kt`, `RecoveryKeyTest.kt`
- Modify: `app/build.gradle.kts` (+ `androidx.biometric:biometric`), `MainActivity` becomes a `FragmentActivity`

**Interfaces:**
- Produces:

```kotlin
/** Wraps bytes with a key that needs the fingerprint for every use. */
interface KeyWrapper {
    val canCreate: Boolean                                   // a strong biometric is enrolled
    fun create()                                             // replaces any existing key
    suspend fun wrap(plain: ByteArray): ByteArray            // shows the prompt
    suspend fun unwrap(wrapped: ByteArray): ByteArray        // shows the prompt
}
class KeyGone : Exception()        // key missing or permanently invalidated
class NotConfirmed : Exception()   // prompt cancelled or failed

class DiskKeys(private val wrapper: KeyWrapper, private val file: File, private val random: SecureRandom = SecureRandom()) {
    val hasKey: Boolean
    suspend fun createNew(): ByteArray      // 64 random bytes, stored wrapped, returned unwrapped
    suspend fun open(): ByteArray           // throws KeyGone or NotConfirmed
    fun forget()                            // deletes the wrapped key
}
object RecoveryKey {
    fun generate(random: SecureRandom): String   // 160 bits as 8 groups of 4 from "ABCDEFGHJKLMNPQRSTUVWXYZ23456789", joined by "-"
    fun normalize(typed: String): String?        // upper case, O->0 is NOT mapped, spaces and dashes ignored; null unless 32 valid characters
}
```

- `KeystoreWrapper`: AES-256-GCM key `vmdroid-disk`, `setUserAuthenticationRequired(true)`, `setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG)`, `setInvalidatedByBiometricEnrollment(true)`, StrongBox when `FEATURE_STRONGBOX_KEYSTORE` is present, falling back to the TEE if creation fails. `KeyPermanentlyInvalidatedException` and a missing alias map to `KeyGone`. `BiometricGate` runs a `BiometricPrompt` with the cipher as `CryptoObject`, title "Unlock Linux", no device-credential fallback.
- Callers overwrite returned key arrays with zeros when done.

- [ ] **Step 1: Write the tests** with a fake `KeyWrapper`:

```kotlin
@Test fun createdKeyOpensAgain()          // createNew() == open(), 64 bytes, file content != key
@Test fun cancelledPromptKeepsTheKey()    // wrapper throws NotConfirmed -> open() throws it, hasKey still true
@Test fun invalidatedKeyReportsKeyGone()  // wrapper throws KeyGone -> open() throws KeyGone, file untouched
@Test fun damagedFileReportsKeyGone()     // truncated file -> KeyGone, no other exception
@Test fun recoveryKeyShape()              // matches ([A-HJ-NP-Z2-9]{4}-){7}[A-HJ-NP-Z2-9]{4}; two calls differ
@Test fun normalizeAcceptsSloppyTyping()  // "abcd efgh-..." -> canonical form; 31 characters or a '1' -> null
```

- [ ] **Step 2:** Run them: fail (classes missing). **Step 3:** Implement. **Step 4:** Run: pass. **Step 5:** Add to `docs/phone-checklist.md`: prompt appears, cancel keeps the VM off, enrolling a new fingerprint leads to the recovery screen. Commit.

### Task 4: App: start with the encrypted disk

**Files:**
- Create: `link/DiskLink.kt`, `vm/StartKeys.kt`, `vm/DataDisk.kt`
- Modify: `avf/Avf.kt` (`VmSpec`, second disk), `vm/VmController.kt`, `vm/GuestImage.kt`, `vm/ImageImport.kt`, `vm/SettingsStore.kt`, `link/Protocol.kt` (types 24–29), `link/ControlLink.kt` (`NEEDED_VERSION = 27`)
- Test: `DiskLinkTest.kt`, `StartKeysTest.kt`, `VmTest.kt` (extend)

**Interfaces:**
- Consumes: Task 2's messages; Task 3's `DiskKeys`, `RecoveryKey`.
- Produces:

```kotlin
/** How this start opens the disk. Arrays are zeroed by StartKeys.clear(). */
sealed interface DiskOpen {
    class Install(val key: ByteArray, val recovery: String) : DiskOpen
    class Unlock(val key: ByteArray) : DiskOpen
    class Recover(val recovery: String, val newKey: ByteArray?) : DiskOpen
}
/** Holds the keys for one start sequence only. */
class StartKeys(val open: DiskOpen) { fun clear(); val cleared: Boolean }

sealed interface DiskResult { object Opened : DiskResult; data class Failed(val message: String) : DiskResult }
class DiskLink(private val connect: (Long) -> ParcelFileDescriptor, private val log: (String) -> Unit) {
    /** Blocks until the guest has opened the disk or refused. [onProgress] gets 0..100 during install or update. */
    fun open(how: DiskOpen, installed: Boolean, alive: () -> Boolean, onProgress: (Int) -> Unit): DiskResult
}
class DataDisk(directory: File) { val file: File; val installed: Boolean; fun create(sizeBytes: Long); fun markInstalled(); fun erase() }
```

- `VmSpec` gains `dataDisk: File`; boot parameters become `root=/dev/mapper/vmdroid` plus `glassvm.data=/dev/vdb`; `rootfs.img` is attached read-only, the data disk read-write.
- `VmController.start(settings: VmSettings, keys: StartKeys, onEnd: () -> Unit): Boolean`. New state `VmState.Opening(gpu: GpuBackend, progress: Int?)` between `Booting` and `Running`. `StartKeys.clear()` runs when a backend has been up for 60 s, when the start fails, and when the VM ends.
- Rules in `DiskLink.open`: `blank` + `installed == true` → `Failed("The Linux disk is damaged or was replaced. Nothing was changed.")`, nothing sent. `blank` + `Install` → 25. `locked` + `Unlock` → 26. `locked` + `Recover` → 29. Any other pairing → `Failed`. After a successful Install: `DataDisk.markInstalled()` and the recovered or new key is what `DiskKeys` holds.
- A disk failure is not a GPU failure: `Fallback` is not consulted and no backend is marked broken.
- Importing an image no longer touches the data disk. `Settings` gains `diskGib: Int = 16` (choices 8, 16, 32, 64; only changeable while `!DataDisk.installed`). Before `DataDisk.create`, free space is checked: at least the image's size plus 1 GiB, else the start fails with a message naming the amount.

- [ ] **Step 1: Write the tests** (fake guest on a pipe pair):

```kotlin
@Test fun installSendsFormatAndReportsProgress()   // blank, not installed -> type 25 with 64-byte key + recovery; progress 10, 100; Opened
@Test fun blankButInstalledIsRefused()             // nothing written to the stream; Failed with the text above
@Test fun unlockWithWrongKeyFails()                // 28 with text -> Failed(text)
@Test fun recoverSendsNewKeyWhenThereIsOne()       // payload ends with u16 64 + key; with null -> u16 0
@Test fun guestEndingMidwayFails()                 // alive() false -> Failed, returns within 2 s
@Test fun oversizedOrUnknownMessageFails()         // length 9 MiB or type 99 -> Failed, no exception
@Test fun keysAreZeroedAfterClear()                // every array all zero, cleared == true
@Test fun bootParamsUseTheMapper()                 // contains "root=/dev/mapper/vmdroid" and "glassvm.data=/dev/vdb", not "root=/dev/vda"
```

- [ ] **Step 2:** Run: fail. **Step 3:** Implement. **Step 4:** Run the app verification command: pass. **Step 5:** Commit.

### Task 5: App: one-time codes and sessions

**Files:**
- Create: `web/login/Codes.kt`, `web/login/Sessions.kt` under `app/src/main/java/dev/silas/vmdroid/`
- Test: `CodesTest.kt`, `SessionsTest.kt`

**Interfaces:**
- Produces:

```kotlin
class Codes(private val random: SecureRandom, private val now: () -> Long) {
    val current: StateFlow<CodeView>          // CodeView(code: String, validUntil: Long, blocked: Boolean)
    fun check(typed: String): CodeAnswer      // Accepted | Wrong | Malformed | Blocked
    fun allowAgain()                          // lifts the block, new code
    fun tick()                                // called once a second; replaces an expired code
}
class Sessions(private val random: SecureRandom, private val now: () -> Long) {
    val current: StateFlow<SessionView?>      // SessionView(browser: String, address: String, connected: Boolean)
    fun open(browser: String, address: String): String   // 64 hex characters; ends the previous session, calls onEnd for it
    fun valid(token: String?): Boolean
    fun setConnected(connected: Boolean)
    fun end()
    var onEnd: () -> Unit
}
```

- Values from the spec: 6 digits; valid 60 s and for one login; 3 wrong attempts replace the code; 10 wrong attempts in a row (across codes) block until `allowAgain()`; a correct code resets the count. `Malformed` (not exactly 6 digits after removing spaces) does not count. Comparison with `MessageDigest.isEqual`. A session ends after 30 minutes with `connected == false`.

- [ ] **Step 1: Write the tests:**

```kotlin
@Test fun codeIsSixDigitsAndChangesAfterUse()
@Test fun codeExpiresAfterSixtySeconds()          // at 60_000 ms check(old) == Wrong, current.code differs
@Test fun threeWrongAttemptsReplaceTheCode()
@Test fun tenWrongAttemptsBlockUntilAllowed()     // even the right code -> Blocked; allowAgain() -> Accepted
@Test fun malformedDoesNotCount()                 // "12 34 56" is accepted when right; "abc", "" -> Malformed, counter unchanged
@Test fun secondLoginEndsTheFirstSession()        // first token invalid, onEnd called once
@Test fun idleSessionEndsAfterThirtyMinutes()     // not while connected
@Test fun tokenIsCheckedInConstantTimeAndNullIsInvalid()
```

- [ ] **Step 2:** fail. **Step 3:** implement. **Step 4:** pass. **Step 5:** commit.

### Task 6: App: HTTPS server

**Files:**
- Create: `web/Certificate.kt`, `web/WebServer.kt`, `web/Addresses.kt`, `web/Signalling.kt` (interface only)
- Test: `WebServerTest.kt`, `AddressesTest.kt`, `CertificateTest.kt`
- Modify: `app/build.gradle.kts` (Ktor server core, netty, websockets; `org.bouncycastle:bcpkix-jdk18on`; packaging excludes for Netty's `META-INF` duplicates), manifest (`ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`)

**Interfaces:**
- Consumes: `Codes`, `Sessions`.
- Produces:

```kotlin
class Certificate private constructor(val keyStore: KeyStore, val fingerprint: String) {   // fingerprint: SHA-256, "AB:CD:…"
    companion object { fun loadOrCreate(file: File, password: CharArray): Certificate }    // ECDSA P-256, 10 years, CN "VM Droid"
}
object Addresses { fun usable(interfaces: List<NetworkInterface>): List<String> }           // up, not loopback; IPv4 site-local and CGNAT first
interface Signalling {                                                                      // implemented in Task 7
    fun onOpen(send: (String) -> Unit)
    fun onMessage(text: String)
    fun onClose()
}
class WebServer(certificate: Certificate, codes: Codes, sessions: Sessions, assets: (String) -> ByteArray?, signalling: Signalling, log: (String) -> Unit) {
    fun start(port: Int = 8443); fun stop()
}
```

- The certificate carries no address names (a changing address must not need a new certificate; the browser warning is accepted once per origin anyway). Its private key file lives in the app's private storage, password from the Keystore without user authentication.
- Routes: `GET /` and `GET /assets/{name}` from `assets`; `POST /login` (form field `code`) → 204 and `Set-Cookie: session=<token>; Secure; HttpOnly; SameSite=Strict; Path=/`, or 401 `{"error":"wrong"|"blocked"}` or 400 for malformed; `POST /logout` → 204, ends the session; WebSocket `/signal` → 401 without a valid session cookie, closes when the session ends. Everything else 404. Request bodies over 1 KiB and WebSocket text frames over 64 KiB are refused. Headers on every response: `Content-Security-Policy: default-src 'self'; connect-src 'self'; media-src 'self' blob:; frame-ancestors 'none'`, `Referrer-Policy: no-referrer`, `X-Content-Type-Options: nosniff`, `Cache-Control: no-store`.
- `POST` requests must carry an `Origin` equal to the request's own origin, else 403.
- mDNS: `NsdManager` service `_https._tcp`, name `vm-droid`, while the server runs. It is for discovery only; it gives no host name.

- [ ] **Step 1: Write the tests** (Ktor `testApplication` for routes; a real start on a free port for TLS):

```kotlin
@Test fun pageIsServedWithSecurityHeaders()
@Test fun loginWithTheCodeSetsASecureCookie()        // Secure; HttpOnly; SameSite=Strict
@Test fun wrongCodeIs401AndBlockedSaysSo()
@Test fun signalNeedsASession()                      // 401 without cookie, open with it, closed after sessions.end()
@Test fun foreignOriginIsRefused()                   // POST /login with Origin https://evil.example -> 403, counter unchanged
@Test fun largeBodiesAndFramesAreRefused()           // 2 KiB body -> 413; 65 KiB frame -> socket closed, onMessage not called
@Test fun unknownPathsAre404()                       // "/assets/../x", "/login" with GET, "/anything"
@Test fun certificateIsStableAcrossLoads()           // same fingerprint from the same file
@Test fun addressesFollowTheInterfaces()             // wlan0 192.168.1.5 + ap0 192.168.43.1 -> both; after wlan0 changes -> the new one; loopback and down interfaces never
@Test fun tlsHandshakeWorksWithTheStoredCertificate()
```

- [ ] **Step 2:** fail. **Step 3:** implement. **Step 4:** run the app verification command: pass, and the 16 KB check in CI still passes (Netty's native transports are excluded; NIO only). **Step 5:** commit.

### Task 7: App: WebRTC stream of the framebuffer

**Files:**
- Create: `stream/FramebufferCapturer.kt`, `stream/Peer.kt`, `stream/SignalMessages.kt`, `stream/StreamSize.kt`
- Modify: `display/Presenter.kt`, `app/build.gradle.kts` (libwebrtc), `vm/VmController.kt` (uses `setDisplay` from the stream)
- Test: `SignalMessagesTest.kt`, `StreamSizeTest.kt`

**Interfaces:**
- Consumes: `Signalling` (Task 6), `SharedFramebuffer`, `VmController.setDisplay(DisplayMode?)`, `VmController.framebuffer`.
- Produces:

```kotlin
object StreamSize { fun clamp(width: Int, height: Int, maxWidth: Int, maxHeight: Int): DisplayMode }  // even numbers, at least 640x480, aspect kept when scaling down, 60 fps
/** One browser at a time. A new offer replaces the previous connection. */
class Peer(context: Context, vm: VmController, bridge: ControlBridge, sessions: Sessions, log: (String) -> Unit) : Signalling {
    val stats: StateFlow<StreamStats?>     // StreamStats(width, height, fps, kbps)
    fun close()
}
interface ControlBridge {                  // implemented in Task 8
    fun onOpen(sendToBrowser: (ByteArray) -> Unit)
    fun onMessage(data: ByteArray)
    fun onClose()
}
```

- Signalling JSON (both directions, one object per text frame): `{"type":"offer"|"answer","sdp":"…"}`, `{"type":"candidate","candidate":"…","sdpMid":"…","sdpMLineIndex":0}`, phone → browser `{"type":"error","message":"…"}`. The browser offers (video receive-only, audio receive-only, data channel `control`: ordered, reliable); the phone answers. Unknown or malformed objects are ignored and logged once.
- Before adding the dependency, check its current version, its licence, and that its `libjingle_peerconnection_so.so` has 16 KB LOAD alignment. If it does not, stop and report (escalate to Silas) instead of working around it.
- `FramebufferCapturer`: a `SurfaceTextureHelper` whose Surface the native presenter writes to (the same `NativeFramebuffer.present` call glass-vm used); frames are forwarded only when produced. `Peer` uses `HardwareVideoEncoderFactory` restricted to H.264; when the answer would contain no H.264 hardware codec it sends the error "This phone offers no hardware H.264 encoder." and closes. Sender parameters: `degradationPreference = MAINTAIN_RESOLUTION`, max bitrate 20 Mbit/s, min 2, start 8, 60 fps.
- Until Task 8 exists, `VmDroidApp` passes a `ControlBridge` that ignores everything.
- ICE: no servers, host candidates only. `Sessions.setConnected` follows the connection state. On disconnect: `vm.setDisplay(null)` and `bridge.onClose()`.
- The size comes from the bridge (Task 8), which calls `vm.setDisplay(StreamSize.clamp(…))`; `Peer` restarts the capturer's texture size when the mode changes.

- [ ] **Step 1: Write the tests:**

```kotlin
@Test fun clampKeepsNormalSizes()            // 1920x1080 -> 1920x1080
@Test fun clampRoundsToEven()                // 1367x769 -> 1366x768
@Test fun clampScalesDownKeepingAspect()     // 5120x2880 with max 1920x1200 -> 1920x1080
@Test fun clampRaisesTinyAndZero()           // 0x0, 10x10, -5x700 -> at least 640x480
@Test fun parsesOfferAnswerCandidate()
@Test fun ignoresMalformedSignals()          // "", "{", {"type":"offer"} without sdp, 1 MB of 'a' -> null, no exception
```

- [ ] **Step 2:** fail. **Step 3:** implement, including the dependency check. **Step 4:** app verification command passes; CI's 16 KB step passes. **Step 5:** add to `docs/phone-checklist.md`: picture appears, stays sharp when the network is throttled, still desktop sends under 100 kbit/s, `adb logcat` shows the hardware encoder's name. Commit.

### Task 8: Input from the browser

**Files:**
- Create: `stream/BrowserControl.kt` (implements `ControlBridge`)
- Modify: `link/Protocol.kt` (`ABS_INPUT = 9`, `SIZE = 30`), `guest/agent/glassvm_agent.py` (absolute pointer), `guest/agent/test_agent.py`, `guest/overlay/etc/glassvm/version` (28), `link/ControlLink.kt` (`NEEDED_VERSION = 28`), `guest/boot_test.py`
- Test: `BrowserControlTest.kt`

**Interfaces:**
- Consumes: `VmController.send(type, payload)`, `VmController.setDisplay`, `StreamSize.clamp`, `Settings` (new `maxWidth: Int = 1920`, `maxHeight: Int = 1200`; choices 1920x1200, 2560x1440, 3840x2160).
- Browser → phone messages on `control`, same framing: `1 INPUT` (relative device and keys), `9 ABS_INPUT` (absolute device), `2 TEXT`, `6 CLIPBOARD` (Task 12), `30 SIZE` (`u16 width, u16 height`, handled by the app, never forwarded). Everything else is dropped.
- Checks before forwarding: frame length matches the header; INPUT and ABS_INPUT payloads are a multiple of 8 bytes and at most 64 events; INPUT allows `EV_KEY` codes 1..248 and 0x110..0x112 with values 0/1, `EV_REL` codes 0, 1, 8, 6, 11, 12; ABS_INPUT allows `EV_ABS` codes 0 and 1 with values 0..65535, `EV_KEY` 0x110..0x112, `EV_REL` 8, 6, 11, 12; TEXT at most 4096 bytes of valid UTF-8; SIZE at most 2 per second (later ones replace a pending one).
- `BrowserControl` tracks held keys and buttons per device and sends their releases on `onClose()`.
- Guest: `9 ABS_INPUT` goes to a second uinput device "VM Droid pointer" with `ABS_X`/`ABS_Y` 0..65535, `BTN_LEFT/RIGHT/MIDDLE`, `REL_WHEEL`, `REL_HWHEEL` and their hi-res codes, created at agent start.

- [ ] **Step 1: Write the tests:**

```kotlin
@Test fun validInputIsForwardedUnchanged()
@Test fun unknownTypesAreDropped()                 // 3 SHUTDOWN, 4 START, 5 STOP, 7, 99 -> nothing sent
@Test fun badPayloadsAreDropped()                  // 7-byte INPUT, 65 events, key code 600, ABS value 70000, invalid UTF-8, truncated frame
@Test fun heldKeysAndButtonsAreReleasedOnClose()   // down A, down BTN_LEFT (abs) -> onClose sends both ups, each to its device's type
@Test fun sizeIsClampedAndRateLimited()            // 5 SIZE messages in 100 ms -> two setDisplay calls, the last with the last size
```

```python
def test_abs_input_goes_to_the_pointer(self):   # 9 with ABS_X=32768 -> emitted on the absolute device, not the relative one
def test_abs_input_rejects_other_codes(self):   # EV_ABS code 5 -> ignored
```

- [ ] **Step 2:** fail. **Step 3:** implement both sides; `boot_test.py` moves the absolute pointer to a known desktop spot and checks the menu opens there. **Step 4:** app and agent tests pass; guest workflow green. **Step 5:** commit.

### Task 9: The page

**Files:**
- Create: `web/package.json`, `web/tsconfig.json`, `web/src/index.html`, `web/src/style.css`, `web/src/main.ts`, `web/src/login.ts`, `web/src/stream.ts`, `web/src/keys.ts`, `web/src/pointer.ts`, `web/src/touch.ts`, `web/src/wire.ts`, `web/src/toolbar.ts`, `web/test/*.test.ts`
- Modify: `app/build.gradle.kts` (task `buildWeb` runs `npm ci && npm run build` into `app/src/main/assets/web`, before `preBuild`), `.github/workflows/app.yml` (setup-node, `npm test`), `.gitignore`

**Interfaces:**
- Consumes: Task 6's routes, Task 7's signalling JSON, Task 8's message rules.
- Produces: `index.html`, `app.js`, `style.css` in the app's assets, served as `/`, `/assets/app.js`, `/assets/style.css`. No inline script or style (the CSP forbids them).
- `wire.ts`: `encode(type: number, payload: Uint8Array): Uint8Array`, `inputEvents(events: [number, number, number][]): Uint8Array`, `size(w: number, h: number): Uint8Array`.
- `keys.ts`: `linuxCode(code: string): number | undefined`, covering every `KeyboardEvent.code` of a 105-key ISO keyboard, the function row, navigation block, numpad, `IntlBackslash`, `ContextMenu`, `MetaLeft/Right`.
- `pointer.ts`: `toAbs(clientX, clientY, videoRect, videoWidth, videoHeight): [number, number] | null` (accounts for letterboxing; null outside the picture).
- Behaviour: login form (one field, `inputmode="numeric"`, `autocomplete="one-time-code"`), messages for wrong and blocked. After login the video fills the window (`object-fit: contain`, black background, local cursor hidden over it). Sends SIZE with `innerWidth × devicePixelRatio` on connect and on resize. Reconnects with backoff 1, 2, 5 s while `/signal` opens; on 401 it shows the login form. All held keys released on `blur` and `visibilitychange`. `preventDefault` on keys while the video has focus. In full screen it calls `navigator.keyboard.lock()` when present.
- Toolbar (handle at the top edge): full screen, pointer lock (then `movementX/Y` as INPUT `EV_REL`), keys Esc / Tab / Super / Alt+Tab / Ctrl+Alt+Del, soft keyboard (hidden text field → TEXT), statistics from `getStats()` (resolution, fps, kbit/s, round-trip ms), Log out (`POST /logout`, then the login form).
- Touch: one finger moves and taps (left click), two fingers scroll, long press (500 ms without moving 10 px) right-clicks.

- [ ] **Step 1: Write the tests** (vitest):

```ts
test("letters, digits and modifiers map to Linux codes")      // KeyA 30, Digit1 2, Enter 28, Escape 1, ShiftLeft 42, ControlRight 97, AltRight 100, MetaLeft 125, IntlBackslash 86
test("every code in the ISO-105 list has a mapping")
test("toAbs handles letterboxing")                            // 1920x1080 video in a 1000x1000 box: centre -> [32768, 32768]; a point in the black bar -> null
test("inputEvents packs big-endian u16,u16,i32")
test("size message is type 30 with two u16")
test("long press becomes a right click, a moved finger does not")
```

- [ ] **Step 2:** fail. **Step 3:** implement. **Step 4:** `npm --prefix web test && npm --prefix web run build` pass; the app verification command passes with the assets in the APK (`unzip -l` shows `assets/web/index.html`). **Step 5:** commit.

### Task 10: Phone screen and service

**Files:**
- Create: `ui/VmDroidScreen.kt` (replaces the temporary screen), `ui/RecoveryScreens.kt`, `vm/StartFlow.kt`
- Modify: `MainActivity.kt`, `VmDroidApp.kt`, `vm/VmService.kt`
- Test: `StartFlowTest.kt`

**Interfaces:**
- Consumes: `DiskKeys`, `RecoveryKey`, `DataDisk`, `StartKeys`, `VmController`, `Codes`, `Sessions`, `Certificate`, `Addresses`, `WebServer`, `Peer`.
- Produces:

```kotlin
sealed interface StartStep { object NeedImage; object NeedFingerprintSetup; class ShowRecoveryKey(val key: String); object Starting; class NeedRecoveryKey(val reason: String); class Failed(val message: String) }
class StartFlow(keys: DiskKeys, disk: DataDisk, wrapperCanCreate: () -> Boolean, random: SecureRandom) {
    suspend fun begin(): Pair<StartStep, StartKeys?>                       // decides install / unlock / recovery
    suspend fun withRecoveryKey(typed: String): Pair<StartStep, StartKeys?>
}
```

- Rules: no data disk yet → needs an enrolled strong biometric (else `NeedFingerprintSetup`), creates key and recovery key, shows the recovery key once with a "I saved it" confirmation before the VM starts. Installed + key present → fingerprint → `Unlock`. `KeyGone` → `NeedRecoveryKey("The fingerprint key is no longer valid.")`. With a typed recovery key: if a biometric is enrolled, make a new wrapper key and disk key (`Recover(recovery, newKey)`), else `Recover(recovery, null)`. `NotConfirmed` → `Failed("Not confirmed.")`, nothing changes.
- Screen while off: Start, Import image, Settings (graphics, memory, layout, maximum size, disk size before install, shared folder with the note "Files in this folder are outside the encrypted disk", Reinstall Linux with a typed confirmation), Log. While opening: progress for install and update. While running: renderer line (as glass-vm), every address from `Addresses` as `https://<ip>:8443`, the code in large digits with a countdown, "Logins are blocked" with "Allow logins", the certificate fingerprint behind "Details", who is connected with Disconnect, stream statistics, Shut down. `FLAG_SECURE` on the activity.
- `VmService` owns `WebServer` and `Peer` for the lifetime of the VM, holds a `WifiManager.WIFI_MODE_FULL_LOW_LATENCY` lock next to the wake lock, and watches `ConnectivityManager` to refresh the address list. Its notification says "Linux is running" and, when someone is connected, the browser's name.

- [ ] **Step 1: Write the tests** (fakes for wrapper and disk):

```kotlin
@Test fun firstStartCreatesKeysAndShowsTheRecoveryKey()   // ShowRecoveryKey, StartKeys.open is Install with that recovery key
@Test fun firstStartWithoutFingerprintAsksToSetOneUp()    // NeedFingerprintSetup, no disk created, no key stored
@Test fun normalStartUnlocks()
@Test fun cancelledPromptStartsNothing()                  // Failed, StartKeys null
@Test fun invalidatedKeyAsksForTheRecoveryKey()           // NeedRecoveryKey, DataDisk untouched, DiskKeys.forget() not called yet
@Test fun recoveryWithFingerprintMakesANewKey()           // Recover with 64-byte newKey; DiskKeys holds it after the VM reports Opened
@Test fun recoveryWithoutFingerprintIsOneStartOnly()      // Recover(recovery, null); hasKey stays false
@Test fun mistypedRecoveryKeyIsRejectedLocally()          // normalize() null -> NeedRecoveryKey again, no VM start
```

- [ ] **Step 2:** fail. **Step 3:** implement. **Step 4:** app verification command passes. **Step 5:** extend `docs/phone-checklist.md` with the full first-run walk-through (import, fingerprint, recovery key, install progress, address, code, desktop, screen off, disconnect, shut down, start again). Commit and push; both workflows green.

**This is the first deliverable. Stop here and hand the APK and image to Silas for the phone checklist before Tasks 11 and 12.**

### Task 11: Sound in the browser

**Files:**
- Create: `stream/GuestAudio.kt`; if the fallback is needed also `stream/OpusChannel.kt` and `web/src/audio.ts`
- Modify: `stream/Peer.kt`, `vm/VmController.kt` (starts `AudioLink` with `onPcm`)
- Test: `GuestAudioTest.kt`

**Interfaces:**
- Consumes: `AudioLink.onPcm` (48 kHz, 16-bit, stereo, 20 ms pieces; empty means silence).
- Produces: `class GuestAudio { fun feed(pcm: ByteArray); fun read(into: ByteBuffer) }`: a jitter buffer of at most 200 ms that returns silence when empty and drops the oldest audio when full.
- **Spike first, one hour at most:** does the chosen libwebrtc build let the app replace the recorded buffer (`JavaAudioDeviceModule`'s audio buffer callback or a custom `AudioDeviceModule`) without the microphone permission? If yes: an Opus audio track fed from `GuestAudio`. If no: Opus from `MediaCodec` (`audio/opus`, 48 kHz stereo, 96 kbit/s, 20 ms) sent on a second data channel `audio` (unordered, no retransmits) as `u32 sequence + packet`, decoded in the page with WebCodecs `AudioDecoder` into an `AudioWorklet`. Write the outcome of the spike into the spec's Stream section.
- The app must not request `RECORD_AUDIO`.

- [ ] **Step 1: Write the tests:**

```kotlin
@Test fun emptyBufferReadsSilence()
@Test fun fedAudioComesOutInOrder()
@Test fun overflowDropsTheOldest()        // feed 400 ms, read: the last 200 ms come out
@Test fun emptyPayloadMeansSilenceNotAnError()
```

- [ ] **Step 2:** fail. **Step 3:** spike, then implement the path it picked. **Step 4:** verification commands pass. **Step 5:** phone checklist: a video in Chromium plays with sound in sync within about 100 ms; no microphone indicator appears on the phone. Commit.

### Task 12: Clipboard

**Files:**
- Create: `web/src/clipboard.ts`, `web/test/clipboard.test.ts`
- Modify: `stream/BrowserControl.kt`, `vm/VmController.kt` (the phone's own clipboard sync is removed; `ClipboardSync` now pairs the browser with Linux), `web/src/toolbar.ts`
- Test: `BrowserControlTest.kt` (extend)

**Interfaces:**
- Browser → phone `6 CLIPBOARD` (UTF-8, at most 1 MiB) is forwarded to the guest. Guest → phone `21 GUEST_CLIPBOARD` is sent to the browser on `control` unchanged.
- Page: with `navigator.clipboard.readText` available and permitted, send the clipboard on window focus if it changed; write Linux's text with `writeText` when the document has focus. Otherwise: a `paste` event on the page sends its text as CLIPBOARD and then Ctrl+V as INPUT; the toolbar shows the last Linux text with a Copy button. Texts are never logged.

- [ ] **Step 1: Write the tests:**

```kotlin
@Test fun clipboardFromBrowserReachesTheGuest()
@Test fun oversizedClipboardIsDropped()        // 1 MiB + 1
@Test fun guestClipboardReachesTheBrowser()
@Test fun sameTextIsNotSentBack()              // as ClipboardSync already guarantees
```

```ts
test("paste fallback sends the text before the key")
test("unchanged clipboard is not sent again on focus")
```

- [ ] **Step 2:** fail. **Step 3:** implement. **Step 4:** verification commands pass. **Step 5:** commit.

### Task 13: README and limits

**Files:**
- Modify: `README.md`, `docs/phone-checklist.md`

- [ ] **Step 1:** Write the README in glass-vm's style: what it is, requirements (as glass-vm, without the display port), install with the three ADB commands for `dev.silas.vmdroid`, first start (fingerprint, recovery key, install), use from a browser (address, certificate warning and fingerprint, code), toolbar, settings, recovery, limits (the spec's "Known limit" and "Not covered" texts, same network only, one browser, one VM, no microphone or controllers yet), development commands, credit to glass-vm and scion-avf.
- [ ] **Step 2:** Check every README statement against the code (addresses, port, texts of buttons). Commit and push; both workflows green.
