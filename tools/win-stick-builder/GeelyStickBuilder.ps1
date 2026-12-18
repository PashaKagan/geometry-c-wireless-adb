<#
  Geely Geometry C — USB Stick Builder (Windows)
  Detects a USB drive, formats it FAT32, and writes a boot-hook stick that applies
  the features you tick. Pure-shell features are self-contained; features needing
  binaries read them from the .\assets folder next to this script and auto-disable
  if the asset is missing.

  Run via Run-GeelyStickBuilder.cmd (self-elevates; formatting needs admin).
  No warranty. Formatting ERASES the chosen drive. See the repo docs.
#>

$ErrorActionPreference = 'Stop'

# Load WinForms up front; if this fails we can't show a dialog, so fall back to console.
try {
    Add-Type -AssemblyName System.Windows.Forms
    Add-Type -AssemblyName System.Drawing
    [System.Windows.Forms.Application]::EnableVisualStyles()
} catch {
    Write-Host "Failed to load Windows Forms: $($_.Exception.Message)"
    Read-Host 'Press Enter to close'
    exit 1
}

# ---- paths --------------------------------------------------------------
$ScriptDir = if ($PSScriptRoot) { $PSScriptRoot } else { Split-Path -Parent $MyInvocation.MyCommand.Path }
if (-not $ScriptDir) { $ScriptDir = (Get-Location).Path }
$AssetsDir = Join-Path $ScriptDir 'assets'

# exact names the firmware hook looks for
$TrigDir   = 'b832bc61472727635baffcf25dd28e9f239273e2'
$TrigInner = 'd4ad0e797c738a44a9dd1b9231d201e8374dfda2.sh'

function Test-Admin {
    $id = [Security.Principal.WindowsIdentity]::GetCurrent()
    (New-Object Security.Principal.WindowsPrincipal($id)).IsInRole(
        [Security.Principal.WindowsBuiltInRole]::Administrator)
}

# ---- feature catalogue --------------------------------------------------
$Features = @(
    [pscustomobject]@{ Key='wadb';   Label='Enable wireless ADB (TCP 5555, persistent)';          Help='Starts adbd on 5555, port persists across cold boot.'; Assets=@() }
    [pscustomobject]@{ Key='root';   Label='Install persistent root (patched adbd + su daemon)';   Help='Root over wireless ADB and su for allow-listed apps. No boot flash. (su is made from geelysu.)'; Assets=@('adbd_root','geelysu','geelysu.allow','rootadb.sh') }
    [pscustomobject]@{ Key='wheel';  Label='Steering-wheel buttons (tap: next/prev/play, hold: seek + assistant)'; Help='Installs the log-tailing daemon to /system/bin and autostarts it. Tap = next/prev/play-pause; hold fwd/back = continuous fast-forward/rewind (apps that honour media seek, e.g. VLC/Netflix in AA); hold play = phone voice assistant (Gemini) in AA.'; Assets=@('steering.sh') }
    [pscustomobject]@{ Key='setapp'; Label='Install Settings shortcut app';                        Help='Adds an icon that opens the full Android Settings.'; Assets=@('Settings_1.0.apk') }
    [pscustomobject]@{ Key='anim';   Label='Set UI animation scale';                               Help='Lighter/snappier UI. Choose the scale on the right.'; Assets=@() }
    [pscustomobject]@{ Key='seat';   Label='Seat-preset fix (clears vehicle-settings + reboots) - RISKY, UNVERIFIED';   Help='pm clear com.neusoft.optimus.wheeljack.setting, then reboot. May fix a corrupted seat preset - but a community report says it can wipe ALL your user settings, and it is UNVERIFIED. Leave off unless the seat preset is already broken.'; Assets=@('seatfix.sh') }
    [pscustomobject]@{ Key='backup'; Label='Read-only partition backup to the stick';              Help='dd of the critical small partitions (never touches resources). Cannot brick.'; Assets=@() }
    [pscustomobject]@{ Key='apps';   Label='Bundle extra APKs (from assets\apps\) onto the stick';  Help='When ticked: bundles every *.apk from assets\ and assets\apps\ onto the stick, and at boot installs every *.apk found on the stick (assets\apps, a top-level apps\, assets\, or the stick root), so dropping APKs onto a built stick works too. Unticked = no APKs bundled or installed (so backup-only sticks stay clean). Settings_1.0.apk is handled by its own toggle. Results in INSTALLED.txt + done.log.'; Assets=@() }
    [pscustomobject]@{ Key='revert'; Label='Revert to stock (undo everything the toolkit did)';     Help='Runs ALONE, ignoring the ticks above. Removes the steering daemon, root (patched adbd + su + geelysu), the Settings/extra APKs this toolkit installed, resets animations, and turns persistent wireless ADB back off. Cannot undo one-way actions like the seat fix; not a substitute for a factory reset or the partition backup.'; Assets=@() }
)

