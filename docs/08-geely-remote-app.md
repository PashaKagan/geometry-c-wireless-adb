# 8. Geely Remote — Android phone app

A companion **Android phone app** that controls this head unit over **wireless ADB**, with no laptop
and (now) using the unit's root. It speaks ADB directly from the phone via a vendored, patched
**dadb** (pure-JVM ADB) tuned for this unit's old Android-5 `adbd`, so you don't need Termux or a PC.

- **Source:** in this repo under [`android/geely-remote/`](../android/geely-remote/) (contributed to
  keep the Geometry C tooling in one place).
- **APK (stable):** built by this repo's CI and published to Releases —
  `https://github.com/PashaKagan/geometry-c-wireless-adb/releases/download/latest/geely-remote.apk`
  (sideload with `adb install -r geely-remote.apk`).

## Feature set

- **Connect** to `ip[:port]` with auto-reconnect + retry, and **Scan** to find the head unit on the
  network.
- **Root Terminal** — paste a command, run it **as root** on the unit, and **Copy** the output
  (handy for remote diagnostics). Plus a one-tap **Get report**.
- **App management** — list / launch / uninstall apps (including system apps), **install APK(s)**.
- **App backup / restore (APK + data)** — keep a full, restorable backup of an app before trying a
  different version, and roll it back if you don't like the new one. See the section below.
- **Quick tweaks** — fast (light) animations, **seat-preset fix**, **ADB-persistence test**.
- **Diagnostics** — capture a crash log, pull the newest Open Headunit logs, take a screenshot;
  screen **recording** is done by pulling `screencap` frames and encoding them on the phone (the
  unit's hardware screen-record is unusable).
- **Log card** — copy all / save / clear, with timestamps. Files the app saves go to the phone's
  `Download/GeelyRemote/<type>/`.

> Steering-wheel buttons are handled by the native system daemon (see [doc 4](04-wheel-buttons.md)),
> not by this app. The app's role there is just the terminal you use to install or tweak that daemon.

## App backup / restore (APK + data)

Tap **Back up / restore app**, pick an app, then choose an action. Backups live **on the unit** at
`/data/GeelyBackups/<pkg>/<timestamp>/` and hold the APK(s) plus a `cp -a` copy of the app's
`/data/data`. This makes the usual "try a build, roll back if I don't like it" loop a couple of taps.

- **Back up now** — force-stops the app (so its databases are consistent), copies the APK(s), and
  `cp -a`s `/data/data/<pkg>` (then prunes `lib`, `cache`, `code_cache`). It's stored on the real
  `/data` (ext4), which keeps owners, permissions and symlinks, so no archiver is needed. (busybox
  `cp -a` is used; this unit's busybox has no `tar`, and toolbox's `cp -a` mangles file modes.)
- **Restore from backup** — reinstalls the backed-up APK (falling back to an uninstall + clean
  install if a differently-signed build is in the way), wipes the live data (keeps the freshly
  installed `lib`), copies the backup back, and `chown`s everything to the app's new UID.
- **Delete backups** — removes all backups of that app from the unit.

Why this is simple and reliable on this unit: Android 5.1 grants app permissions **at install time**,
so a reinstall restores them automatically (nothing to re-grant), and **SELinux is disabled**, so
there are no security contexts to rebuild after writing `/data/data`.

Caveats:
- Restoring your own backup is the safe path (same version, same signature). Restoring **newer** data
  onto an **older** app build can crash that app; the app warns, but your test-and-roll-back flow is
  the safe direction.
- Apps that store logins via the system **AccountManager** or hardware **keystore** keys (uncommon
  for car/media apps) may need a re-login, since those live outside `/data/data`.
- Backups sit on the data partition, so a **factory reset wipes them** (same partition as internal
  storage). For the short-lived "try a version" loop that's fine; copy a backup folder off with the
  Terminal's pull if you want it off-unit.

The same thing from a shell is in [doc 10](10-terminal-recipes.md).

## Why a custom app (and not just `adb`)

The unit runs **Android 5.1** with an old `adbd` that breaks stock ADB libraries. The app vendors
**dadb** with fixes for exactly these quirks (ADB flow-control OKAY-wait after each write, legacy
`shell:` fallback, empty-features banner, old-API-safe calls). See the repo for details. The net
effect: reliable push/install/pull and a root shell straight from the phone.

## Relationship to this repo

This repo is the **knowledge hub** (how the unit works, rooting, tweaks, the USB stick builder).
The phone app is the **day-to-day remote** once root + wireless ADB are in place — at which point the
USB stick is only needed again after a factory reset.
