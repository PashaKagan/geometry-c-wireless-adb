package com.pashakagan.geelyremote

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import com.pashakagan.geelyremote.databinding.ActivityMainBinding
import java.io.File
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private val io = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("cfg", MODE_PRIVATE) }



    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            prefs.edit().putString("folder", uri.toString()).apply()
            log("APK folder set: ${uri.lastPathSegment}")
            installFolder(uri)
        }
    }

    private val pickApk = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) installSingle(uri)
    }

    private val pickBackupZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) restoreFromPhoneZip(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.etIp.setText(prefs.getString("ip", ""))

        b.btnConnect.setOnClickListener { connect() }
        b.btnScan.setOnClickListener { scan() }
        b.btnSeatFix.setOnClickListener { seatFix() }
        b.btnScreenshot.setOnClickListener { screenshot() }
        b.btnInstallApk.setOnClickListener {
            if (!requireConnected()) return@setOnClickListener
            pickApk.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream", "*/*"))
        }
        b.btnInstallFolder.setOnClickListener {
            if (!requireConnected()) return@setOnClickListener
            val saved = prefs.getString("folder", null)
            if (saved == null) pickFolder.launch(null) else installFolder(Uri.parse(saved))
        }
        b.btnApps.setOnClickListener { listApps() }
        b.btnBackup.setOnClickListener { backupMenu() }
        b.btnReboot.setOnClickListener { rebootUnit() }
        b.btnTweaks.setOnClickListener { fastAnimations() }
        b.btnTerminal.setOnClickListener { startActivity(Intent(this, TerminalActivity::class.java)) }
        b.btnCopyLog.setOnClickListener { copyLog() }
        b.btnSaveLog.setOnClickListener { saveLog() }
        b.btnClearLog.setOnClickListener { b.tvLog.text = "" }
        if (Build.VERSION.SDK_INT < 29 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        b.btnToggleLog.setOnClickListener { setLogVisible(b.logCard.visibility != View.VISIBLE) }
    }

    // ---- connection ----

    private fun connect() {
        val ip = b.etIp.text.toString().trim()
        if (ip.isEmpty()) { log("Enter the head unit IP first."); setLogVisible(true); return }
        prefs.edit().putString("ip", ip).apply()
        setStatus("Connecting to $ip …")
        io.execute {
            try {
                val model = Adb.connect(ip)
                val who = if (Adb.isRoot) "root" else "NOT root — terminal will use su"
                runOnUiThread { setStatus("Connected" + (if (model.isNotEmpty()) "  ($model)" else "") + "  ·  $who") }
                log("Connected to $ip" + (if (model.isNotEmpty()) "  ($model)" else "") + " as $who")
            } catch (e: Exception) {
                runOnUiThread { setStatus("Not connected") }
                log("Connect failed: ${e.message}")
                log("Check: car on, phone + unit on the same hotspot/Wi-Fi, Wireless ADB enabled, and accept the authorise dialog on the head unit.")
                setLogVisible(true)
            }
        }
    }

    private fun scan() {
        setStatus("Scanning for head unit…")
        log("Scanning local network for an open :5555 …")
        setLogVisible(true)
        thread {
            val subnets = localSubnets()
            if (subnets.isEmpty()) { log("No local Wi-Fi/hotspot network found."); runOnUiThread { setStatus("Not connected") }; return@thread }
            val pool = Executors.newFixedThreadPool(64)
            val found = java.util.concurrent.atomic.AtomicReference<String?>(null)
            for (prefix in subnets) for (i in 1..254) {
                val host = "$prefix.$i"
                pool.execute {
                    if (found.get() != null) return@execute
                    try { Socket().use { it.connect(InetSocketAddress(host, 5555), 300); found.compareAndSet(null, host) } } catch (_: Exception) {}
                }
            }
            pool.shutdown()
            pool.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS)
            val hit = found.get()
            if (hit != null) {
                runOnUiThread { b.etIp.setText(hit); setStatus("Found $hit — tap Connect") }
                log("Found a device with :5555 open at $hit (filled in above).")
            } else {
                runOnUiThread { setStatus("Not connected") }
                log("No host with :5555 found. Enter the IP manually.")
            }
        }
    }

    private fun localSubnets(): List<String> {
        val out = mutableListOf<String>()
        try {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses) {
                    if (addr.isLoopbackAddress) continue
                    val ip = addr.hostAddress ?: continue
                    if (addr is java.net.Inet4Address && ip.count { it == '.' } == 3) out.add(ip.substringBeforeLast('.'))
                }
            }
        } catch (_: Exception) {}
        return out.distinct()
    }

    // ---- actions ----

    private fun screenshot() {
        if (!requireConnected()) return
        io.execute {
            try {
                val dst = File(cacheDir, "geely_${ts()}.png")
                Adb.screenshot(dst)
                if (dst.length() > 0) deliver(dst, "screenshots", "image/png")
                else { log("Screenshot came back empty."); setLogVisible(true) }
            } catch (e: Exception) { log("Screenshot failed: ${e.message}"); setLogVisible(true) }
        }
    }

    private fun seatFix() {
        if (!requireConnected()) return
        AlertDialog.Builder(this)
            .setTitle("Seat-preset fix")
            .setMessage("Clears the vehicle-settings app's data and reboots the head unit. Try it when the seat preset is corrupted. Continue?")
            .setPositiveButton("Do it") { _, _ ->
                io.execute {
                    try {
                        log(Adb.shell("pm clear com.neusoft.optimus.wheeljack.setting").trim())
                        log("Rebooting head unit…")
                        reboot(); Adb.close()
                        runOnUiThread { setStatus("Not connected (unit rebooting)") }
                    } catch (e: Exception) { log("Seat fix failed: ${e.message}") }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun fastAnimations() {
        if (!requireConnected()) return
        io.execute {
            try {
                for (s in listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale"))
                    Adb.shell("settings put global $s 0.5")
                log("Animations set to 0.5x")
            } catch (e: Exception) { log("Tweaks failed: ${e.message}") }
        }
    }

    private fun rebootUnit() {
        if (!requireConnected()) return
        AlertDialog.Builder(this)
            .setTitle("Reboot head unit")
            .setMessage("Reboot the head unit now?")
            .setPositiveButton("Reboot") { _, _ ->
                io.execute { log("Rebooting head unit…"); reboot(); Adb.close(); runOnUiThread { setStatus("Not connected (unit rebooting)") } }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun reboot() {
        runCatching { log(Adb.shell("svc power reboot 2>&1 || reboot 2>&1 || setprop sys.powerctl reboot 2>&1").trim()) }
    }

    private var showSystemApps = false

    private fun listApps() = loadApps(showSystemApps)

    private fun loadApps(system: Boolean) {
        if (!requireConnected()) return
        io.execute {
            try {
                val flag = if (system) "-s" else "-3"
                val raw = Adb.shell("pm list packages $flag")
                val pkgs = raw.lines().mapNotNull { it.trim().removePrefix("package:").trim().ifEmpty { null } }
                    .filter { it.isNotBlank() && !it.startsWith("[") }.sorted()
                if (pkgs.isEmpty()) { log("No packages found (or command failed)."); return@execute }
                // Which of these are currently disabled, so we can mark them and offer Enable.
                val disabled = Adb.shell("pm list packages -d").lines()
                    .mapNotNull { it.trim().removePrefix("package:").trim().ifEmpty { null } }
                    .filter { it.isNotBlank() && !it.startsWith("[") }.toHashSet()
                runOnUiThread { showAppsDialog(pkgs, system, disabled) }
            } catch (e: Exception) { log("List apps failed: ${e.message}") }
        }
    }

    private fun showAppsDialog(pkgs: List<String>, system: Boolean, disabled: Set<String>) {
        val labels = pkgs.map { if (it in disabled) "$it   — disabled" else it }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle((if (system) "System apps" else "User apps") + " (${pkgs.size})")
            .setItems(labels) { _, which -> appActions(pkgs[which], system, pkgs[which] in disabled) }
            .setNeutralButton(if (system) "Show user apps" else "Show system apps") { _, _ ->
                showSystemApps = !system; loadApps(!system)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun appActions(pkg: String, system: Boolean, disabled: Boolean) {
        // Enable/Disable is offered for USER apps only — never for system packages,
        // where disabling a component can brick the unit's UI.
        val actions = ArrayList<String>()
        actions.add("Launch on head unit")
        if (!system) actions.add(if (disabled) "Enable" else "Disable (hide + force-stop)")
        actions.add("Uninstall")
        AlertDialog.Builder(this)
            .setTitle(pkg + if (disabled) "   (disabled)" else "")
            .setItems(actions.toTypedArray()) { _, which ->
                when (actions[which]) {
                    "Launch on head unit" -> io.execute {
                        try { Adb.shell("monkey -p $pkg -c android.intent.category.LAUNCHER 1"); log("Launched $pkg on the head unit.") }
                        catch (e: Exception) { log("Action failed: ${e.message}") }
                    }
                    "Disable (hide + force-stop)" -> confirmDisable(pkg)
                    "Enable" -> io.execute {
                        try { log("Enable $pkg: " + Adb.shell("pm enable $pkg").trim()); setLogVisible(true) }
                        catch (e: Exception) { log("Enable failed: ${e.message}"); setLogVisible(true) }
                    }
                    "Uninstall" -> io.execute {
                        try { log("Uninstall $pkg: " + Adb.shell("pm uninstall $pkg").trim()) }
                        catch (e: Exception) { log("Action failed: ${e.message}") }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Disable a user app: pm disable-user keeps it installed (data intact) but hidden and
     *  stopped, fully reversible with Enable. Restricted to user apps by the caller. */
    private fun confirmDisable(pkg: String) {
        AlertDialog.Builder(this).setTitle("Disable $pkg")
            .setMessage("Disables and force-stops $pkg on the head unit. It disappears from the launcher and stops running, but its data is kept — re-enable it any time from this list. Continue?")
            .setPositiveButton("Disable") { _, _ ->
                io.execute {
                    try { log("Disable $pkg: " + Adb.shell("pm disable-user --user 0 $pkg").trim()); setLogVisible(true) }
                    catch (e: Exception) { log("Disable failed: ${e.message}"); setLogVisible(true) }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    // ---- app backup / restore (APK + /data/data) ----
    // Three copies per backup: (1) the authoritative restore source at /data/GeelyBackups/<pkg>/<ts>
    // (ext4, perms preserved); (2) a browsable copy in the unit's Download folder (.nomedia keeps it
    // out of the gallery); (3) a single .zip transmitted to the phone's Download/GeelyRemote. Restore
    // always reads copy (1).
    // Backups live on the unit at /data/GeelyBackups/<pkg>/<timestamp>/ as the APK(s) plus a plain
    // `cp -a` copy of /data/data. Storing on the real /data (ext4) keeps owner/perms/symlinks, so no
    // archiver is needed (this unit's busybox has no tar applet). Restore reinstalls the APK, wipes
    // the live data (keeps the fresh `lib`), copies the backup back, and chowns to the new UID.
    // Android 5.1 grants permissions at install time, so nothing extra there; SELinux is disabled on
    // this unit, so no contexts to restore. busybox `cp -a` is used (toolbox's mangles file modes).

    private val backupRoot = "/data/GeelyBackups"

    private fun backupMenu() {
        if (!requireConnected()) return
        AlertDialog.Builder(this).setTitle("App backup / restore")
            .setItems(arrayOf("Back up / restore an installed app", "Restore from a .zip on this phone")) { _, w ->
                when (w) {
                    0 -> pickInstalledForBackup()
                    1 -> pickBackupZip.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun pickInstalledForBackup() {
        io.execute {
            try {
                val pkgs = Adb.shell("pm list packages -3").lines()
                    .mapNotNull { it.trim().removePrefix("package:").trim().ifEmpty { null } }
                    .filter { it.isNotBlank() && !it.startsWith("[") }.sorted()
                if (pkgs.isEmpty()) { log("No user apps found."); return@execute }
                runOnUiThread {
                    AlertDialog.Builder(this).setTitle("Back up / restore — pick app (${pkgs.size})")
                        .setItems(pkgs.toTypedArray()) { _, w -> backupActions(pkgs[w]) }
                        .setNegativeButton("Close", null).show()
                }
            } catch (e: Exception) { log("List apps failed: ${e.message}") }
        }
    }

    private fun backupActions(pkg: String) {
        AlertDialog.Builder(this).setTitle(pkg)
            .setItems(arrayOf("Back up now (APK + data)", "Restore from backup…", "Delete backups")) { _, w ->
                when (w) { 0 -> confirmBackup(pkg); 1 -> chooseRestore(pkg); else -> confirmDelete(pkg) }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun confirmBackup(pkg: String) {
        AlertDialog.Builder(this).setTitle("Back up $pkg")
            .setMessage("Saves the APK + all app data to the unit (restore source in /data), a browsable copy in the unit's Download folder, and a single .zip to this phone's Download. The app is force-stopped during the copy so its databases are consistent. Continue?")
            .setPositiveButton("Back up") { _, _ ->
                io.execute {
                    try {
                        busyOn("Backing up $pkg on the unit …")
                        log("Backing up $pkg …")
                        val stamp = ts()
                        val out = Adb.runScript(backupScript(pkg, stamp)).trim()
                        log(out); setLogVisible(true)
                        if (out.contains("OK  backed up")) zipBackupToPhone(pkg, stamp)
                    } catch (e: Exception) { log("Backup failed: ${e.message}"); setLogVisible(true) }
                    finally { busyOff() }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    /** Pull the unit's backup folder and save it as one .zip to the phone's Download/GeelyRemote. */
    private fun zipBackupToPhone(pkg: String, stamp: String) {
        try {
            busyOn("Transmitting backup to the phone …")
            log("Transmitting backup to the phone …")
            val tmp = File(cacheDir, "bk_$stamp").apply { deleteRecursively(); mkdirs() }
            val total = try { Adb.countTree("$backupRoot/$pkg/$stamp", 16, 20000) } catch (e: Exception) { 0 }
            val files = Adb.pullTree("$backupRoot/$pkg/$stamp", tmp, maxDepth = 16, maxFiles = 20000) { n ->
                busyMsg(if (total > 0) "Fetching backup to phone … ${n * 100 / total}%  ($n/$total)" else "Fetching backup to phone … $n files")
            }
            if (files.isEmpty()) { log("Unit backup is saved, but nothing could be pulled to zip for the phone."); tmp.deleteRecursively(); return }
            busyMsg("Zipping ${files.size} files for the phone …")
            val zip = File(cacheDir, "$pkg-$stamp.zip")
            java.util.zip.ZipOutputStream(java.io.BufferedOutputStream(java.io.FileOutputStream(zip))).use { zos ->
                for ((rel, f) in files) {
                    zos.putNextEntry(java.util.zip.ZipEntry(rel)); java.io.FileInputStream(f).use { it.copyTo(zos) }; zos.closeEntry()
                }
            }
            val uri = saveToDownloads(zip, "appbackups/$pkg", "application/zip")
            if (uri != null) log("Phone copy saved: Download/GeelyRemote/appbackups/$pkg/${zip.name}  (${files.size} files, ${zip.length() / 1024} KB)")
            zip.delete(); tmp.deleteRecursively()
        } catch (e: Exception) { log("Phone copy skipped (unit backup is fine): ${e.message}") }
    }

    /** Restore an app from a .zip previously saved to this phone: unzip here, push to the unit,
     *  then run the normal restore. Package name is read from the zip's manifest.txt. */
    private fun restoreFromPhoneZip(uri: Uri) {
        if (!requireConnected()) return
        io.execute {
            try {
                busyOn("Reading backup zip from phone …")
                log("Reading backup zip from phone …"); setLogVisible(true)
                val work = File(cacheDir, "fromphone_${ts()}").apply { deleteRecursively(); mkdirs() }
                contentResolver.openInputStream(uri).use { ins ->
                    if (ins == null) { log("Couldn't open the selected file."); work.deleteRecursively(); busyOff(); return@execute }
                    val workCanon = work.canonicalPath + File.separator
                    java.util.zip.ZipInputStream(java.io.BufferedInputStream(ins)).use { zis ->
                        var e = zis.nextEntry
                        while (e != null) {
                            val name = e.name.replace('\\', '/')
                            val outF = File(work, name)
                            // Zip Slip guard: the resolved path must stay inside work/.
                            if (outF.canonicalPath.startsWith(workCanon)) {
                                if (e.isDirectory) outF.mkdirs() else { outF.parentFile?.mkdirs(); java.io.FileOutputStream(outF).use { zis.copyTo(it) } }
                            } else {
                                log("Skipped suspicious zip entry: $name")
                            }
                            zis.closeEntry(); e = zis.nextEntry
                        }
                    }
                }
                val manifest = File(work, "manifest.txt")
                val pkg = if (manifest.isFile) manifest.readLines().firstOrNull { it.startsWith("pkg=") }?.removePrefix("pkg=")?.trim() else null
                if (pkg.isNullOrBlank()) { log("This zip has no manifest.txt with pkg= — not a Geely Remote app backup."); work.deleteRecursively(); busyOff(); return@execute }
                // pkg goes into shell commands on the unit; accept only a valid package name.
                if (!pkg.matches(Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+\$"))) { log("Refusing restore: '$pkg' is not a valid package name."); work.deleteRecursively(); busyOff(); return@execute }
                val hasApk = work.listFiles { f -> f.name.endsWith(".apk") }?.isNotEmpty() == true
                if (!File(work, "data").isDirectory || !hasApk) { log("Zip is missing the APK or data/ — can't restore."); work.deleteRecursively(); busyOff(); return@execute }
                busyOff()
                runOnUiThread {
                    AlertDialog.Builder(this).setTitle("Restore $pkg from phone")
                        .setMessage("Push this backup to the unit and REPLACE all current data of $pkg? If a different-signed build is installed, it is uninstalled first.")
                        .setPositiveButton("Restore") { _, _ ->
                            io.execute {
                                val remote = "$backupRoot/$pkg/_fromphone"
                                try {
                                    busyOn("Pushing backup to the unit …")
                                    log("Pushing backup to the unit …")
                                    Adb.shell("rm -rf \"$remote\"")
                                    val n = Adb.pushTree(work, remote) { done, total -> busyMsg(if (total > 0) "Pushing to unit … ${done * 100 / total}%  ($done/$total)" else "Pushing to unit … $done files") }
                                    busyMsg("Reinstalling + restoring data …")
                                    log("Pushed $n files. Restoring …")
                                    log(Adb.runScript(restoreScript(pkg, "_fromphone")).trim()); setLogVisible(true)
                                } catch (e: Exception) { log("Restore from phone failed: ${e.message}"); setLogVisible(true) }
                                finally { runCatching { Adb.shell("rm -rf \"$remote\"") }; work.deleteRecursively(); busyOff() }
                            }
                        }
                        .setNegativeButton("Cancel") { _, _ -> work.deleteRecursively() }.show()
                }
            } catch (e: Exception) { log("Restore from phone failed: ${e.message}"); setLogVisible(true); busyOff() }
        }
    }

    private fun chooseRestore(pkg: String) {
        io.execute {
            try {
                val tss = Adb.shell("ls $backupRoot/$pkg 2>/dev/null").lines()
                    .map { it.trim() }.filter { it.isNotEmpty() && !it.contains(' ') && !it.startsWith("[") }.sorted().reversed()
                if (tss.isEmpty()) { log("No backups for $pkg yet."); setLogVisible(true); return@execute }
                runOnUiThread {
                    AlertDialog.Builder(this).setTitle("Restore $pkg — pick a backup")
                        .setItems(tss.toTypedArray()) { _, w -> confirmRestore(pkg, tss[w]) }
                        .setNegativeButton("Cancel", null).show()
                }
            } catch (e: Exception) { log("Couldn't list backups: ${e.message}") }
        }
    }

    private fun confirmRestore(pkg: String, ts: String) {
        AlertDialog.Builder(this).setTitle("Restore $pkg")
            .setMessage("Reinstalls the backed-up APK and REPLACES all current data of $pkg with backup $ts. If a different-signed build is installed, it is uninstalled first. Continue?")
            .setPositiveButton("Restore") { _, _ ->
                io.execute {
                    try {
                        busyOn("Restoring $pkg (reinstall + data) …")
                        log("Restoring $pkg from $ts …")
                        log(Adb.runScript(restoreScript(pkg, ts)).trim()); setLogVisible(true)
                    } catch (e: Exception) { log("Restore failed: ${e.message}"); setLogVisible(true) }
                    finally { busyOff() }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun confirmDelete(pkg: String) {
        AlertDialog.Builder(this).setTitle("Delete backups")
            .setMessage("Delete ALL backups of $pkg from the unit (both /data and the Download copy)? The .zip copies already on this phone's Download are left alone.")
            .setPositiveButton("Delete") { _, _ ->
                io.execute {
                    try { Adb.shell("rm -rf $backupRoot/$pkg /sdcard/Download/GeelyBackups/$pkg"); log("Deleted $pkg backups from the unit (/data + Download). Phone .zip copies remain in Download/GeelyRemote/appbackups.") }
                    catch (e: Exception) { log("Delete failed: ${e.message}") }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    // Shell scripts. `§` is the shell `$` (so Kotlin doesn't try to interpolate it); $pkg/$ts are
    // injected by Kotlin. Run as root via Adb.runScript. No tar: busybox `cp -a` onto ext4 /data
    // preserves owner/perms/symlinks. UID comes from `dumpsys ... userId=` (no stat applet needed).
    private fun backupScript(pkg: String, ts: String): String = """
        BB=/system/bin/busybox
        P="$pkg"
        OUT="$backupRoot/$pkg/$ts"
        case "§(id)" in *uid=0*) ;; *) echo "ERR: backup needs root (install the root toggle first, then reconnect as root)"; exit 3 ;; esac
        §BB cp 2>&1 | §BB grep -q BusyBox || { echo "ERR: this unit's busybox has no cp applet"; exit 2; }
        rm -rf "§OUT"; mkdir -p "§OUT" || { echo "ERR: cannot create §OUT"; exit 1; }
        pm path "§P" | while IFS= read -r l; do a=§{l#package:}; [ -f "§a" ] && cp "§a" "§OUT/"; done
        ls "§OUT"/*.apk >/dev/null 2>&1 || { echo "ERR: could not copy the APK (is §P installed?)"; exit 1; }
        am force-stop "§P" 2>/dev/null
        §BB cp -a /data/data/"§P" "§OUT/data" || { echo "ERR: could not copy /data/data/§P"; exit 1; }
        rm -rf "§OUT/data/lib" "§OUT/data/cache" "§OUT/data/code_cache"
        EXT=/sdcard/Android/data/"§P"
        [ -d "§EXT" ] && { §BB cp -a "§EXT" "§OUT/extdata" 2>/dev/null; rm -rf "§OUT/extdata/cache"; echo "included external app data"; }
        V=§(dumpsys package "§P" 2>/dev/null | §BB grep -m1 versionName | §BB tr -d ' ')
        U=§(dumpsys package "§P" 2>/dev/null | §BB grep -m1 -o 'userId=[0-9]*' | §BB tr -dc '0-9')
        { echo "pkg=§P"; echo "time=$ts"; echo "§V"; echo "store=cp-a"; echo "uid_at_backup=§U"; } > "§OUT/manifest.txt"
        DL="/sdcard/Download/GeelyBackups/§P"
        mkdir -p "§DL" 2>/dev/null; : > /sdcard/Download/GeelyBackups/.nomedia 2>/dev/null
        rm -rf "§DL/$ts" 2>/dev/null
        §BB cp -r "§OUT" "§DL/" 2>/dev/null && echo "also in unit Download: §DL/$ts"
        echo "OK  backed up §P -> §OUT"
        §BB du -sh "§OUT" 2>/dev/null
    """.trimIndent().replace('§', '$')

    private fun restoreScript(pkg: String, ts: String): String = """
        BB=/system/bin/busybox
        P="$pkg"
        BK="$backupRoot/$pkg/$ts"
        [ -d "§BK/data" ] || { echo "ERR: no data copy in §BK"; exit 1; }
        set -- "§BK"/*.apk
        [ -f "§1" ] || { echo "ERR: no APK in §BK"; exit 1; }
        echo "Installing APK(s)…"
        if [ §# -gt 1 ]; then
          R=§(pm install-multiple -r "§@" 2>&1); case "§R" in *Success*) ;; *) R=§(pm install -r "§BK/base.apk" 2>&1);; esac
        else
          R=§(pm install -r "§1" 2>&1)
        fi
        case "§R" in *Success*) echo "install: ok" ;; *) echo "install -r failed, trying clean reinstall…"; pm uninstall "§P" >/dev/null 2>&1; if [ §# -gt 1 ]; then R=§(pm install-multiple "§@" 2>&1); else R=§(pm install "§1" 2>&1); fi; echo "install: §R" ;; esac
        case "§R" in *Success*) ;; *) echo "ERR: could not install the backed-up APK: §R"; exit 1 ;; esac
        am force-stop "§P" 2>/dev/null
        D=/data/data/"§P"
        [ -d "§D" ] || { echo "ERR: data dir missing after install"; exit 1; }
        ( cd "§D" && for e in * .*; do case "§e" in .|..|lib) ;; *) [ -e "§e" ] && rm -rf "./§e" ;; esac; done )
        ( cd "§BK/data" && for e in * .*; do case "§e" in .|..) ;; *) [ -e "§e" ] && §BB cp -a "§e" "§D/" ;; esac; done )
        U=§(dumpsys package "§P" 2>/dev/null | §BB grep -m1 -o 'userId=[0-9]*' | §BB tr -dc '0-9')
        [ -n "§U" ] && §BB chown -R §U:§U "§D" 2>/dev/null
        if [ -d "§BK/extdata" ]; then mkdir -p /sdcard/Android/data/"§P"; ( cd "§BK/extdata" && for e in * .*; do case "§e" in .|..) ;; *) [ -e "§e" ] && §BB cp -a "§e" /sdcard/Android/data/"§P"/ ;; esac; done ); echo "restored external app data"; fi
        echo "OK  restored §P from $ts  (data owner uid §U). Launch it to check."
    """.trimIndent().replace('§', '$')

    // ---- install helpers ----

    private fun installSingle(uri: Uri) {
        io.execute {
            try {
                val tmp = copyToCache(uri, DocumentFile.fromSingleUri(this, uri)?.name?.takeIf { it.endsWith(".apk", true) } ?: "single.apk")
                busyOn("Installing ${tmp.name} …")
                log("Installing ${tmp.name} (${tmp.length() / 1024} KB) …"); Adb.install(tmp); tmp.delete(); log("  ✓ installed")
            } catch (e: Exception) { log("  ✗ install failed: ${e.message}") }
            finally { busyOff() }
        }
    }

    private fun installFolder(treeUri: Uri) {
        io.execute {
            try {
                val dir = DocumentFile.fromTreeUri(this, treeUri)
                val apks = dir?.listFiles()?.filter { it.isFile && (it.name?.lowercase()?.endsWith(".apk") == true) } ?: emptyList()
                if (apks.isEmpty()) { log("No .apk files in that folder."); return@execute }
                log("Found ${apks.size} APK(s). Installing…")
                var ok = 0
                apks.forEachIndexed { i, df ->
                    val name = df.name ?: "app.apk"
                    try {
                        val tmp = copyToCache(df.uri, name)
                        busyOn("Installing ${i + 1}/${apks.size}: $name …")
                        log("Installing $name …"); Adb.install(tmp); tmp.delete(); ok++; log("  ✓ $name")
                    } catch (e: Exception) { log("  ✗ $name: ${e.message}") }
                }
                log("Done: $ok/${apks.size} installed.")
            } catch (e: Exception) { log("Folder install failed: ${e.message}") }
            finally { busyOff() }
        }
    }

    // ---- Open Headunit fork logs (fork mirrors to /sdcard/Download/logs on the unit) ----

    // ---- log card ----

    private fun copyLog() {
        val text = b.tvLog.text.toString()
        if (text.isBlank()) { Toast.makeText(this, "Log is empty", Toast.LENGTH_SHORT).show(); return }
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Geely Remote log", text))
        Toast.makeText(this, "Copied ${text.lines().size} log lines", Toast.LENGTH_SHORT).show()
    }

    private fun saveLog() {
        val text = b.tvLog.text.toString()
        if (text.isBlank()) { Toast.makeText(this, "Log is empty", Toast.LENGTH_SHORT).show(); return }
        io.execute {
            val f = File(cacheDir, "geely-remote-log_${ts()}.txt")
            f.writeText(text)
            val uri = saveToDownloads(f, "logs", "text/plain")
            f.delete()
            if (uri != null) runOnUiThread { Toast.makeText(this, "Saved to Download/GeelyRemote/logs", Toast.LENGTH_SHORT).show() }
        }
    }

    // ---- saving to the phone's Download/GeelyRemote/<sub>/ ----

    /** Copy a local file into Download/GeelyRemote/<sub>/ and return a shareable Uri. */
    private fun saveToDownloads(src: File, sub: String, mime: String): Uri? = try {
        val rel = "GeelyRemote/$sub"
        if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, src.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$rel")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)!!
            contentResolver.openOutputStream(uri)!!.use { out -> src.inputStream().use { it.copyTo(out) } }
            contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            uri
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), rel).apply { mkdirs() }
            val out = File(dir, src.name)
            src.copyTo(out, overwrite = true)
            FileProvider.getUriForFile(this, "$packageName.fileprovider", out)
        }
    } catch (e: Exception) {
        log("Couldn't save ${src.name} to Download/GeelyRemote/$sub: ${e.message}"); null
    }

    /** Save one pulled file to Download/GeelyRemote/<sub>/, log it, open the share sheet. */
    private fun deliver(src: File, sub: String, mime: String) = deliverMany(listOf(src), sub, mime)

    private fun deliverMany(srcs: List<File>, sub: String, mime: String) {
        val uris = ArrayList<Uri>()
        for (f in srcs) {
            val kb = f.length() / 1024
            val uri = saveToDownloads(f, sub, mime)
            if (uri != null) { uris.add(uri); log("Saved: Download/GeelyRemote/$sub/${f.name} ($kb KB)") }
            f.delete()
        }
        if (uris.isNotEmpty()) runOnUiThread { shareUris(uris, mime) }
    }

    private fun shareUris(uris: ArrayList<Uri>, mime: String) {
        try {
            val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).apply { putExtra(Intent.EXTRA_STREAM, uris[0]) }
                       else Intent(Intent.ACTION_SEND_MULTIPLE).apply { putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris) }
            send.type = mime
            send.clipData = ClipData.newRawUri("", uris[0]).also { c -> uris.drop(1).forEach { c.addItem(ClipData.Item(it)) } }
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(send, if (uris.size == 1) "Share file" else "Share ${uris.size} files"))
        } catch (e: Exception) { log("Share failed: ${e.message}") }
    }

    // ---- helpers ----

    private fun copyToCache(uri: Uri, name: String): File {
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val out = File(cacheDir, safe)
        contentResolver.openInputStream(uri)!!.use { input -> out.outputStream().use { input.copyTo(it) } }
        return out
    }

    private fun requireConnected(): Boolean {
        if (!Adb.isConnected) { log("Not connected — tap Connect first."); setLogVisible(true); return false }
        return true
    }

    private fun ts() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private fun setStatus(s: String) { runOnUiThread { b.tvStatus.text = s } }

    private fun setLogVisible(visible: Boolean) {
        runOnUiThread {
            b.logCard.visibility = if (visible) View.VISIBLE else View.GONE
            b.btnToggleLog.text = if (visible) "Hide log ▾" else "Show log ▸"
            if (visible) b.scroll.post { b.scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun log(msg: String) {
        runOnUiThread {
            val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            b.tvLog.append(msg.lines().joinToString("\n") { "[$t] $it" } + "\n")
            b.scroll.post { b.scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    // ---- busy indicator (spinner + live text) for long operations ----
    private fun busyOn(msg: String) = runOnUiThread { b.tvBusy.text = msg; b.busyRow.visibility = View.VISIBLE }
    private fun busyMsg(msg: String) = runOnUiThread { b.tvBusy.text = msg }
    private fun busyOff() = runOnUiThread { b.busyRow.visibility = View.GONE; b.tvBusy.text = "" }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
        Adb.close()
    }
}
