# assets/ — the kit the builder installs

The stick builder reads feature files from this folder. The author's own parts — the reference shell
scripts **and the self-compiled binaries** — are committed here, so most toggles work out of the box.
Only **third-party APKs are never committed** (see `.gitignore`); you add those yourself.

A feature's checkbox is **greyed out until its asset is present**.

| Feature | Needs in `assets/` | Shipped? | Notes |
|---|---|---|---|
| Wireless ADB | — | n/a | pure shell |
| Animation scale | — | n/a | pure shell |
| Read-only backup | — | n/a | pure shell |
| Steering-wheel fix (v6: tap/hold) | `steering.sh` | ✅ | tap next/prev/play, hold = seek + assistant; edit if your keycodes differ (`docs/04`) |
| Seat-preset fix | `seatfix.sh` | ✅ | ⚠️ risky/unverified: `pm clear` may wipe ALL user settings; off by default (`docs/07`) |
| Persistent root | `adbd_root`, `geelysu`, `geelysu.allow`, `rootadb.sh` | ✅ | **binaries are built for one specific firmware** (see below). `su` is made from `geelysu`. |
| Settings shortcut | `Settings_1.0.apk` | ❌ | third-party — add it yourself (`docs/09`) |
| Extra APKs | `apps/*.apk` | ❌ | your own APKs |

> ⚠️ **`adbd_root` is build-specific.** It's a 4-byte patch of *one* unit's stock `adbd`
> (build `SWGE13J…`). On a different firmware build the patch offset differs, so this binary won't
> apply — rebuild per `docs/03-rooting.md`. `geelysu` is an arm64/MT6735 binary (portable within the
> same platform). `geelysu.allow` lists the app package names allowed to get `su` — edit for your apps.
>
> Third-party APKs (e.g. `Settings_1.0.apk`) are not hosted here — see
> **[docs/09-recommended-apps.md](../../docs/09-recommended-apps.md)**.

## Building `geelysu` from source

`geelysu.c` is the full source for the `geelysu` binary, so you can build and verify it yourself
instead of trusting the committed blob. It's a plain C program (abstract-socket su daemon); build it
with the Android NDK for arm64 / API 22 (the Geometry C is Android 5.1):

```sh
# NDK r21+; adjust the host triple (linux-x86_64 / darwin-x86_64) for your machine.
"$ANDROID_NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android22-clang" \
    -O2 -s -o geelysu geelysu.c
```

The result is portable within the same arm64/MT6735 platform. `geelysu.allow` lists the app package
names allowed to request `su`; it is read at `/system/etc/geelysu.allow` and resolved via
`/data/system/packages.list`.

> `adbd_root` has no source here — it's a 4-byte patch of your unit's own stock `adbd` (removing the
> privilege drop), so it must be produced from your `/sbin/adbd`, per
> **[docs/03-rooting.md](../../docs/03-rooting.md)**. `rootadb.sh` refuses to apply it unless the live
> `/sbin/adbd` matches the expected build (sha1 prefix `9be1376f550d`).