function Test-Asset([string]$name) { Test-Path (Join-Path $AssetsDir $name) }
function Test-FeatureReady($f) {
    if ($f.Key -eq 'apps') {
        $d = Join-Path $AssetsDir 'apps'
        if (-not (Test-Path $d)) { return $false }
        return (@(Get-ChildItem -Path $d -Filter *.apk -File -ErrorAction SilentlyContinue).Count -gt 0)
    }
    foreach ($a in $f.Assets) { if (-not (Test-Asset $a)) { return $false } }
    return $true
}

# ---- USB drive detection (safe: USB bus only, never the system drive) ---
function Get-UsbDrives {
    $sys = ($env:SystemDrive).TrimEnd(':')
    try { $disks = @(Get-Disk -ErrorAction Stop | Where-Object { $_.BusType -eq 'USB' }) }
    catch { return @() }
    $out = foreach ($disk in $disks) {
        $parts = @(Get-Partition -DiskNumber $disk.Number -ErrorAction SilentlyContinue | Where-Object { $_.DriveLetter })
        foreach ($p in $parts) {
            $dl = [string]$p.DriveLetter
            if ($dl -and ($dl.ToUpper() -ne $sys.ToUpper())) {
                $vol = $null
                try { $vol = Get-Volume -DriveLetter $dl -ErrorAction Stop } catch {}
                $label = if ($vol -and $vol.FileSystemLabel) { $vol.FileSystemLabel } else { '(no label)' }
                [pscustomobject]@{
                    Letter = "$dl`:"
                    Label  = $label
                    SizeGB = [math]::Round($disk.Size / 1GB, 1)
                    Disk   = $disk.Number
                }
            }
        }
    }
    @($out)
}

