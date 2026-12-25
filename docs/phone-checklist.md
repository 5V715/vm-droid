# Phone checklist

Things only a real phone can show; CI cannot check them. Start with the walk-through, in this order;
if a step fails, note what the screen says and use Log, then Copy log.

## First run, step by step

Needs `vm-droid.apk`, `vm-droid-guest.zip` on the phone, a computer with ADB, and a computer with a
browser on the same Wi-Fi.

1. [ ] If an earlier build (from `app-debug.apk`) is installed: copy what you need out of Linux, then
        `adb uninstall dev.silas.vmdroid`. This erases Linux. Without it, `adb install vm-droid.apk` is refused.
        Install `vm-droid.apk` and open the app. It says "Linux is off", Start is greyed out, and a list shows what is missing.
2. [ ] Run the ADB commands from the list on the computer, force-stop the app, open it again. The list is gone.
3. [ ] With no fingerprint set up on the phone, the screen explains that one is needed. "Set up fingerprint" opens
       Android's settings; back in the app the explanation is gone. (Skip this if there is a fingerprint already.)
4. [ ] "Import image", choose `vm-droid-guest.zip`. The size counts up, then "Linux image" has a check mark and Start works.
        Log has the zip's SHA-256, the same as `sha256sum vm-droid-guest.zip` on the computer.
        The Log's first line names the build, such as `VM Droid 0.1.0 (6b47c33), release`, also before the first Start.
5. [ ] Look through Settings: graphics, memory, keyboard layout, largest picture, disk size, shared folder (off).
6. [ ] Tap Start. Android asks once about notifications, then "Unlock Linux" asks for the fingerprint.
7. [ ] The recovery key shows: 8 groups of 4, and a line that an earlier one no longer works. A screenshot is refused, and the list of recent apps shows no picture of it.
8. [ ] Tap Cancel. Linux is off. Start again: another fingerprint prompt and a different recovery key.
9. [ ] Tap Copy, switch to a password manager, save the key, come back: the key still shows. Tap "I saved it".
        The key is gone from the phone's clipboard then: a paste in another app gives nothing. Do this step once more with
        a stay of over a minute in the password manager: the key is gone as soon as VM Droid is in front again. And once
        with another text copied after the key: that text stays.
10. [ ] "Opening the disk…", then "Installing Linux… N %" with a bar for a minute or two, then "Starting Linux".
11. [ ] "Linux is running", with a line that names the GPU. Below it: the phone's Wi-Fi address as
        `https://<ip>:8443` and none of mobile data, a code such as
        `123 456` that counts down from 60 s and is then replaced, and "No browser is logged in."
12. [ ] Open the address on the computer. The browser warns about the certificate. "Details" in the app shows the same
        SHA-256 fingerprint as the browser. Accept it; the page asks for the code.
13. [ ] Type the code. The Linux desktop fills the window; mouse and keyboard work. The app shows "Connected:" with the browser
        (such as "Firefox on Linux"), its address, and the size, frame rate, bitrate and encode time. The notification names the browser too.
14. [ ] Paste in Linux: the recovery key copied in step 9 must not appear.
15. [ ] Turn the phone's screen off for ten minutes. The desktop goes on, without getting slow.
16. [ ] Switch the phone to another Wi-Fi, or turn on its hotspot. The app shows the new address within a few seconds, and
        it works in a browser there.
17. [ ] Type ten wrong codes in another browser. The app says "Logins are blocked"; "Allow logins" shows a new code that works.
18. [ ] Tap Disconnect. The browser goes back to the login, and the app says "No browser is logged in."
19. [ ] Log in again, then tap Shut down (or use the notification). "Shutting down", then "Linux is off" without an error. The
        notification is gone and the address no longer answers.
        "Shutting down" lasts a few seconds, not 30, and the Log does not say "Linux did not shut down in time".
20. [ ] Start again: the fingerprint, no recovery key, no install. Files made before are still there.
21. [ ] Cancel the fingerprint prompt: "Not confirmed.", and Start works again.
22. [ ] While Linux runs, swipe the app away from the recent apps, then open it: it still shows the running Linux.
        Then force-stop it and open it: "Linux is off", and the next start works.
23. [ ] Shut down, enrol one more fingerprint, tap Start: the app asks for the recovery key. A mistyped one says "That is not a
        recovery key." at once. A well-formed wrong one ends in "The recovery key does not open the Linux disk." with a button to try again.
