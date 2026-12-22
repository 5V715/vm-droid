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