# ---- shell (done.sh) generation (LF, no BOM) ----------------------------
function Build-DoneSh([hashtable]$sel, [string]$animVal) {
    $nl = "`n"
    $sb = New-Object System.Text.StringBuilder
    $add = { param($s) [void]$sb.Append($s); [void]$sb.Append($nl) }

    & $add '#!/system/bin/sh'
    & $add '# Generated by Geely Stick Builder. Runs as root via the USB boot hook.'
    & $add 'USB=/mnt/media_rw/udisk1'
    & $add 'BB=/system/bin/busybox'
    & $add 'SYS=/dev/block/platform/mtk-msdc.0/by-name/system'
    & $add 'IR=/system/bin/install-recovery.sh'
    & $add 'log(){ echo "$($BB date 2>/dev/null): $*" >> "$USB/done.log" 2>/dev/null; }'
    & $add 'sys_rw(){ mount -o rw,remount -t ext4 $SYS /system 2>>"$USB/done.log"; }'
    & $add 'sys_ro(){ mount -o ro,remount -t ext4 $SYS /system 2>>"$USB/done.log"; sync; }'
    & $add 'log "=== stick build start ==="'
    & $add 'log "id: $(id)"'

    if ($sel['root'] -or $sel['wheel']) {
        & $add '# ---------- /system installs ----------'
        & $add 'sys_rw'
        # back up the stock install-recovery.sh once, so a later "revert to stock" can restore it
        & $add 'mkdir -p /system/etc/geely-stock 2>/dev/null'
        & $add '[ -f /system/etc/geely-stock/install-recovery.sh.orig ] || { [ -f "$IR" ] && cp "$IR" /system/etc/geely-stock/install-recovery.sh.orig; }'
        if ($sel['root']) {
            & $add 'cp "$USB/assets/adbd_root"     /system/bin/adbd_root     && chmod 755 /system/bin/adbd_root'
            & $add 'cp "$USB/assets/rootadb.sh"    /system/bin/rootadb.sh    && chmod 755 /system/bin/rootadb.sh'
            & $add 'cp "$USB/assets/geelysu"       /system/xbin/geelysu      && chmod 755 /system/xbin/geelysu'
            & $add 'cp "$USB/assets/geelysu"       /system/xbin/su           && chmod 755 /system/xbin/su'
            & $add 'cp "$USB/assets/geelysu.allow" /system/etc/geelysu.allow && chmod 644 /system/etc/geelysu.allow'
            & $add 'log "root files installed"'
        }
        if ($sel['wheel']) {
            & $add 'cp "$USB/assets/steering.sh" /system/bin/steering.sh && chmod 755 /system/bin/steering.sh'
            & $add 'log "steering installed"'
        }
        # autostart lines go in a single marker-wrapped block so revert can remove them surgically.
        # Rebuild the block each run: strip any old geely-stick block, then append a fresh one.
        & $add '[ -f "$IR" ] && $BB awk ''BEGIN{s=0} /# >>> geely-stick >>>/{s=1} s==0{print} /# <<< geely-stick <<</{s=0}'' "$IR" > "$IR.tmp" 2>/dev/null && cat "$IR.tmp" > "$IR"; rm -f "$IR.tmp"'
        & $add '[ -f "$IR" ] || echo "#!/system/bin/sh" > "$IR"'
        & $add 'echo "# >>> geely-stick >>>" >> "$IR"'
        if ($sel['root']) {
            & $add 'echo "/system/bin/sh /system/bin/rootadb.sh &" >> "$IR"'
            & $add 'echo "/system/xbin/geelysu --daemon &" >> "$IR"'
        }
        if ($sel['wheel']) {
            & $add 'echo "/system/bin/steering.sh &" >> "$IR"'
        }
        & $add 'echo "# <<< geely-stick <<<" >> "$IR"'
        & $add 'chmod 755 "$IR"'
        & $add 'sys_ro'
    }

    # Record the installed package list before any install, so "revert to stock" can
    # uninstall exactly what this stick added. Only when something actually installs.
    if ($sel['setapp'] -or $sel['apps']) {
        & $add '# ---------- record installed packages (so revert can uninstall exactly these) ----------'
        & $add 'mkdir -p /data/geely-stock 2>/dev/null'
        & $add 'pm list packages 2>/dev/null | sort > /data/geely-stock/_before'
    }

    if ($sel['setapp']) {
        & $add '# ---------- Settings shortcut app ----------'
        & $add 'pm install -r "$USB/assets/Settings_1.0.apk" >>"$USB/done.log" 2>&1 || { sys_rw; mkdir -p /system/app/CarSettingApp; cp "$USB/assets/Settings_1.0.apk" /system/app/CarSettingApp/CarSettingApp.apk; chmod 644 /system/app/CarSettingApp/CarSettingApp.apk; sys_ro; }'
        & $add 'log "settings app installed"'
    }

    if ($sel['apps']) {
        # Extra APKs (only when the toggle is on): scan the stick at boot and install
        # EVERY *.apk found, so dropping APKs onto a finished stick works too. Looks in
        # assets/apps, a top-level apps/, assets/, and the stick root; de-dupes by name;
        # skips Settings_1.0.apk (the setapp toggle owns it); stages to /data/local/tmp
        # (pm install off FAT32 is flaky); logs each result and writes INSTALLED.txt.
        & $add '# ---------- extra APKs (install every *.apk physically on the stick) ----------'
        & $add 'APKTMP=/data/local/tmp/geely_apk; mkdir -p "$APKTMP" 2>/dev/null; : > "$APKTMP/.seen"'
        & $add 'AF=0; AOK=0; AFAIL=0'
        & $add 'for d in "$USB/assets/apps" "$USB/apps" "$USB/assets" "$USB"; do'
        & $add '  for a in "$d"/*.apk; do'
        & $add '    [ -f "$a" ] || continue'
        & $add '    b=${a##*/}'
        & $add '    [ "$b" = "Settings_1.0.apk" ] && continue'
        & $add '    $BB grep -qxF "$b" "$APKTMP/.seen" 2>/dev/null && continue'
        & $add '    echo "$b" >> "$APKTMP/.seen"'
        & $add '    AF=$((AF+1))'
        & $add '    cp "$a" "$APKTMP/$b" 2>>"$USB/done.log"'
        & $add '    R=$(pm install -r -d "$APKTMP/$b" 2>&1); echo "pm install $b: $R" >> "$USB/done.log"'
        & $add '    case "$R" in *Success*) AOK=$((AOK+1)); log "installed $b" ;; *) AFAIL=$((AFAIL+1)); log "FAILED $b: $R" ;; esac'
        & $add '    rm -f "$APKTMP/$b" 2>/dev/null'
        & $add '  done'
        & $add 'done'
        & $add 'rm -rf "$APKTMP" 2>/dev/null'
        & $add 'echo "APKs: found=$AF installed=$AOK failed=$AFAIL" > "$USB/INSTALLED.txt"; sync'
        & $add 'log "APKs: found=$AF installed=$AOK failed=$AFAIL"'
    }

    if ($sel['setapp'] -or $sel['apps']) {
        & $add 'pm list packages 2>/dev/null | sort > /data/geely-stock/_after'
        & $add '$BB grep -vxF -f /data/geely-stock/_before /data/geely-stock/_after >> /data/geely-stock/installed-pkgs 2>/dev/null'
        & $add 'rm -f /data/geely-stock/_before /data/geely-stock/_after'
        & $add 'log "recorded newly installed packages for revert"'
    }

    if ($sel['root'])  { & $add '/system/xbin/geelysu --daemon' }
    if ($sel['wheel']) { & $add '( /system/bin/sh /system/bin/steering.sh now >/dev/null 2>&1 & )' }

    if ($sel['wadb']) {
        & $add '# ---------- wireless ADB ----------'
        & $add 'settings put global adb_enabled 1 2>/dev/null'
        & $add 'setprop persist.adb.tcp.port 5555'
        & $add 'setprop service.adb.tcp.port 5555'
        & $add 'stop adbd 2>/dev/null; start adbd 2>/dev/null'
        & $add 'setprop ctl.restart adbd 2>/dev/null'
        & $add 'log "wireless adb on"'
    }

    if ($sel['anim']) {
        & $add '# ---------- animation scale ----------'
        & $add ('settings put global window_animation_scale '     + $animVal)
        & $add ('settings put global transition_animation_scale ' + $animVal)
        & $add ('settings put global animator_duration_scale '    + $animVal)
        & $add 'log "animation scale set"'
    }

    if ($sel['seat']) {
        & $add '# ---------- seat-preset fix ----------'
        & $add 'sh "$USB/assets/seatfix.sh" >>"$USB/done.log" 2>&1 && log "seatfix ran"'
    }

    if ($sel['backup']) {
        & $add '# ---------- read-only partition backup ----------'
        & $add 'OUT="$USB/backup_$($BB date +%Y%m%d_%H%M%S)"; $BB mkdir -p "$OUT"'
        & $add 'BY=/dev/block/platform/mtk-msdc.0/by-name'
        & $add 'for p in lk boot recovery logo para expdb frp nvram nvdata proinfo protect1 protect2 seccfg oemkeystore keystore tee1 tee2 metadata; do'
        & $add '  [ -e "$BY/$p" ] && $BB dd if="$BY/$p" of="$OUT/$p.img" bs=1048576 count=64 2>>"$OUT/backup.log" && $BB md5sum "$OUT/$p.img" >> "$OUT/manifest.md5"; $BB sync'
        & $add 'done'
        & $add '$BB dd if=/dev/block/mmcblk0boot0 of="$OUT/preloader0.img" bs=1048576 count=8 2>>"$OUT/backup.log"; $BB sync'
        & $add 'log "backup done -> $OUT"'
    }

    # root ADB last: it restarts adbd (so it must come after wireless-ADB enable)
    if ($sel['root']) { & $add '/system/bin/sh /system/bin/rootadb.sh now' }

    & $add '# ---------- finish ----------'
    & $add 'sync'
    & $add ('rm -rf "$USB/' + $TrigDir + '"')
    & $add 'echo OK > "$USB/DONE.txt"; sync'
    & $add 'log "=== stick build end ==="'
    if ($sel['seat']) { & $add 'log "seat fix applied - rebooting to apply"; sync; reboot' }
    else { & $add 'am start -n com.android.settings/.Settings >/dev/null 2>&1' }

    return $sb.ToString()
}