24. [ ] Type the right one, in lower case and without dashes. One fingerprint prompt, Linux starts with all files. The next
        start needs only the fingerprint.
25. [ ] Shut down and remove every fingerprint from the phone. The app explains that each start now needs the recovery key and
        offers "Set up fingerprint". Start asks for the recovery key and says that it opens Linux once. Linux starts
        without a prompt; after a shutdown the next start asks for the recovery key again.
26. [ ] Set up a fingerprint, start, type the recovery key and cancel the fingerprint prompt: the key is still in the field, with
        "Not confirmed." Confirm this time. The next start needs only the fingerprint.
27. [ ] Choose a shared folder in Settings; its files are in `~/Android` in Linux.
28. [ ] Last, because it erases everything: Settings, "Reinstall Linux", type `erase`. The next start shows a new recovery key and installs.

## Video codecs

Only H.264 has been seen to work on a phone. For each codec: choose it in Settings, "Video codec" (Linux can keep
running), then reload the page. Run the same things each time, for example scroll a long page of small text and a
terminal. Note which choices are greyed out, with which line.

- [ ] H.264 (default): the Log has `Video codec: H.264`, then `Video encoder: c2.exynos.h264.encoder` on the Pixel 9a;
      the toolbar's statistics show `H.264` next to the size. Note how sharp text stays while scrolling and the
      kbit/s of the `Stream:` lines, to compare the others with.
- [ ] AV1: the Log has `Video codec: AV1` and `Video encoder:` with the encoder's name (note it); the statistics show
      `AV1`. Compare the sharpness of scrolling text and the `Stream:` line's kbit/s.
