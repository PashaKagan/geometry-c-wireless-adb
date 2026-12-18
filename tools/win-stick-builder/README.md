# Geely Stick Builder (Windows)

A small Windows GUI that **detects a USB drive, formats it FAT32, and writes a boot-hook stick**
that applies the features you tick — so re-applying everything after a factory reset is a few clicks
instead of hand-assembling scripts.

> Formatting **erases** the chosen drive. Device-owner tooling, no warranty — read the repo
> [disclaimer](../../README.md) and [the hook doc](../../docs/02-usb-boot-hook.md) first.

## Download

Grab the packaged zip from the repo's Releases (built by CI; it bundles the author's own
scripts and self-compiled binaries, only third-party APKs are left out):
**https://github.com/PashaKagan/geometry-c-wireless-adb/releases/download/stick-builder/GeelyStickBuilder.zip**

## Run it

1. The author's kit (scripts + self-compiled binaries) is bundled in [`assets/`](assets/); only
   third-party APKs (e.g. `Settings_1.0.apk`) are left out — add those yourself. Toggles whose asset
   is missing stay greyed out. Note `adbd_root` is **build-specific** (see `../../docs/03-rooting.md`).
2. Double-click **`Run-GeelyStickBuilder.cmd`** — it elevates (formatting needs admin) and bypasses
   execution policy for just this script.
3. Pick the USB drive, tick features, **Format + Build Stick**.
4. Safely eject, insert in the **left port** with the car on. It applies everything in **one pass,
   no reboot**. Check `DONE.txt` / `done.log` on the stick afterwards.

Only **removable USB** drives are listed, and the system drive is excluded — but **double-check the
letter and size** in the confirm dialog before you hit yes. Use a small (≤ 32 GB) FAT32 stick.

## Features

| Toggle | What it writes | Asset needed |
|---|---|---|
| Wireless ADB (5555, persistent) | props + starts adbd | — |
| Persistent root (patched adbd + su daemon) | `/system` + install-recovery | your kit binaries + `rootadb.sh` |
| Steering-wheel fix | `/system/bin/steering.sh` + autostart | `steering.sh` (shipped) |
| Settings shortcut app | `pm install` | `Settings_1.0.apk` (you supply) |
| Set animation scale | 3 global settings | — |
| Seat-preset fix | runs `assets/seatfix.sh` | `seatfix.sh` (shipped) |
| Read-only partition backup | `dd` to the stick (can't brick) | — |
| Extra APKs (when ticked) | bundles + `pm install`s every `*.apk` on the stick | your APKs in `assets\` or `assets\apps\` |
| **Revert to stock** | undoes the toolkit (runs alone) | — |

The generated `done.sh` honours the unit's quirks automatically: single pass (the hook runs once per
boot), `echo`-only persistence, the correct `/system` remount, no `printf`, and **no reboot**.

## Revert to stock

Tick **Revert to stock** (alone — it ignores the other ticks) to build a stick that **undoes** what
the toolkit installed: the steering daemon, root (patched `adbd` + `su` + `geelysu`), the Settings /
extra APKs it installed, the animation change, and persistent wireless ADB. It writes `REVERTED.txt`
when done. It can't undo one-way actions (the seat fix) and isn't a factory reset. Full scope and
caveats: **[docs/11-revert-to-stock.md](../../docs/11-revert-to-stock.md)**.

To make revert surgical, the **install** pass wraps its `install-recovery.sh` additions in
`# >>> geely-stick >>>` markers, backs up the stock `install-recovery.sh` to
`/system/etc/geely-stock/`, and records installed package names to `/data/geely-stock/` — revert uses
all three to put things back precisely.

## Notes

- It stashes a backup copy of the trigger folder in `_trigger_backup\` on the stick (the firmware
  deletes the live one after it runs), so you can re-insert later without rebuilding.
- Pure-PowerShell + WinForms — no install, no build step. Works on Windows 10/11.
- The wireless-ADB, root, steering and animation toggles have been run end-to-end on the author's
  unit (2022 Geometry C, build `SWGE13J…`). The seat fix stays off (risky/unverified). As always
  on device-owner tooling, review the generated `done.sh` on the stick before inserting.

> **Security:** the wireless-ADB toggle leaves `adbd` listening on TCP 5555, and with root installed
> it runs as root. Anyone on the same Wi-Fi can then `adb connect` and get a root shell. Keep the car
> on your phone's hotspot or a trusted home network — **never join it to public/untrusted Wi-Fi** with
> this on. To turn it off, build a **Revert to stock** stick, or disable Wireless debugging in the
> unit's Developer options.