# ---- revert-to-stock (done.sh) ------------------------------------------
function Build-RevertSh {
    $nl = "`n"
    $sb = New-Object System.Text.StringBuilder
    $add = { param($s) [void]$sb.Append($s); [void]$sb.Append($nl) }

    & $add '#!/system/bin/sh'
    & $add '# Generated by Geely Stick Builder - REVERT TO STOCK. Runs as root via the USB boot hook.'
    & $add '# Undoes the toolkit''s own changes. Cannot undo one-way actions (seat fix); not a factory reset.'
    & $add 'USB=/mnt/media_rw/udisk1'
    & $add 'BB=/system/bin/busybox'
    & $add 'SYS=/dev/block/platform/mtk-msdc.0/by-name/system'
    & $add 'IR=/system/bin/install-recovery.sh'
    & $add 'log(){ echo "$($BB date 2>/dev/null): $*" >> "$USB/done.log" 2>/dev/null; }'
    & $add 'sys_rw(){ mount -o rw,remount -t ext4 $SYS /system 2>>"$USB/done.log"; }'
    & $add 'sys_ro(){ mount -o ro,remount -t ext4 $SYS /system 2>>"$USB/done.log"; sync; }'
    & $add 'log "=== REVERT start ==="'
    & $add 'log "id: $(id)"'

    & $add '# stop our running daemons'
    & $add 'for n in steering rootadb geelysu; do for p in $($BB ps 2>/dev/null | $BB grep "$n" | $BB grep -v grep | $BB awk ''{print $1}''); do kill $p 2>/dev/null; done; done'
    & $add '# undo the live root bind-mount (reverts to stock adbd; stop adbd first so the umount is not EBUSY)'
    & $add 'stop adbd 2>/dev/null; sleep 1; umount /sbin/adbd 2>/dev/null; $BB umount /sbin/adbd 2>/dev/null; start adbd 2>/dev/null'

    & $add '# uninstall exactly the packages this toolkit installed (recorded at install time)'
    & $add 'if [ -f /data/geely-stock/installed-pkgs ]; then while IFS= read -r pk; do pk=${pk#package:}; [ -n "$pk" ] && pm uninstall "$pk" >/dev/null 2>&1 && log "uninstalled $pk"; done < /data/geely-stock/installed-pkgs; fi'

    & $add 'sys_rw'
    & $add '# restore the stock install-recovery.sh if we backed it up; else strip our lines'
    & $add 'if [ -f /system/etc/geely-stock/install-recovery.sh.orig ]; then cp /system/etc/geely-stock/install-recovery.sh.orig "$IR" && chmod 755 "$IR" && log "restored stock install-recovery.sh"; elif [ -f "$IR" ]; then $BB awk ''BEGIN{s=0} /# >>> geely-stick >>>/{s=1} s==0{print} /# <<< geely-stick <<</{s=0}'' "$IR" > "$IR.tmp"; $BB grep -v -E ''rootadb\.sh|geelysu|steering\.sh'' "$IR.tmp" > "$IR"; rm -f "$IR.tmp"; chmod 755 "$IR"; log "stripped geely-stick lines from install-recovery.sh"; fi'
    & $add '# remove the files the toolkit added to /system'
    & $add 'rm -f /system/bin/steering.sh /system/bin/adbd_root /system/bin/rootadb.sh /system/xbin/geelysu /system/xbin/su /system/etc/geelysu.allow'
    & $add 'rm -rf /system/app/CarSettingApp /system/etc/geely-stock'
    & $add 'log "removed toolkit files from /system"'
    & $add 'sys_ro'

    & $add '# reset animations to stock (1.0)'
    & $add 'for s in window_animation_scale transition_animation_scale animator_duration_scale; do settings put global $s 1.0 2>/dev/null; done'

    & $add '# turn persistent wireless ADB back off (stock = USB only)'
    & $add 'setprop persist.adb.tcp.port "" 2>/dev/null; setprop service.adb.tcp.port "" 2>/dev/null'
    & $add 'rm -f /data/property/persist.adb.tcp.port 2>/dev/null'
    & $add 'settings put global adb_enabled 0 2>/dev/null'
    & $add 'stop adbd 2>/dev/null; start adbd 2>/dev/null'

    & $add '# clean runtime artifacts'
    & $add 'rm -f /data/local/tmp/steering.scrub /data/local/tmp/steering.off /data/local/tmp/keys.log /data/local/tmp/rootadb.disable'
    & $add 'rm -rf /data/geely-stock'

    & $add '# ---------- finish ----------'
    & $add 'sync'
    & $add ('rm -rf "$USB/' + $TrigDir + '"')
    & $add 'echo OK > "$USB/REVERTED.txt"; sync'
    & $add 'log "=== REVERT end ==="'

    return $sb.ToString()
}

