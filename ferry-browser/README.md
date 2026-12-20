# Ferry Browser

A phone web browser where downloads wait in a queue and save one at a time.

- `app/` is the Android app (package `com.ferry.browser`).
- `pc/` is **Ferry Dock**, the PC program. Run it on a PC on the same Wi-Fi, then in Ferry go to
  Settings > Send downloads to PC and type the pairing code it shows. Downloads you send to
  "My PC" are saved into the PC's Downloads folder (change it on the page Ferry Dock opens at
  http://localhost:8737), one file at a time, with resume and up to 3 tries.

Ferry Dock listens on TCP 8737 (queue) and UDP 8738 (so phones can find it). On Windows, allow
it through the firewall on private networks when asked.

Builds: `.github/workflows/ferry-browser.yml` makes the APK and FerryDock.exe / -mac / -linux and
publishes them as `ferrybrowser-v1.N` (main) or `ferrybrowser-preview` (other branches).
