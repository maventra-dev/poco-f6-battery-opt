#!/system/bin/sh
MODDIR=${0%/*}
sh "$MODDIR/control.sh" restore-all </dev/null >/dev/null 2>&1
rm -rf /data/adb/poco_f6_battery_opt /data/adb/poco_f6_battery_opt.log
