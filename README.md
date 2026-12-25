# VM Droid

A Linux desktop in a virtual machine on your Android phone, used from a web browser nearby. The phone
runs the VM and serves its desktop as a web page. The browser is the screen, keyboard, mouse,
speaker and, if you switch it on, microphone. What Linux stores is encrypted on the phone.

- **Linux:** Debian 13 (ARM64) with labwc, Chromium, Firefox, a terminal, a file manager and an app
  store (GNOME Software with Debian's packages and Flathub).
- **Picture:** from the phone's hardware encoder, sent with WebRTC, up to 60 frames per second: H.264 by
  default; AV1, HEVC or VP9 can be selected in the [settings](#settings) where the phone has a hardware encoder and
  the browser can play them — untried so far. The desktop takes the size of the browser window.
- **Sound:** what Linux plays is heard in the browser. The browser's microphone can be passed to
  Linux.
- **Clipboard:** text, in both directions between the browser's computer and Linux.
- **Storage:** an encrypted disk that opens with your fingerprint or another strong biometric, or with a
  recovery key.
- **No root.** It needs a few ADB commands once.

It is built on [glass-vm](https://github.com/5V715/glass-vm), which shows the same kind of VM on an
external display.

> **Status:** early. On one Pixel 9a with Android 17, an early build installed Linux, unlocked it
> with the fingerprint, logged a browser in, and showed a desktop that took keyboard, mouse and window
> resizing. Much of what came after is not proven on a phone yet, see [Limits](#limits).

## Requirements

- Android 16 or newer on an ARM64 phone that supports the Android Virtualization Framework with
  non-protected VMs (for example Pixels).
- A fingerprint or another strong biometric set up on the phone. Android decides what is strong; on some
  phones it is the face too. This text says "fingerprint" for all of them.
- About 7 GB of free storage for the install: the image zip (about 0.8 GB), the unpacked image (about
  2 GB), and about 3.7 GB that must still be free when Linux is installed. You can delete the zip
  after the import. Linux can grow to 16 GiB, or to another size that you choose before the install.
- A computer with ADB, once, for the setup.
- A computer or tablet with a web browser that has WebRTC and H.264, on the same network as the
  phone: the same Wi-Fi, the phone's hotspot, or USB tethering.

## Install

1. Download `vm-droid-apk` from the latest successful *App* run and `vm-droid-guest` from the latest
   successful *Guest image* run under **Actions** on GitHub. Unpack each download once, which gives
   `vm-droid.apk` and `vm-droid-guest.zip`. Check the APK's certificate, see *The signing key* below. Keep the
   second file zipped. The app says when the image is too old for it.
   A run with `glass-vm-…` downloads built glass-vm, not this app. Until milestone 1 is merged into
   `main`, take the runs of the `milestone-1` branch.
   GitHub deletes the APK after 7 days and the image after 5. To build them again, open the workflow
   under **Actions**, click **Run workflow** and pick the branch: `milestone-1` until it is merged,
   `main` afterwards.
2. On the phone, turn on **USB debugging** in Android's developer options and allow your computer.
   Then install the app: `adb install vm-droid.apk`
3. Allow it to run custom VMs:

   ```sh
   adb shell pm grant dev.silas.vmdroid android.permission.MANAGE_VIRTUAL_MACHINE
   adb shell pm grant dev.silas.vmdroid android.permission.USE_CUSTOM_VIRTUAL_MACHINE
   adb shell settings put global hidden_api_blacklist_exemptions Landroid/system/virtualmachine/VirtualMachineCustomImageConfig,Landroid/system/virtualmachine/VirtualMachineConfig,Landroid/system/virtualmachine/VirtualizationService,Landroid/system/virtualizationservice/
   adb shell am force-stop dev.silas.vmdroid
   ```

   The third command lets **every** app on the phone use these internal virtualization interfaces.
   Apps still need the two permissions above to run a VM. It replaces an exemption list that another
   app may have set. Undo it with `adb shell settings delete global hidden_api_blacklist_exemptions`.
4. Copy `vm-droid-guest.zip` to the phone.

While something is missing, the app lists it, with the command to run.

**The signing key:** `vm-droid.apk` is signed with a private key that is not in this repository. Builds from
forks are not signed with it. To check an APK, run `apksigner verify --print-certs vm-droid.apk` (`apksigner`
is in the Android SDK's build tools). It must show this SHA-256 digest of the certificate, there in lower case
and without colons:

```
F7:EC:AF:5B:65:9B:91:67:B1:F2:09:32:4E:95:44:B7:5A:43:3A:C3:E7:5F:72:CB:26:10:2A:30:EB:78:95:D2
```

**If you have an earlier build, from a file called `app-debug.apk`:** the first build with the new key does not
install over it. Copy everything you need out of Linux first, because uninstalling erases Linux and
its disk. Then run `adb uninstall dev.silas.vmdroid`, install `vm-droid.apk`, and give the two `pm grant`
permissions of step 3 again. The hidden-API exemption (the third command) is still in place. Later builds
install as updates.

## First start

1. Open VM Droid, tap **Import image** and choose `vm-droid-guest.zip`.
2. Look through **Settings** if you like. The disk size can only be chosen before the install.
3. Tap **Start**. Android asks once about notifications. Then **Unlock Linux** asks for the
   fingerprint.
4. The app shows the **recovery key**: 32 letters and digits. Store it in a password manager or write
   it down. It is shown only this once. Then tap **I saved it**. **Copy** puts it on the phone's clipboard,
   where the app removes it when you leave this screen, and after a minute. If another app is in front then, it
   is removed when you come back.
5. Linux is installed onto the encrypted disk. This takes a minute or two.

Later starts need only the fingerprint. Trying GPU modes may make the first starts slower, see
[Settings](#settings).

## Use it from a browser

While Linux runs, the app shows:

- under **Open in a browser on the same network**, one line for each address, such as
  `https://<phone's IP>:8443`, with what it is (Wi-Fi, Hotspot, USB, …). One network can have several,
  for example Wi-Fi with public IPv6;
- a **login code** of six digits.

Then, on the computer:

1. Open the address. Type `https://` and the port too.
2. The browser warns about the certificate, because the phone made it itself. Before you accept it,
   compare fingerprints: in the app tap **Details** to see the **Certificate fingerprint (SHA-256)**,
   and open the certificate details in the browser. They must be the same. If they differ, do not go
   on. The browser asks once for each address.
3. Type the code and click **Log in**. The desktop fills the window.

A code is valid for 60 seconds and for one login. Three wrong tries replace it. Ten wrong tries in a
row block all logins until you tap **Allow logins** on the phone.

There is one session at a time: a new login ends the previous one. A session ends with **Log out** in
the page, with **Disconnect** or **Shut down** on the phone, or after 30 minutes without a
connection. Closing the tab does not end it at once. The app shows who is connected.

The VM keeps running when the browser disconnects, and the page reconnects by itself while its
session is valid.

In Linux: right-click the desktop for the menu, Super+Space for all apps, Super+Enter for a terminal.
The user is `glass`, with `sudo` and no password. The name comes from glass-vm.

Shut Linux down with **Shut down** in the app or its notification, or from inside Linux. A restart from
inside Linux also ends the VM: tap **Start** and confirm on the phone to start it again.

## Toolbar

A small handle at the top edge of the page opens it. Some buttons are left out where the browser
cannot do what they are for.

| | |
| --- | --- |
| **Full screen** | In Chromium browsers, keys such as Esc and Alt+Tab then reach Linux. |
| **Lock pointer** | Relative mouse movement, for programs that need it. Esc leaves it. |
| **Esc, Tab, Super, Alt+Tab, Ctrl+Alt+Del** | Keys that the browser or your computer may keep for itself. |
| **Keyboard** | Opens the on-screen keyboard of a touch device. |
| **Mute** | Silences Linux's sound in this browser. |
| **Microphone** | Off until you click it. See below. |
| **Smooth playback** | Lets the browser buffer the picture, for a bad network: smoother, but later. Kept until the tab is closed. |
| **Log out** | Ends the session. |

- **Touch:** one finger moves the pointer and taps, two fingers scroll, a long press is a right click.
- **Sound:** some browsers wait for a click first. The toolbar then says *Sound is off — click to turn
  it on*.
- **Statistics:** the open toolbar shows size, frame rate, dropped frames, bit rate, the delay of each
  stage (phone encode, network round trip, browser buffer, decode) and an estimated delay from phone to
  screen. Next to the size stands the video codec in use, as the browser names it. The estimate leaves out Linux's own drawing, the copy of the picture, how the phone paces
  its packets, your screen, and the way of your input to Linux.

### Microphone

The **Microphone** button passes the microphone of the browser's computer to programs in Linux. The
browser asks for your permission. The page never asks because Linux wants it: when a program listens
while the button is off, the open toolbar only says so. The microphone goes off with the button, when
the connection ends, or after the tab was hidden for 60 seconds. The phone's own microphone is not
used, and the app has no permission to record.

### Clipboard

Text only, up to 1 MiB.

- **Where the browser gives pages access to the clipboard** (Chromium browsers, after you allow it):
  what you copy in Linux arrives on your computer, and your computer's clipboard goes to Linux when
  you come back to the page or paste. A first paste while the browser is still asking for permission
  can paste the older text.
- **Elsewhere** (Firefox, Safari): paste with Ctrl+V (Cmd+V on a Mac) or the browser's paste. The
  toolbar shows the last text copied in Linux, with a **Copy** button. Such a browser cannot tell the
  page whether your computer's clipboard is new. So Ctrl+V pastes your computer's text whenever it
  differs from the text the page last sent to Linux or copied to your computer, even if you copied
  something newer inside Linux. Use Linux's own paste then, such as a program's menu.
- An image on your computer's clipboard reads as empty; pictures are not transferred.
- On a Mac, Cmd+V also ends with a tap of Control in Linux. This is not tested on a real desktop.

## Networks

- The browser and the phone must reach each other directly. VM Droid contacts no STUN or TURN server
  and has no relay. Some public and guest Wi-Fi networks do not let their devices talk to each other.
- Wi-Fi, the phone's hotspot and USB tethering can be used at the same time. Each has its own address.
  A hotspot can show as Wi-Fi.
- **Only local networks are served:** Wi-Fi, hotspot, Wi-Fi Direct, Ethernet, USB and Bluetooth. The app
  recognises them by the names of the phone's network interfaces, lists only their addresses, and offers
  only those for the stream. The port itself is open on every interface, but a connection to the phone's
  address on mobile data, on a VPN or on the VM's own network is closed before anything is read from it.
  So is a connection to a local address, such as the phone's Wi-Fi address, if it comes from the VM's own
  network, a VPN's or mobile data's. That is to keep programs in Linux from the login page; it is not tried on a
  phone yet. If such a network uses the same addresses as the Wi-Fi, the app cannot tell them apart and answers.
  It also answers a caller from a network that the phone is not in itself, for example behind a router or
  further away in a VPN, but not if the caller's address falls into the range of the phone's VPN or mobile data.
  Whoever is on a local network with the phone gets the login page, and still needs the
  code.
- **VPN on the phone:** you cannot log in over it. Whether the stream works over Wi-Fi while a VPN is on is
  not tried. The [phone checklist](docs/phone-checklist.md) has the check.
- The phone also announces the server with mDNS as the service `vm-droid` (`_https._tcp`). That does
  not give it a host name: type the IP address that the app shows.

## Settings

Change them while Linux is off. Only *Keep the screen on* and *Video codec* can also be changed while Linux runs.

- **Graphics:** *Automatic* tries the GPU modes in turn and remembers which ones fail, until Android
  is updated or you import an image. **Try failed GPU modes again** forgets them too. You can also
  pick *VirGL*, *gfxstream* or *Software*. The app shows which renderer is really in use, and says so
  when there is no GPU acceleration. Software rendering works without the GPU but is slow, and its
  last fallback has no network.
  On the tested Pixel 9a, the mode *GPU for apps* works (programs use the GPU, the CPU draws the
  desktop). It is not in the list: *Automatic* finds it. The modes *VirGL* and *GPU for everything*
  crashed there, and the *gfxstream* choice tries *GPU for everything* first, each time. Only *Automatic*
  remembers a mode that failed; the other choices do not. Other phones may differ.
- **Memory:** 2, 3 (default), 4 or 6 GiB.
- **Give Linux's CPUs priority (experimental):** off by default. Asks Android to run the VM's CPUs at full speed,
  which uses more battery. It is meant against the time Linux loses while an idle virtual CPU waits to get its
  core back. Android's published sources (AOSP) do not pass the switch on for this kind of VM, so the app also sets
  it in the raw configuration that it hands to Android. **It is not proven on a phone:** whether Android 17 honours
  it is unknown. It may lack the switch (then it is greyed out), refuse it, drop it, or take it and change nothing.
  For each start of the VM, the Log says what was asked, and after that VM has ended one of
  `Android passed the priority on`, `Android did not pass the priority on` or
  `could not tell whether Android passed the priority on` (the line that would show it was cut). To see what it does, compare the Log's
  `Stream:` lines and the frame rate in Linux with it off and on.
- **Keep the screen on while a browser is connected (experimental):** off by default. While it is on, a browser is
  connected and VM Droid is in front, the screen does not turn off. The setting's line in the app says: "Android may
  run Linux faster while the phone's screen is on. The screen is black and at its lowest brightness. The phone does
  not lock meanwhile. Uses more battery." The black screen reads "Screen kept on. The phone is not locked. Touch to
  show VM Droid.", and the running screen "The screen stays on while a browser is connected. The phone does not lock
  meanwhile." So **anyone who picks the phone up can use it**. A touch or a key press shows the app again at normal
  brightness, until 10 seconds after the last one; the one that wakes it does nothing else, also if it is Back. Volume, media and headset keys are the exception: they wake the screen and also act as usual. When another app is in front, the notification says
  "Open VM Droid to keep the screen on". The idea is that Android slows the VM while the screen is off. **It is not
  proven on a phone** that the screen changes how fast Linux runs. The Log's `Phone screen: on` / `Phone screen: off`
  lines, which come with the setting off too, are there to find out.
- **Use huge pages for Linux's memory (experimental):** off by default. Asks Android to back the VM's memory with
  large pages, through the builder's switch and the raw configuration, whichever Android has (greyed out if it has
  neither). It may make Linux faster, and the VM may fail to start with it: then turn it off. **It is not proven on a
  phone** that Android honours it or that it changes anything. For each start the Log says what was asked, and after
  that VM has ended, if Android's system log had crosvm's arguments, whether crosvm got `--hugepages`. With
  Graphics on *Automatic*, a start that dies early with it on also marks its GPU mode as broken: after turning the
  setting off, tap **Try failed GPU modes again**.
- **Video codec:** H.264 (default), AV1, HEVC (H.265) or VP9. "Applies when a browser connects next." Only codecs
  for which the phone has a hardware encoder that the app's video library can use can be chosen; the others are
  greyed out with "No hardware encoder on this phone." No software encoder is ever used. If the browser does not
  offer the chosen codec (or only in a profile that the phone does not send), the picture is H.264: the toolbar says
  "This browser cannot play <codec>. The picture uses H.264.", and the Log `Video codec: this browser does not offer
  <codec>, using H.264`. If it offers no H.264 either, there is no picture and the page says why. If the codec's
  hardware encoder fails, there is an error and no other codec is tried. The Log has `Video codec:` and
  `Video encoder:` for each connection. The bit rate limits are the same for all four.
- **Keyboard layout:** German, English (US), English (UK), Swiss or Austrian. Linux applies it.
- **Largest picture:** 1920 × 1200 (default), 2560 × 1440 or 3840 × 2160.
- **Disk size:** 8, 16 (default), 32 or 64 GiB, before the install only. Only what is used takes space.
  The disk grows as Linux stores more, and nothing reserves the space: if the phone's storage fills up, Linux
  gets write errors and may lose what it was writing. Keep some space free on the phone.
- **Shared folder:** off by default. A folder of the phone that you choose is `~/Android` in Linux.
  **Files in it are outside the encrypted disk.** Screenshots (Print key or the menu) go to its
  `Screenshots/`, or to `~/Pictures/Screenshots` without a shared folder.
- **Reinstall Linux:** erases everything in Linux, after you type `erase`.

**The image is trusted like the APK:** its first program gets the disk key at every start, and the app
does not check who made it. Import only images from this repository's builds or your own. After an import,
**Log** shows the zip's SHA-256, until the next start. Compare it with `sha256sum vm-droid-guest.zip` of the file
that you downloaded.

To update Linux's image, shut down and use **Replace image**. Your files and installed programs stay.
The next start copies VM Droid's own parts from the new image onto your disk. Debian's packages are
updated with `apt` inside Linux. An older image over a newer install starts its older kernel, for which
the installed system may have no modules, so some devices may not work. The Log then says that the image is
older: import the newer one again.

## Recovery

The fingerprint key stops working when you add any new fingerprint or other strong biometric to the phone.
Then, and when none can be used at all, **Start** asks for the recovery key. Type it on the phone. Spaces,
dashes and upper or lower case do not matter. Unlocking with the recovery key has not been tried on a phone
yet.

- With a fingerprint set up, one prompt stores a new key, and later starts need only the fingerprint.
- Without one, the recovery key opens Linux for that start only.

**If both the fingerprint key and the recovery key are lost, everything in Linux is lost.** The same
happens if you uninstall the app or clear its data. There is no backup: Android's backup and its
transfer to a new phone leave this app's data out.

## What protects what

- **Encryption** (LUKS2, AES-XTS, inside Linux): protects Linux's disk while the VM is off, for
  example on a stolen or copied phone. The disk key is stored only wrapped by a hardware-backed
  Android Keystore key that needs the fingerprint or another strong biometric for every use. The recovery key
  opens the disk without it, so keep it safe. It does **not** protect a running VM against a rooted or
  compromised phone: this is not a protected VM, so Android's system can see its memory, and with it
  the disk key. Which parts of the disk are unused is visible. The shared folder is not encrypted.
- **Fingerprint:** needed to start the VM, except with the recovery key. It does not protect a VM that
  already runs.
- **One-time code:** keeps out others on the network who cannot see the phone's screen. Anyone who
  sees a current code can use it to log in, which ends your session. It does not protect against what
  is under *Known limit* below.
- **Certificate fingerprint:** comparing it shows whether the browser talks to your phone or to
  someone in between. It helps only if you compare it.
- **In transit:** HTTPS for the page and the connection setup, DTLS for the stream and input
  (SRTP for picture and sound).
- **Not covered:** a rooted or compromised phone while the VM runs; key loggers or screen capture on
  the computer whose browser is used. Someone at that computer can use your open session. Log out
  when you leave it. What you copied from Linux stays on its clipboard.

**Known limit:** with a self-signed certificate, an attacker who controls the network and whose
certificate warning is accepted could relay the code and take over the session. The phone's "who is
connected" line and the fingerprint comparison are the defence for now.

**The app's build:**

- `vm-droid.apk` is not debuggable. So `adb shell run-as` does not reach the app's files, and no debugger can
  attach to it.
- It is signed with a private key. So an update that someone else built does not install over it.
- The app excludes its data from Android's backup and from the transfer to a new phone. So `adb backup` does
  not get its files.

This does **not** protect an unlocked phone with USB debugging on and an
authorised computer: that computer can still install other apps, read the screen, and so see the login code.
Turn USB debugging off after the setup if you do not need it.

You also trust the build. Whoever has the signing key, or can change this repository's code or builds, can make
an update that gets the disk key the next time you confirm your fingerprint. In the App workflow, the libraries,
build plugins and GitHub actions that the build uses never see the key, but they can still change what goes into
the APK before it is signed. A local `assembleRelease` with the signing variables does give Gradle and its plugins
the key, see [Development](#development). The workflow's job that signs runs only two actions of GitHub's own and
the Android SDK tools on GitHub's machine. Install only APKs that you built or got from this repository's builds.

## Limits

- Same network only.
- One VM, one browser at a time.
- No x86 programs. No controllers. No file upload or download in the page (use the shared folder).
- Linux has no hardware video decoding, so video in Linux uses the CPU.
- The mouse pointer is drawn by Linux, so it trails your hand by the delay of the stream. Drawing it in
  the browser would need a patched compositor library.
- The server holds at most 64 connections in total. One device on the network could use them all
  up and keep **new** connections out. So could a program in Linux, if the app does not recognise where it
  calls from, see [Networks](#networks). Existing ones are not affected.
- The app relies on Android internals, so a system update can break it.
- **Video codecs:** only H.264 has been seen to work, on the Pixel 9a. AV1, HEVC and VP9 have not been tried on any
  phone: which of them a phone offers, whether its encoder accepts the desktop's size, and how text looks are
  unknown. Browsers differ in what they can decode, and for some codecs (HEVC above all) it depends on the
  computer's hardware.
- Battery use and heat are not measured.

**Seen on a phone** (Pixel 9a, Android 17, with the signed, non-debuggable build of commit 6b47c33 and image 28,
on Wi-Fi, with *GPU for apps*):

- that build starts and runs the VM;
- sound;
- the clipboard;
- the microphone: recorded in Linux and played back, with nothing audible from the phone's speaker;
- a shutdown from the app and a power-off from inside Linux are noticed;
- Android accepts the audio link's bounded writer: the Log had no "refuses to wait" line after
  the microphone was used;
- only the Wi-Fi address is offered for the stream.

**Not proven on a phone yet:**

- unlocking with the recovery key;
- what happens after a new fingerprint is added;
- **Reinstall Linux**;
- updating the image with your data kept;
- the shared folder;
- the phone's hotspot;
- logging in on an IPv6 address that the app lists;
- that the phone's mobile data address really does not answer;
- anything with a VPN on the phone;
- that programs in Linux do not reach the login page, for example with `curl`;
- the stream over Wi-Fi without internet access while mobile data is on;
- Wi-Fi and USB tethering at the same time;
- the picture over USB tethering, after a fix for it;
- that the phone opens no audio output for the microphone (`adb shell dumpsys media.audio_flinger` lists no output
  track);
- that sound and microphone recover when Linux hangs for a while;
- restarting from inside Linux;
- real encode times.

## Known issues

- **Android may not notice that Linux has powered off.** Seen on the Pixel 9a: Linux reached "Power down", but
  the VM's process did not exit, and the app waited 30 seconds before it turned the VM off. Now the app
  takes the kernel's last line on the console ("reboot: Power down", "Restarting system" or "System halted")
  as the end, gives the process 2 seconds to exit and then ends it. By then Linux has written everything
  to its disk. On the Pixel 9a, a power-off from inside Linux is noticed now. Any program in Linux can print such
  a line too; the only effect is that this VM ends. A Linux that hangs before that line still gets 30 seconds.
  Why the process does not exit is not known.

## If it doesn't work

Open **Log** and tap **Copy log**. Its first line names the app's version, commit and build type. It has the
phone's model and Android build, Linux's boot and console output, the VM monitor's messages from Android, the
certificate fingerprint, and the names of the phone's network interfaces. While Linux runs it says how warm
the phone is ("Phone temperature: …"), and while a browser is connected which way the stream takes ("Stream path: …", "Stream
path keeps changing") and how it is doing ("Stream: …", "Stream changed: …", "Stream is slow: …", "Stream recovered: …").
Of addresses, these lines contain only private ones of the local network, the phone's and the browser's.

After each "Stream: …" and "Stream changed: …" line comes one that says how many frames a second got how far, in
the last second: `Stream stages: Linux <a>, picked up <b>, to the encoder <c>, encoded <d>, sent <e> fps`, then
`encode <n> ms per frame`, `encoder asked for <n> fps` and
`read <mean> ms per picture (longest <max> ms: waiting <w> ms, copying <c> ms)`. Read it from left to right: where a number first drops
clearly, frames are lost. A difference of a frame or two says nothing, as the counts are not taken at quite the
same moment.

If every stage shows the same low number, nothing is lost after Linux's memory, so look at `read … ms per
picture`. At 60 pictures a second there are 16.7 ms for each. A read time near or above that means that the phone's
side holds Linux back; a small read time means that Linux itself delivers too few. One long hold can hide in a small
mean, so look at the longest too.

- **Linux:** new pictures that Linux put into the memory it shares with the app. That is not what a program says it
  draws: the app asks Linux for a desktop of 60 Hz, so it is at most about 60, and a program can draw more often
  than that. Linux also waits for the app to finish reading a picture before it writes over it, so a slow read in
  the app can lower this number too.
- **picked up:** those that the app copied out of that memory.
- **to the encoder:** frames handed to the video library. A picture that stands still is handed over again about
  once a second, so here this can be more than what was picked up.
- **encoded** and **sent:** the video library's own counts. **sent** is the frame rate of the "Stream: …" line.
- **encode … ms per frame:** how long a frame took from going into the encoder to coming out, on average.
- **encoder asked for:** the frame rate that the video library last told the encoder, with its bit rate. It is not
  a count, and not by itself a limit.
- **read … ms per picture:** how long the app held a picture, from marking it as being read to releasing it: the
  average, and the longest one split into waiting (mostly for a free buffer to copy into) and copying. It is left
  out if no picture was read.

What cannot be known is left out.

Every line starts with a time: the minutes and seconds since the run's first line (`02:07`, and `125:07` after two
hours), or the time of day (`14:32:01`) for a line that is not part of a run, such as an image import. This text
quotes lines without it. While the VM runs, the Log also says whether the phone's screen is on (`Phone screen: on`,
`Phone screen: off`; the always-on display counts as off), and when the app keeps it on (`Screen: kept on (dimmed)`,
`Screen: no longer kept on`).

Read it before you paste it somewhere. It has the addresses of the phone's local networks, and **on
Wi-Fi with public IPv6 that includes a public address**. Addresses of mobile data and VPN interfaces
are kept out. Console output can contain whatever programs in Linux print. The app does not write the
login code, keys, session tokens or clipboard text into it. The same lines also go to Android's system
log.

## Later

Not part of this milestone: a relay, so that phones' VMs are reachable over the internet, and WebUSB.

## Development

Needs JDK 17, the Android SDK and NDK, and Node 22.

- `app/`: the Android app. `./gradlew testDebugUnitTest lintDebug assembleDebug` builds the page too.
  - The debug build is for development only. It is debuggable, and its signing key is in this repository. It
    installs next to the real app as "VM Droid (debug)", package `dev.silas.vmdroid.debug`, with its own
    Linux and its own permissions. Its setup list shows the commands with that name.
  - `./gradlew assembleRelease` makes the build to install. It needs a signing key, from three environment
    variables: `VMDROID_KEYSTORE` (path of the keystore file), `VMDROID_KEYSTORE_PASSWORD` (for the keystore
    and the key) and `VMDROID_KEY_ALIAS`. Without them it fails. An APK signed with your own key does not
    install over one from this repository's builds. Gradle and all its plugins run with the key then. For a
    signed build on your own computer, prefer the unsigned build below and sign it with `apksigner`.
  - `./gradlew assembleRelease -PvmdroidUnsigned=true` makes the same build without a signature,
    `app-release-unsigned.apk`, and does not read the three variables. Android does not install it. The
    App workflow uses it, so that Gradle and its plugins never run with the key.
  - The App workflow has two jobs. `build` tests, lints and makes the unsigned APK (`vm-droid-unsigned`), without
    any secret. `sign` signs and checks it on another machine and uploads `vm-droid-apk`. It takes the key from
    the repository secrets `SIGNING_KEYSTORE_BASE64`, `SIGNING_KEYSTORE_PASSWORD` and `SIGNING_KEY_ALIAS`.
    Without them it signs nothing, and there is no APK to install.
- `web/`: the page. `npm --prefix web ci && npm --prefix web test && npm --prefix web run build`
- `guest/`: the Linux image.
  - `python3 -m unittest -v` in `guest/agent`.
  - `sudo guest/build.sh`, then `sudo chown -R "$USER" guest/out`, then
    `python3 guest/disk_test.py` and `python3 guest/boot_test.py` (ARM64 Debian or Ubuntu;
    [the workflow](.github/workflows/guest.yml) lists the packages).
- There are no R8 keep rules for libwebrtc. Add them before turning on code shrinking.
- [Design](docs/superpowers/specs/2026-12-22-vm-droid-design.md),
  [plan of milestone 1](docs/superpowers/plans/2026-12-22-vm-droid-milestone-1.md),
  [phone checklist](docs/phone-checklist.md)

The app and the guest started as a copy of [glass-vm](https://github.com/5V715/glass-vm). The
shared-memory display is based on the research and protocol design of
[scion-avf](https://github.com/dylanneve1/scion-avf) (MIT-0).
