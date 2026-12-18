#!/system/bin/sh
# Root ADB: bind-mounts the patched adbd (privilege drop removed) over /sbin/adbd
# and restarts adbd. Auto-rolls back if adbd does not come back. Started at boot
# from install-recovery.sh (runs as root). Kill switch: create
# /data/local/tmp/rootadb.disable  (or /cache/rootadb.disable).
export PATH=/sbin:/system/sbin:/system/bin:/system/xbin
BB=/system/bin/busybox
L=/data/local/tmp/rootadb.log
log(){ echo "$(date) | $*" >> $L; }
[ "$1" = "now" ] || sleep 25
if [ -f /data/local/tmp/rootadb.disable ] || [ -f /cache/rootadb.disable ]; then log "disabled by flag"; exit 0; fi
[ -x /system/bin/adbd_root ] || { log "adbd_root missing"; exit 0; }
uid_of_adbd(){ $BB ps | $BB grep "/sbin/adbd" | $BB grep -v grep | $BB awk '{print $2}' | $BB head -n 1; }
if [ "$(uid_of_adbd)" = "root" ] || [ "$(uid_of_adbd)" = "0" ]; then log "adbd already root"; exit 0; fi
# adbd_root is a byte-patch of ONE firmware's stock adbd; applying it over a different
# /sbin/adbd is wrong. Refuse unless the live stock adbd matches the expected sha1 prefix.
# Set EXPECT_ADBD_SHA1="" to skip this check (e.g. if you rebuilt adbd_root for your own build).
EXPECT_ADBD_SHA1=9be1376f550d
if [ -n "$EXPECT_ADBD_SHA1" ]; then
  CUR_ADBD_SHA1=$($BB sha1sum /sbin/adbd 2>/dev/null | $BB awk '{print $1}')
  case "$CUR_ADBD_SHA1" in
    "$EXPECT_ADBD_SHA1"*) log "stock adbd sha1 ok ($CUR_ADBD_SHA1)" ;;
    *) log "ABORT: /sbin/adbd sha1 '$CUR_ADBD_SHA1' != expected '$EXPECT_ADBD_SHA1*' - adbd_root is build-specific, NOT bind-mounting (rebuild per docs/03)"; exit 0 ;;
  esac
fi
$BB grep -q " /sbin/adbd " /proc/mounts || mount -o bind /system/bin/adbd_root /sbin/adbd 2>>$L || $BB mount --bind /system/bin/adbd_root /sbin/adbd 2>>$L
if ! $BB grep -q " /sbin/adbd " /proc/mounts; then log "bind mount FAILED"; exit 0; fi
stop adbd; sleep 2; start adbd
i=0; while [ $i -lt 15 ]; do sleep 1; u=$(uid_of_adbd); [ -n "$u" ] && break; i=$((i+1)); done
u=$(uid_of_adbd)
if [ -n "$u" ]; then
  log "adbd restarted, running as: $u"
else
  log "adbd did NOT come back -> rolling back to stock"
  umount /sbin/adbd 2>>$L || $BB umount /sbin/adbd 2>>$L
  stop adbd; sleep 1; start adbd
  log "rollback done; adbd: $(uid_of_adbd)"
fi
chmod 644 $L
