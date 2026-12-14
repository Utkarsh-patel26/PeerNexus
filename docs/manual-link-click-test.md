# Clicking a peernexus:// link on a real Windows PC and a Mac

The automated tests check the registry keys on Windows (a real write and delete under a random scheme) and, in the
installers dry run, that the macOS app's `Info.plist` names the scheme. **Nothing has clicked a link in a real browser.**
This page is that check. It takes about 20 minutes per machine. You need one more computer, or the same one, to make the
link (step 1).

## 0. What you need

- The installer for the machine: the `.msi` (Windows) or the `.dmg` (macOS). Take it from the *Installers dry run*
  workflow's artifacts (`installer-windows`, `installer-macos`) on the pull request, or from a release once you have
  tagged one. The installers are **not code-signed**:
  - Windows SmartScreen shows "Windows protected your PC": click *More info*, then *Run anyway*.
  - macOS Gatekeeper says the app cannot be opened: Control-click the app in Applications, choose *Open*, then *Open*.
- A browser (Chrome, Edge, Firefox or Safari) and a page you can put a link in. The simplest page is a file on the same
  machine (step 2).

## 1. Make a real link

On any machine that has PeerNexus (the jar or the CLI is enough):

```
peernexus share some-file.bin
```

It prints a `peernexus://...` link. Keep PeerNexus running on that machine so the file can be fetched. For the clicking
itself an invalid link is also useful: `peernexus://x` should open PeerNexus and say the link is not valid.

## 2. A page with the link

Save this as `link.html` on the machine under test, with your link in place of `PASTE-THE-LINK-HERE`:

```html
<!doctype html>
<a href="peernexus://x">A bad link (should open PeerNexus and say it is not valid)</a>
<p><a href="PASTE-THE-LINK-HERE">A real link (should start a download)</a></p>
```

Open it in the browser (double-click, or drag it into the browser).

## 3. Windows

1. Install the `.msi` (no administrator rights are needed; it installs for this user).
2. **Start PeerNexus once.** It writes the link keys under `HKEY_CURRENT_USER` each time it starts, so a link does not
   work before the first start. Close it again.
3. In PowerShell: `reg query HKCU\Software\Classes\peernexus\shell\open\command /ve`.
   Expect `"...\PeerNexus.exe" get "%1"` (with the path of the installed program).
4. Press Win+R, type `peernexus://x`, press Enter. Expect PeerNexus to open, or a command window to open and print
   that the link is not valid. Either is right.
5. In the browser, click the bad link. The browser asks whether to open PeerNexus (tick *Always allow* if it offers).
   Expect the same result as step 4.
6. **With PeerNexus closed**, click the real link. Expect a download to start: a command window (`peernexus get`) that
   shows "Connected to the sender via ..." and ends with "Download complete: ...".
7. **Start PeerNexus and leave its window open**, then click the real link again. Expect *no second copy*: the existing
   window comes to the front and the download is added to its list.
8. Minimise the window and click once more. Expect it to come back to the front.

## 4. macOS

1. Open the `.dmg`, drag PeerNexus to Applications, and open it once (Control-click, *Open*). Quit it.
2. In Terminal: `plutil -p /Applications/PeerNexus.app/Contents/Info.plist | grep -A6 CFBundleURLTypes`.
   Expect `peernexus` in the list.
3. In Terminal: `open "peernexus://x"`. Expect PeerNexus to open or come to the front and say the link is not valid.
4. In the browser, click the bad link. Safari asks "Open PeerNexus?"; Chrome asks too. Allow it.
5. **With PeerNexus closed**, click the real link. Expect PeerNexus to open and the download to appear in its list.
6. **With PeerNexus open**, click the real link again. Expect no second copy: the same window comes to the front and
   the download is added.
7. If a click does nothing and step 2 listed `peernexus`, register the app with the system and try again:
   `/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -f /Applications/PeerNexus.app`

## 5. What to write down

For each machine, each step above: what happened, and anything on screen that differs from the expectation. In
particular:

| Question | Where to look |
|---|---|
| Did the browser offer to open PeerNexus at all? | the browser's prompt; if it never appeared the scheme is not registered |
| Did a click start a second copy of the program? | Task Manager (Windows), Activity Monitor (macOS): count `PeerNexus` |
| Did the download finish and match? | compare the received file with the original (`certutil -hashfile file SHA256` on Windows, `shasum -a 256 file` on macOS) |
| Anything in the log? | file logging is off by default; run `PeerNexus doctor --report report.zip` right after the failure (the installed program takes the same commands as the jar) and send the zip |

A failure at step 3 (Windows) or step 2 (macOS) means the registration itself is wrong; a failure only at the
browser step means the browser blocked the scheme (check its "always allow" setting); a failure only when the window
is already open means the hand-over to the running copy (`instance.lock` in the state folder, `./state` unless your config names another) did not work.

Send me the table and the log of a failing step and I will fix it.
