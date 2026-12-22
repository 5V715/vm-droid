# Phone checklist

Things only a real phone can show; CI cannot check them.

- [ ] Creating or opening the disk key shows the fingerprint prompt ("Unlock Linux").
- [ ] Cancelling the prompt keeps the VM off.
- [ ] After enrolling a new fingerprint, starting leads to the recovery screen.
- [ ] A double tap on Start shows one prompt and the app stays responsive.
- [ ] The guest gets the disk key over vsock (port 7003, only from the phone itself): the first start installs, the next one unlocks. CI uses a serial port in place of vsock.
- [ ] The VM starts with a read-only system disk and a second read-write disk, and Linux sees them as /dev/vda and /dev/vdb in that order (`lsblk -o NAME,RO,SIZE`).
- [ ] Shut down and Force off end the VM at once while it installs.
- [ ] The data disk file grows with what Linux stores and shrinks again after deleting files in Linux (discard through crosvm).
- [ ] Optional, informational: a DNS-SD browser on the same Wi-Fi shows the `_https._tcp` service "vm-droid".
- [ ] The web server starts on the phone and a browser on the same network gets the page over HTTPS (Ktor, Netty and the certificate are only tested on a desktop JVM).
- [ ] The Linux desktop appears in the browser, also when nothing moves on it, and when the VM is started only after the browser connected.
- [ ] After a restart of the VM the open page shows the new desktop.
- [ ] The picture is sharp, not stretched and complete at the edges, also after the browser window changed its size (try 1920x1080 and an odd size).
- [ ] The picture stays sharp when the network is throttled: fewer frames, not a smaller or blurred picture.
- [ ] A still desktop sends under 100 kbit/s once it has settled (the picture is repeated once a second).
- [ ] During heavy motion (a full-screen video at 1920x1080) on good Wi-Fi the bitrate rises clearly above 2.5 Mbit/s, up to 20.
- [ ] After typing one letter on a still desktop, that letter appears, at the latest a second or two later.
- [ ] `adb logcat -s VmDroid` shows the hardware encoder's name ("Video encoder: ...").
- [ ] The pointer in Linux is exactly under the browser's pointer, in the corners too, and clicks, the wheel and the keyboard work.
- [ ] Closing the browser's tab with a key or a mouse button held down does not leave it held in Linux.
- [ ] Dragging the browser window's edge for a few seconds ends with a desktop of the window's final size.
- [ ] Reloading the page ten times leaves one stream and does not make the app's memory grow.
- [ ] The page logs in on the phone's address in Chrome, Firefox and Safari; a wrong code and blocked logins show their messages.
- [ ] With a German keyboard on Windows, AltGr+Q types @ in Linux; on macOS no key stays down after a Command shortcut.
- [ ] Lock pointer works (relative movement), and leaving it with Esc brings the absolute pointer back; in full screen, Esc and Alt+Tab reach Linux where the browser locks the keyboard.
- [ ] On a touch device: tap clicks, long press right-clicks, two fingers scroll in the expected direction, and the toolbar opens by touch.
- [ ] The on-screen keyboard (Android and iOS) types words, umlauts and emoji, and Backspace and Enter work, also with word suggestions on.
- [ ] In Chrome or Safari on macOS: Cmd+Z, Z (Command held) arrives twice, releasing Command keeps a held Shift down, and each press of CapsLock toggles it in Linux.
- [ ] In Firefox, one step of a mouse wheel scrolls Linux about as far as in Chrome.
- [ ] Opening the page in a second window stops the first with "Opened in another window"; "Try again" there takes it back.
- [ ] Switching the browser's Wi-Fi off and on, or roaming, brings the desktop back without asking for a code.
- [ ] On a touch device the toolbar's handle is easy to hit; with a mouse, clicks just beside and below the handle reach Linux.
