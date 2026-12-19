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
- **App management** — list / launch / uninstall apps (including system apps), **enable / disable
  user apps** (reversible `pm disable-user`, offered for user apps only so a system component can't be
  disabled into a brick; disabled apps are marked in the list), **install APK(s)**.
- **App backup / restore (APK + data)** — keep a full, restorable backup of an app before trying a
  different version, and roll it back if you don't like the new one. See the section below.
- **Quick tweaks** — fast (light) animations, **seat-preset fix**, **ADB-persistence test**.
- **Diagnostics** — capture a crash log, pull the newest Open Headunit logs, take a screenshot;
  screen **recording** is done by pulling `screencap` frames and encoding them on the phone (the
  unit's hardware screen-record is unusable).
- **Log card** — copy all / save / clear, with timestamps. Files the app saves go to the phone's
  `Download/GeelyRemote/<type>/`.
- **Progress indicator** — a spinner with live text shows during long operations (installs, backup,
  restore, and the backup transfers). The Wi-Fi pull/push report a **percentage** (files are counted
  first), so it never looks idle.

> Steering-wheel buttons are handled by the native system daemon (see [doc 4](04-wheel-buttons.md)),
> not by this app. The app's role there is just the terminal you use to install or tweak that daemon.

## App backup / restore (APK + data)

Tap **Back up / restore app**, then choose **Back up / restore an installed app** or **Restore from a
.zip on this phone**.

**Each backup is written to three places:**

1. **`/data/GeelyBackups/<pkg>/<timestamp>/` on the unit** — the APK(s) plus a `cp -a` copy of
   `/data/data`. This is the **restore source**: it's on the real `/data` (ext4), which keeps owners,
   permissions and symlinks, so no archiver is needed. (busybox `cp -a` is used; this unit's busybox
   has no `tar`, and toolbox's `cp -a` mangles file modes.)
2. **`/sdcard/Download/GeelyBackups/<pkg>/<timestamp>/` on the unit** — a browsable copy in the unit's
   Download folder. A `.nomedia` file is dropped alongside so app-data images don't flood the gallery.
3. **`Download/GeelyRemote/appbackups/<pkg>/<pkg>-<timestamp>.zip` on the phone** — the whole backup
   as one `.zip`, pulled over Wi-Fi, so you have an off-unit copy you can keep or share.

Actions for an installed app:
- **Back up now** — force-stops the app (so its databases are consistent), copies the APK(s) and all
  of `/data/data/<pkg>` (settings in `shared_prefs`, `databases`, `files`; minus `lib`/caches), **plus
  the app's external data** at `/sdcard/Android/data/<pkg>` (minus its cache). So a restore brings the
  app back as it was. Then writes all three copies above.
- **Restore from backup** — reinstalls the backed-up APK (falling back to an uninstall + clean install
  if a differently-signed build is in the way), wipes the live data (keeps the freshly installed
  `lib`), copies the backup back, and `chown`s everything to the app's new UID. Reads copy (1).
- **Delete backups** — removes an app's backups from the unit (both `/data` and the Download copy).
  The `.zip` copies already on the phone are left alone.

**Restore from a phone `.zip`** — pick one of the `.zip` files from this phone; the app unzips it,
pushes it back to the unit, and runs the same restore. The package is read from the zip's
`manifest.txt`. This is how you recover after the on-unit copies are gone (e.g., a factory reset).

Why this is simple and reliable on this unit: Android 5.1 grants app permissions **at install time**,
so a reinstall restores them automatically (nothing to re-grant), and **SELinux is disabled**, so
there are no security contexts to rebuild after writing `/data/data`.

Caveats:
- Restoring your own backup is the safe path (same version, same signature). Restoring **newer** data
  onto an **older** app build can crash that app; the app warns, but your test-and-roll-back flow is
  the safe direction.
- Apps that store logins via the system **AccountManager** or hardware **keystore** keys (uncommon
  for car/media apps) may need a re-login, since those live outside `/data/data`.
- Copies (1) and (2) sit on the data partition, so a **factory reset wipes them**; the phone `.zip`
  (3) survives, and restore-from-phone brings it back.
- Restoring from a phone `.zip` loses the exact file modes (a zip + push can't carry them), but the
  app owns its data after the `chown`, so this works for virtually all apps. The on-unit copy (1) is
  the perms-perfect one.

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
