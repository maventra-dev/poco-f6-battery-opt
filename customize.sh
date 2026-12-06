SKIPUNZIP=0

ui_print "- Installing POCO F6 PowerHAL, Sensor & Doze Optimizer v1.2.0..."

BASE=/data/adb/poco_f6_battery_opt
mkdir -p "$BASE/stock" "$BASE/runtime"
chmod 700 "$BASE" "$BASE/stock" "$BASE/runtime"

# If upgrading over an earlier bind-mounted install without stock backups, capture genuine /vendor originals
if [ ! -f "$BASE/stock/sensor-notifier.orig" ] && [ -f /vendor/bin/sensor-notifier ]; then
  if grep -Fq " /vendor/bin/sensor-notifier " /proc/mounts 2>/dev/null; then
    stop vendor.sensor-notifier 2>/dev/null
    umount /vendor/bin/sensor-notifier 2>/dev/null || true
    cp -f /vendor/bin/sensor-notifier "$BASE/stock/sensor-notifier.orig"
    start vendor.sensor-notifier 2>/dev/null
  else
    cp -f /vendor/bin/sensor-notifier "$BASE/stock/sensor-notifier.orig"
  fi
fi

if [ ! -f "$BASE/stock/powerhint.json.orig" ] && [ -f /vendor/etc/powerhint.json ]; then
  if grep -Fq " /vendor/etc/powerhint.json " /proc/mounts 2>/dev/null; then
    umount /vendor/etc/powerhint.json 2>/dev/null || true
    cp -f /vendor/etc/powerhint.json "$BASE/stock/powerhint.json.orig"
  else
    cp -f /vendor/etc/powerhint.json "$BASE/stock/powerhint.json.orig"
  fi
fi

if [ ! -f "$BASE/config.conf" ]; then
  cat <<'EOF' > "$BASE/config.conf"
FIX_SENSOR_NOTIFIER=1
OPT_POWERHINT=1
OPT_CORE_CTL=1
OPT_VM_CACHED=1
OPT_FAST_DOZE=1
OPT_POCKET_WAKE=0
MAX_CACHED=64
SWAPPINESS=60
EOF
  chmod 600 "$BASE/config.conf"
fi

set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/service.sh" 0 0 0755
set_perm "$MODPATH/control.sh" 0 0 0755
set_perm "$MODPATH/action.sh" 0 0 0755
set_perm "$MODPATH/uninstall.sh" 0 0 0755

# Use runtime bind-mounting (skip_mount) so individual WebUI toggles apply & revert live without rebooting
touch "$MODPATH/skip_mount"

if CLASSPATH="$MODPATH/patcher.dex" /system/bin/app_process /system/bin PowerPatcher self-test >/dev/null 2>&1; then
  ui_print "- Dynamic AArch64 & PowerHAL patcher engine verified."
fi

ui_print "- Done! Open WebUI in KernelSU / APatch or reboot to apply."