- [ ] HEVC (H.265), with a browser that can play it: the same with `HEVC (H.265)`.
- [ ] VP9: the same with `VP9`.
- [ ] Where frames are lost, once per codec of interest: with the phone's screen on, start
      `vblank_mode=0 es2gears_wayland` in Linux, leave its window visible, and reload the page. About ten seconds later
      the Log gets a `Stream:` line and after it a `Stream stages:` line. Copy both, any later such pair, and what
      gears printed. A pair describes one second only, so reload once or twice more for further samples. The first
      step from `Linux` to `sent` where the number drops clearly is where frames are lost (the README's "If it doesn't
      work" says what each step counts). `Linux` is at most about 60, whatever gears prints, and that difference is not
      a loss. If every step shows the same low number, look at `read … ms per picture`: at 60 pictures a second there
      are 16.7 ms for each. A read time near or above that means that the phone's side holds Linux back; a small one
      means that Linux itself delivers too few.
- [ ] A browser that cannot play the chosen codec (for example HEVC in Firefox): the toolbar opens with "This browser
      cannot play HEVC (H.265). The picture uses H.264.", the picture comes, the Log has `Video codec: this browser
      does not offer HEVC (H.265), using H.264` and then `Video codec: H.264`.
- [ ] If a codec gives no picture or an error: note what the page says and the Log's lines from `Video codec:` on
      (such as `Video encoder for <codec> failed`), also the desktop's size.

## Single checks

- [ ] `adb shell run-as dev.silas.vmdroid ls` is refused ("package not debuggable").
- [ ] The logo (a phone inside a screen) shows on the launcher icon without cut corners, follows the wallpaper colours with themed icons on, is legible as the notification icon in the status bar, and is the browser tab's icon.
- [ ] Creating or opening the disk key shows the fingerprint prompt ("Unlock Linux").
- [ ] Cancelling the prompt keeps the VM off.
- [ ] After enrolling a new fingerprint, starting leads to the recovery screen. On a phone whose face unlock counts as strong, the
      prompt offers the face too, and enrolling a new face has the same effect.
- [ ] After Shut down and a new start, the browser shows nothing of the last run's picture before the new desktop appears.
- [ ] A double tap on Start shows one prompt and the app stays responsive.
- [ ] The guest gets the disk key over vsock (port 7003, only from the phone itself): the first start installs, the next one unlocks. CI uses a serial port in place of vsock.
- [ ] The VM starts with a read-only system disk and a second read-write disk, and Linux sees them as /dev/vda and /dev/vdb in that order (`lsblk -o NAME,RO,SIZE`).
- [ ] Shut down and Force off end the VM at once while it installs.
- [ ] Power off from inside Linux (`sudo poweroff`): within a few seconds the app says "Linux is off" without an error, the
      notification is gone, the address no longer answers, and the Log has "Linux powered off". If the app does not
      notice it, note the last "console: …" line in the Log.
- [ ] Restart from inside Linux (`sudo reboot`), once in the first 60 s after the desktop came up and once later: both times
      the app ends at "Linux is off", the Log has "Linux restarted. …", and Start asks for the fingerprint.
- [ ] To find out why the VM's process does not exit by itself: set Graphics to Software, start, and shut down once. If the
      Log then has "VM stopped: shut down", the process exited by itself, and the GPU device is what keeps it in the other
      modes; "VM stopped: killed" means that the app had to end it here too. Note the `system:` lines at the end, for Software
      and for the usual mode.
- [ ] A crash in the first 60 s after the disk opened does not ask for the fingerprint, a later one does. With Graphics on
      Automatic, after "Try failed GPU modes again": the Log shows several "starting with …" lines after a single prompt. To
      force a crash later, use the debug build ("VM Droid (debug)", with its own setup and Linux; shut down the other
      one first) and run `adb shell run-as dev.silas.vmdroid.debug pkill crosvm` more than a minute after the desktop came up
      (if Android refuses that, wait for a real crash): Linux is off, and Start asks for the fingerprint.
- [ ] Priority for Linux's CPUs: with Linux off, turn on "Give Linux's CPUs priority (experimental)" in Settings (if it is
      greyed out with "Not offered by this Android version.", note that). Start Linux: the Log has an `Android's VM options: …`
      line and `Linux's CPUs: priority asked for`, maybe followed by `… the builder refused (…)`; note them. (`… this Android has no
      priority switch` or `… Android refused
      the priority (…)` are answers too.) If the start fails after "asked for", turn the setting off and report the Log.
      These lines come for each start of the VM. Shut Linux down. After the `system:` lines there is one of
      `Linux's CPUs: Android passed the priority on` (the crosvm arguments in those lines contain `--boost-uclamp`),
      `Linux's CPUs: Android did not pass the priority on` or
      `Linux's CPUs: could not tell whether Android passed the priority on` (the arguments' line was cut). Whether
      Android 17 honours the switch is not known: note which line it is, or that there is none.
- [ ] Screen and speed, part 1, with "Keep the screen on while a browser is connected (experimental)" off: connect a
      browser and run a program in Linux that keeps moving (`vblank_mode=0 es2gears_wayland`). Turn the phone's screen
      off for a minute, on for a minute, and off and on once more. In the Log, compare the frame rates in the `Stream:`
      lines, and those the program prints, around the `Phone screen: off` and `Phone screen: on` lines (each line starts
      with the time since the start). Note both rates, or that there is no difference. Also note what a notification
      that lights the screen does, and whether the Log says `Phone screen: on` for it.
- [ ] Screen and speed, part 2, with the setting on (it can be turned on while Linux runs): with the browser connected and
      VM Droid in front, the screen turns black with the line "Screen kept on. The phone is not locked. Touch to show VM Droid." and does not turn off past the screen time-out; the
      Log says `Screen: kept on (dimmed)`. Run the same program and note the rate. The setting's line reads "Android may run
      Linux faster while the phone's screen is on. The screen is black and at its lowest brightness. The phone does not
      lock meanwhile. Uses more battery.", the running screen "The screen stays on while a browser is connected. The
      phone does not lock meanwhile." On the black screen, try Back
      (swipe and button) and, with a keyboard attached, Enter: the first one only wakes. A volume button (and a headset's button) wakes and also does what it always does at the
      first press. A touch shows the app at normal
      brightness without pressing what was under the finger, and 10 seconds after the last touch it is black again. With
      another app in front the notification says "Open VM Droid to keep the screen on"; back in VM Droid it is black
      again. Disconnect the browser: the screen is normal again, the Log says `Screen: no longer kept on`, and the screen
      turns off as usual. Turn the screen off with the power button while connected: note whether the rate drops.
- [ ] Huge pages: with Linux off, turn on "Use huge pages for Linux's memory (experimental)" (if greyed out, note that).
      Start Linux: the Log has `Linux's memory: huge pages asked for` (or `… this Android has no huge-pages switch`, or
      `… Android refused huge pages (…)`); note it. If the start fails, note
      `Linux's memory: the start failed with huge pages on — turn the setting off if this repeats` and the lines before
      it, turn the setting off (and tap "Try failed GPU modes again" if Graphics is Automatic). After shutting down, note
      which of `Linux's memory: Android passed huge pages on`, `… did not pass huge pages on` or
      `… could not tell whether Android passed huge pages on` it is. Compare the rate with the setting off.
- [ ] The data disk file grows with what Linux stores and shrinks again after deleting files in Linux (discard through crosvm).
- [ ] Optional, informational: a DNS-SD browser on the same Wi-Fi shows the `_https._tcp` service "vm-droid".
- [ ] The web server starts on the phone and a browser on the same network gets the page over HTTPS (Ktor, Netty and the certificate are only tested on a desktop JVM).
- [ ] If the page says "The phone cannot start the video stream.", the app's Log has a line "libwebrtc did not start: …" (or
      "libwebrtc failed: …") with the reason. Linux and the web server keep running.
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
- [ ] Sound plays: a video in Chromium is heard in the browser, in stereo (left and right are not swapped or mixed), without crackling.
- [ ] Picture and sound of that video stay together within about 100 ms, also after ten minutes.
- [ ] While sound plays, the phone shows no microphone indicator, its privacy dashboard lists no microphone use by VM Droid, and
      nothing comes out of the phone's own speaker.
- [ ] After a minute of silence the next sound is heard at once and with its beginning. While silent, `chrome://webrtc-internals` shows no
      audio packets arriving.
- [ ] Mute in the toolbar silences the browser, again brings the sound back, and it stays muted across a reconnect.
- [ ] After opening the page while still logged in, the toolbar says "Sound is off — click to turn it on" where the browser wants a click; any
      click or key on the desktop starts the sound. Try Chrome, Firefox and Safari.
- [ ] USB tethering, with the phone's Wi-Fi still connected: log in on the address of the USB network. The desktop appears, and the app's
      Log has "Network interfaces: …" and "Stream address offered: …" lines with that address. Note the "Stream path: …" line (it
      should name the USB interface, such as `ncm0`, not `wlan0`) and any "Stream is slow: …" line, after a minute of moving
      windows or a video too.
- [ ] The mobile-data address does not answer. With Wi-Fi and mobile data on, find it with `adb shell ip -br addr` (an
      `rmnet…` or `ccmni…` interface) and run `adb shell curl -k -m 5 https://<that address>:8443/`: it fails at once. With the
      Wi-Fi address it prints the page. The same with a VPN's address (`tun0`), if there is one: it must fail.
- [ ] With Wi-Fi, hotspot and USB tethering off and mobile data on, the app says "There is no local network to log in from."
      and lists no address.
- [ ] While a browser is connected, the Log's "Stream address offered: …" lines name only local addresses. For mobile data, a
      VPN and the VM's own network it says "Stream address kept back: <interface>".
- [ ] In a terminal in Linux: `curl -k -m 5 https://<the phone's Wi-Fi address>:8443/`. It must fail at once, and the Log says nothing
      about it. If it prints the page, report the names in the Log's "Network interfaces: …" line and which of them is the VM's, with
      the length of its prefix (such as /24) from `adb shell ip -br addr`, but no addresses. The README ("Networks") and the spec
      ("Where it answers") call this untried: update them with the result. The same with the address of Linux's gateway
      (`ip route`), which must fail too.
- [ ] If the app lists an address in brackets (IPv6), log in on it: `https://[…]:8443`. The app binds only the IPv4 wildcard, so
      if the page does not load, the app must stop listing these addresses or bind IPv6 too.
- [ ] Over Wi-Fi the desktop still appears, with mobile data on too, and also on a Wi-Fi without internet access. Note the Log's
      "Stream path: …" line and any "Stream is slow: …" line each time.
- [ ] With a VPN on the phone (and Wi-Fi on): note whether the page loads and the desktop appears on the Wi-Fi address,
      which addresses the app lists (none of the VPN), and the Log's "Stream address …" and "Stream path: …" lines and any "Stream is slow: …" line. A browser behind another router is
      refused if its address falls into the VPN's range (such as 10.2.0.7 with a VPN of 10.0.0.0/8): that is intended. The README says that this is
      not tried: update it with the result.
- [ ] A short sound right after a silence, such as a notification, plays without a click or a gap in its first moments.
- [ ] Clipboard, in Chrome (allow clipboard access when it asks): copy a text on the computer, click the desktop, paste in Linux:
      it is that text. Also copy on the computer and press Ctrl+V (Cmd+V on macOS) straight after switching to the page.
- [ ] Copy a text in Linux, paste it in a program on the computer. Also copy in Linux while the browser is in another window,
      and before logging in: it arrives when the page gets the focus, or connects.
- [ ] A text of over 100 000 characters, with umlauts and emoji, arrives complete from the computer to Linux and from Linux
      to the computer.
- [ ] Firefox and Safari: Ctrl+V (Cmd+V) pastes the computer's text in Linux, also Ctrl+Shift+V in a terminal. After copying
      in Linux, the toolbar shows the text, and Copy puts it on the computer. No paste popup comes up while typing.
- [ ] Deny clipboard access in Chrome: the toolbar says so, and Ctrl+V and Copy work as in Firefox.
- [ ] Nothing of the desktop's clipboard appears in the phone's own clipboard, and what is copied on the phone does not reach Linux.
- [ ] A text of over 1 MB is not sent: the toolbar opens and says so, and Ctrl+V pastes nothing. In Chrome, copy in Linux while
      the browser is in the background, then copy something else on the computer: back on the page, the computer's newer text wins.
- [ ] Latency: open the toolbar in the browser and note "Phone encode", "Network round trip", "Browser buffer", "Decode" and the
      estimate, once over Wi-Fi and once over USB, with a still desktop and with a video playing in Linux. The app's own statistics
      line shows the encode time too.
- [ ] "Smooth playback" on: "Browser buffer" rises (or stays, on a very even network); off: it falls again. The switch survives a
      reconnect and a reload, and is off in a new tab.
- [ ] The pointer follows the mouse the same or better than before, also in fast circles, and clicks, double clicks and drags land where
      the pointer is. The same with Lock pointer: a movement and its way back end in the same place.
- [ ] Sound still plays, and is not noticeably out of sync with the picture (expect up to about 50 ms), also after ten minutes.
- [ ] Microphone: start `parecord test.wav` in Linux (it records from the default input, "Phone-microphone") and stop it
      with Ctrl+C after a few seconds. While it records, the toolbar says "A program in Linux is listening for a
      microphone"; the browser has not asked for anything. Click Microphone, allow it, record again and play the file with
      `paplay test.wav`: it is the computer's microphone, at the right pitch and speed, without gaps. After the recording
      the hint goes away. Also try a web call in Chromium.
- [ ] The browser shows its recording indicator only while Microphone is on. It goes off with the button, when the connection drops, and
      after the tab was hidden for a minute.
- [ ] While the microphone is on, nothing of it is heard from the phone's speaker, also with the phone's volume turned up, the phone
      shows no microphone indicator, and its privacy dashboard lists no microphone use by VM Droid.
- [ ] The same with a tool, because the app also mutes what it would play, so silence alone proves little: while the microphone is
      on and Linux records, `adb shell dumpsys media.audio_flinger` lists no output track of VM Droid. (Its uid is in
      `adb shell dumpsys package dev.silas.vmdroid`; the tracks are listed by client pid and uid.) If there is one, correct the
      Microphone point of the spec.
- [ ] Sound returns, and the Log shows no growing number of repeated lines: after Linux was shut down and started again several
      times, and after `sudo pkill -STOP -f glassvm_agent` in Linux for a minute, followed by `sudo pkill -CONT -f glassvm_agent`.
      Do the second once with the microphone off and once while it is on and `parecord` runs. (After five lost connections in one
      run of the VM the Log says that further lines of this kind are left out. That is meant to be so.)
- [ ] After the microphone was used, the Log does not say "Android refuses to wait for it". If it does, a Linux that hangs can
      leave one waiting thread per reconnect until the VM ends.
- [ ] Linux's sound still plays while the microphone is on, without crackling, and the picture is no later than without it. In a call
      on loudspeakers the other side hears no echo of itself.
- [ ] Refuse the microphone in the browser: the toolbar says "This browser did not allow the microphone." and the button is off.
      Try Chrome, Firefox and Safari.
- [ ] Each address in the app has the right label: Wi-Fi, USB, Hotspot. (A hotspot on a `wlan` interface says Wi-Fi.)
- [ ] After a reconnect the statistics show no negative or absurd numbers.
