#!/system/bin/sh
# POCO F6 PowerHAL, Sensor & Doze Optimizer — FBE-safe boot service (zero background daemon)
MODDIR=${0%/*}
PATH=/system/bin:/system/xbin:/vendor/bin:/data/adb/ksu/bin:/data/adb/ap/bin:/data/adb/magisk:$PATH
export PATH

until [ "$(getprop sys.boot_completed)" = "1" ]; do
  [ -e "$MODDIR/disable" ] || [ -e "$MODDIR/remove" ] && exit 0
  sleep 3
done

# Wait for SettingsProvider readiness (FBE / Direct Boot safe on Android 14-17)
i=0
while [ "$i" -lt 30 ]; do
  [ -e "$MODDIR/disable" ] || [ -e "$MODDIR/remove" ] && exit 0
  settings --user 0 get global app_standby_enabled </dev/null >/dev/null 2>&1 && break
  i=$((i + 1))
  sleep 2
done

[ -e "$MODDIR/disable" ] || [ -e "$MODDIR/remove" ] && exit 0

mkdir -p /data/adb/poco_f6_battery_opt
chmod 700 /data/adb/poco_f6_battery_opt
out=$(sh "$MODDIR/control.sh" apply boot </dev/null 2>&1)
printf '%s\n' "$out" > /data/adb/poco_f6_battery_opt/boot.log
