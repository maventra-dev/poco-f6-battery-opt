#!/system/bin/sh
MODDIR=${0%/*}
echo "=== POCO F6 PowerHAL, Sensor & Doze Optimizer ==="
sh "$MODDIR/control.sh" apply force </dev/null
echo ""
sh "$MODDIR/control.sh" summary </dev/null