function Build-InnerSh {
    @(
        '#!/system/bin/sh'
        'chmod +x /mnt/media_rw/udisk1/done.sh'
        'SCRIPT_PATH="/mnt/media_rw/udisk1/done.sh"'
        '. "$SCRIPT_PATH"'
    ) -join "`n"
}

function Write-Lf([string]$path, [string]$text) {
    $enc = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($path, ($text -replace "`r`n", "`n"), $enc)
}

function Invoke-Build($drive, [hashtable]$sel, [string]$animVal, $logBox) {
    $say = { param($m) $logBox.AppendText($m + "`r`n"); $logBox.SelectionStart = $logBox.Text.Length; $logBox.ScrollToCaret() }
    $root = ($drive.Letter + '\')
    & $say "Target: $($drive.Letter)  $($drive.Label)  ~$($drive.SizeGB) GB"

    & $say "Formatting $($drive.Letter) as FAT32 (label GEELY)..."
    Format-Volume -DriveLetter ($drive.Letter.TrimEnd(':')) -FileSystem FAT32 -NewFileSystemLabel 'GEELY' -Force -Confirm:$false | Out-Null
    Start-Sleep -Milliseconds 800

    $td = Join-Path $root $TrigDir
    New-Item -ItemType Directory -Force -Path $td | Out-Null
    Write-Lf (Join-Path $td $TrigInner) (Build-InnerSh)
    & $say "Wrote trigger folder + inner launcher"

    if ($sel['revert']) {
        Write-Lf (Join-Path $root 'done.sh') (Build-RevertSh)
        & $say "Wrote done.sh (REVERT TO STOCK)"
    } else {
        Write-Lf (Join-Path $root 'done.sh') (Build-DoneSh $sel $animVal)
        & $say "Wrote done.sh"
    }

    # Revert needs no assets. For a normal build, stage an assets folder with each
    # ticked feature's named assets, and (only if the Extra-APKs toggle is on) every
    # *.apk from the source assets\ and assets\apps\. done.sh installs what ends up here.
    if (-not $sel['revert']) {
        $dstA = Join-Path $root 'assets'
        New-Item -ItemType Directory -Force -Path $dstA | Out-Null
        foreach ($f in $Features) {
            if (-not $sel[$f.Key]) { continue }
            foreach ($a in $f.Assets) {
                $srcAsset = Join-Path $AssetsDir $a
                if (Test-Path $srcAsset) { Copy-Item $srcAsset (Join-Path $dstA $a) -Force; & $say "Copied asset: $a" }
            }
        }
        # Bundle APKs only when the Extra-APKs toggle is on, so a backup-only or
        # wADB-only stick never carries (or installs) stray APKs from assets\.
        # Settings_1.0.apk is excluded here; its own toggle copies it when ticked.
        if ($sel['apps']) {
            Get-ChildItem -Path $AssetsDir -Filter *.apk -File -ErrorAction SilentlyContinue |
                Where-Object { $_.Name -ne 'Settings_1.0.apk' } | ForEach-Object {
                    Copy-Item $_.FullName (Join-Path $dstA $_.Name) -Force; & $say "Bundled APK: $($_.Name)"
                }
            $srcApps = Join-Path $AssetsDir 'apps'
            if (Test-Path $srcApps) {
                $dstApps = Join-Path $dstA 'apps'
                New-Item -ItemType Directory -Force -Path $dstApps | Out-Null
                Get-ChildItem -Path $srcApps -Filter *.apk -File -ErrorAction SilentlyContinue | ForEach-Object {
                    Copy-Item $_.FullName (Join-Path $dstApps $_.Name) -Force; & $say "Bundled APK: apps\$($_.Name)"
                }
            }
        }
    }

    $bk = Join-Path $root '_trigger_backup'
    New-Item -ItemType Directory -Force -Path $bk | Out-Null
    Copy-Item $td (Join-Path $bk $TrigDir) -Recurse -Force

    & $say ""
    & $say "DONE. Safely eject, insert in the LEFT port with the car on."
    & $say "Applies everything in one pass (no reboot). Check DONE.txt / INSTALLED.txt / done.log on the stick after."
}

# =========================================================================
#  GUI — wrapped so any startup error is shown instead of flashing closed.
# =========================================================================
try {
    $form = New-Object System.Windows.Forms.Form
    $form.Text = 'Geely Stick Builder'
    $form.Size = New-Object System.Drawing.Size(620, 640)
    $form.StartPosition = 'CenterScreen'
    $form.Font = New-Object System.Drawing.Font('Segoe UI', 9)

    $lblDrive = New-Object System.Windows.Forms.Label
    $lblDrive.Text = 'USB drive (removable only):'
    $lblDrive.Location = New-Object System.Drawing.Point(15, 15); $lblDrive.AutoSize = $true
    $form.Controls.Add($lblDrive)

    $cmbDrive = New-Object System.Windows.Forms.ComboBox
    $cmbDrive.Location = New-Object System.Drawing.Point(15, 38); $cmbDrive.Size = New-Object System.Drawing.Size(460, 24)
    $cmbDrive.DropDownStyle = 'DropDownList'
    $form.Controls.Add($cmbDrive)

    $btnRefresh = New-Object System.Windows.Forms.Button
    $btnRefresh.Text = 'Refresh'; $btnRefresh.Location = New-Object System.Drawing.Point(485, 37); $btnRefresh.Size = New-Object System.Drawing.Size(100, 26)
    $form.Controls.Add($btnRefresh)

    $grp = New-Object System.Windows.Forms.GroupBox
    $grp.Text = 'Features'; $grp.Location = New-Object System.Drawing.Point(15, 75); $grp.Size = New-Object System.Drawing.Size(570, 300)
    $form.Controls.Add($grp)

    $checks = @{}
    $y = 26
    foreach ($f in $Features) {
        $cb = New-Object System.Windows.Forms.CheckBox
        $cb.Location = New-Object System.Drawing.Point(15, $y); $cb.Size = New-Object System.Drawing.Size(520, 22); $cb.Tag = $f.Key
        $ready = Test-FeatureReady $f
        $suffix = ''; if (-not $ready) { $suffix = '   -- asset missing' }
        $cb.Text = $f.Label + $suffix
        $cb.Enabled = $ready
        $tipText = $f.Help; if ($f.Assets.Count) { $tipText = $tipText + "  [needs: " + ($f.Assets -join ', ') + "]" }
        $tt = New-Object System.Windows.Forms.ToolTip
        $tt.SetToolTip($cb, $tipText)
        $grp.Controls.Add($cb)
        $checks[$f.Key] = $cb
        $y += 28
    }

    $cmbAnim = New-Object System.Windows.Forms.ComboBox
    $cmbAnim.Location = New-Object System.Drawing.Point(300, ($checks['anim'].Top - 2)); $cmbAnim.Size = New-Object System.Drawing.Size(150, 24)
    $cmbAnim.DropDownStyle = 'DropDownList'
    [void]$cmbAnim.Items.AddRange(@('Off (0)', 'Smooth (0.5)', 'Normal (1.0)'))
    $cmbAnim.SelectedIndex = 1
    $cmbAnim.Enabled = $false
    $grp.Controls.Add($cmbAnim)
    $checks['anim'].Add_CheckedChanged({ $cmbAnim.Enabled = $checks['anim'].Checked })

    $lblAssets = New-Object System.Windows.Forms.Label
    $lblAssets.Location = New-Object System.Drawing.Point(15, 385); $lblAssets.Size = New-Object System.Drawing.Size(570, 34)
    $lblAssets.ForeColor = 'DimGray'
    $lblAssets.Text = "Assets folder: $AssetsDir`nRoot/wheel/seat assets are bundled. Add Settings_1.0.apk (+ apps\*.apk) here to enable those toggles. adbd_root is build-specific (see docs/03)."
    $form.Controls.Add($lblAssets)

    $log = New-Object System.Windows.Forms.TextBox
    $log.Location = New-Object System.Drawing.Point(15, 425); $log.Size = New-Object System.Drawing.Size(570, 135)
    $log.Multiline = $true; $log.ReadOnly = $true; $log.ScrollBars = 'Vertical'
    $log.Font = New-Object System.Drawing.Font('Consolas', 8.5)
    $form.Controls.Add($log)

    $btnBuild = New-Object System.Windows.Forms.Button
    $btnBuild.Text = 'Format + Build Stick'; $btnBuild.Location = New-Object System.Drawing.Point(15, 568); $btnBuild.Size = New-Object System.Drawing.Size(570, 34)
    $btnBuild.BackColor = [System.Drawing.Color]::FromArgb(220, 53, 69); $btnBuild.ForeColor = 'White'
    $btnBuild.Font = New-Object System.Drawing.Font('Segoe UI', 10, [System.Drawing.FontStyle]::Bold)
    $form.Controls.Add($btnBuild)

    if (-not (Test-Admin)) {
        $log.AppendText("WARNING: not running as Administrator - formatting will fail. Use Run-GeelyStickBuilder.cmd.`r`n")
    }

    $script:drives = @()
    function Refresh-Drives {
        $cmbDrive.Items.Clear()
        $script:drives = @(Get-UsbDrives)
        foreach ($d in $script:drives) { [void]$cmbDrive.Items.Add("$($d.Letter)  $($d.Label)  (~$($d.SizeGB) GB)") }
        if ($cmbDrive.Items.Count -gt 0) { $cmbDrive.SelectedIndex = 0 }
        else { $log.AppendText("No removable USB drive detected. Insert one and Refresh.`r`n") }
    }
    $btnRefresh.Add_Click({ Refresh-Drives })
    Refresh-Drives

    $btnBuild.Add_Click({
        if (-not (Test-Admin)) { [void][System.Windows.Forms.MessageBox]::Show('Run as Administrator (use the .cmd launcher) - formatting needs admin.', 'Admin required'); return }
        if ($cmbDrive.SelectedIndex -lt 0) { [void][System.Windows.Forms.MessageBox]::Show('Pick a USB drive first.', 'No drive'); return }
        $drive = $script:drives[$cmbDrive.SelectedIndex]

        $sel = @{}
        foreach ($k in $checks.Keys) { $sel[$k] = $checks[$k].Checked }
        if (-not ($sel.Values -contains $true)) { [void][System.Windows.Forms.MessageBox]::Show('Tick at least one feature.', 'Nothing selected'); return }
        # Revert runs alone: it ignores (and overrides) every other tick.
        if ($sel['revert']) { foreach ($k in @($sel.Keys)) { if ($k -ne 'revert') { $sel[$k] = $false } } }

        $animMap = @{ 0 = '0'; 1 = '0.5'; 2 = '1.0' }
        $animVal = $animMap[[int]$cmbAnim.SelectedIndex]

        $action = if ($sel['revert']) { "build a REVERT-TO-STOCK stick that UNDOES the toolkit's changes (other ticks ignored)" } else { "build the stick" }
        $msg = "This will ERASE $($drive.Letter)  ""$($drive.Label)""  (~$($drive.SizeGB) GB) and $action.`n`nContinue?"
        if ([System.Windows.Forms.MessageBox]::Show($msg, 'Confirm format', 'YesNo', 'Warning') -ne 'Yes') { return }

        $btnBuild.Enabled = $false
        try { Invoke-Build $drive $sel $animVal $log }
        catch { $log.AppendText("ERROR: $($_.Exception.Message)`r`n"); [void][System.Windows.Forms.MessageBox]::Show($_.Exception.Message, 'Build failed') }
        finally { $btnBuild.Enabled = $true }
    })

    [void]$form.ShowDialog()
}
catch {
    $detail = ($_ | Out-String)
    try { Set-Content -Path (Join-Path $ScriptDir 'error.log') -Value $detail -ErrorAction SilentlyContinue } catch {}
    try { [void][System.Windows.Forms.MessageBox]::Show($detail, 'Geely Stick Builder - startup error') } catch { Write-Host $detail }
    try { Read-Host 'Press Enter to close' } catch {}
}
