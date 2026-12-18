# Roadmap

## Shipped: the point-and-click USB-stick builder (Windows)

The checklist builder described here is **done** and lives in
[`tools/win-stick-builder/`](tools/win-stick-builder/) (packaged to the `stick-builder` release by CI).
It's a small WinForms app: pick a drive, tick features, it formats FAT32, writes the `b832…` trigger
folder + a composed `done.sh`, and copies in the binaries/APKs the chosen features need. One pass
applies everything, no reboot.

Implemented toggles: wireless ADB, persistent root (patched `adbd` + `geelysu`), Settings shortcut,
steering-wheel fix, animation scale, seat fix (off by default, risky/unverified), read-only partition
backup, extra-APK bundling, and a **Revert to stock** mode that undoes the toolkit's own changes
(see [`docs/11-revert-to-stock.md`](docs/11-revert-to-stock.md)).

## Still open / ideas

- **Verify-after-apply:** `done.sh` already writes `done.log` / `INSTALLED.txt` to the stick; a future
  version of the app could read those back and show a pass/fail summary.
- **"Disable ADB until next boot" button** in Geely Remote, so persistent root-ADB can be parked
  without a full revert (see the security note in the stick-builder README).
- **SHA1 pre-flight in the app:** `rootadb.sh` now refuses to bind a mismatched `adbd_root`; the GUI
  could surface the expected/stock hash before you build a root stick.
- **Cross-platform builder:** the generator logic would port to a small cross-platform tool.
- **Binaries:** currently bundled in the release; could instead be fetched from releases on demand.

Contributions/ideas welcome via issues — though note the repo's **no-support** policy.
