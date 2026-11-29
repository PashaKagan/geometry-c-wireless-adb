# 11. Revert to stock (undo the toolkit)

The [Windows stick builder](../tools/win-stick-builder/) has a one-tick **Revert to stock** mode that
undoes the changes this toolkit makes. Use it to return the unit to "as if the stick was never run",
or as a safety net if a tweak misbehaves.

> Device-owner recovery of your own unit. As with everything here, at your own risk.

---

## How to run it

1. Open the stick builder, tick **"Revert to stock (undo everything the toolkit did)"** and nothing
   else. It runs **alone** and ignores the other ticks.
2. Format + Build Stick, eject, insert in the **left port** with the car on. One pass, no reboot.
3. Check `REVERTED.txt` / `done.log` on the stick afterwards. Reboot once to confirm nothing of the
   toolkit comes back.

A manual, terminal-only version of the same steps is in [doc 10, section 12](10-terminal-recipes.md).

---

## What it undoes

- **Steering daemon** — removes `/system/bin/steering.sh`, its autostart line, kills the daemon, and
  clears its runtime files (`steering.scrub`, `steering.off`, `keys.log`).
- **Root** — removes the patched `adbd_root`, `rootadb.sh`, `geelysu`, `su`, `geelysu.allow`, drops
  the live bind-mount over `/sbin/adbd` (so stock `adbd` is back immediately), and removes the
  autostart lines. Kill switch file `rootadb.disable` is cleared too.
- **Installed apps** — uninstalls exactly the packages the stick installed (the Settings shortcut and
  any extra APKs), using a list the installer recorded. Also removes the `/system/app/CarSettingApp`
  copy if the Settings shortcut was installed that way.
- **Animations** — reset to stock (1.0).
- **Persistent wireless ADB** — turned back off (`persist.adb.tcp.port` cleared, `adb_enabled` off,
  adbd restarted). After a reboot you reconnect over USB or re-enable it in Developer Options.

## What it can NOT undo

- **One-way actions.** The seat fix is a `pm clear`; the data it wiped is already gone.
- **Changes the toolkit didn't make.** It only touches its own files, lines and recorded packages. If
  you edited `/system` by hand, or installed APKs outside the stick, clean those up yourself.
- It is **not** a guarantee of byte-for-byte stock, and **not** a replacement for a factory reset or
  for restoring the [partition backup](05-partitions-and-backup.md) — those remain the ultimate
  "pure stock" routes.

---

## What makes revert reliable (install-time hygiene)

So revert can be surgical rather than guesswork, the **install** pass now does two things up front:

- **Marker-wrapped autostart.** Every line the toolkit adds to `install-recovery.sh` sits inside a
  `# >>> geely-stick >>>` … `# <<< geely-stick <<<` block, so revert removes exactly that block.
- **Stock backup.** Before editing, the installer copies the original `install-recovery.sh` to
  `/system/etc/geely-stock/install-recovery.sh.orig`, and revert restores that file verbatim when it
  exists.
- **Package record.** APKs the stick installs are recorded to `/data/geely-stock/installed-pkgs`
  (by diffing the package list around the installs), so revert uninstalls precisely those.

Sticks built before this change can still be reverted: without a stock backup, revert falls back to
stripping any `install-recovery.sh` lines that reference `rootadb.sh`, `geelysu` or `steering.sh`
(which also catches hand-added lines), and without a package record it leaves user-installed APKs for
you to uninstall from the app list.
