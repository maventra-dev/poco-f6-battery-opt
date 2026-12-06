#!/system/bin/sh
# POCO F6 PowerHAL, Sensor & Doze Optimizer — atomic controller
MODDIR=${0%/*}
PATH=/system/bin:/system/xbin:/vendor/bin:/data/adb/ksu/bin:/data/adb/ap/bin:/data/adb/magisk:$PATH
export PATH

BASE=/data/adb/poco_f6_battery_opt
STOCK="$BASE/stock"
RUNTIME="$BASE/runtime"
CFG="$BASE/config.conf"
POCKET_PREV="$BASE/pocket_wake.prev"

mkdir -p "$STOCK" "$RUNTIME" || exit 1
chmod 700 "$BASE" "$STOCK" "$RUNTIME"

if [ ! -f "$CFG" ]; then
  umask 077
  cat <<'EOF' > "$CFG"
FIX_SENSOR_NOTIFIER=1
OPT_POWERHINT=1
OPT_CORE_CTL=1
OPT_VM_CACHED=1
OPT_FAST_DOZE=1
OPT_POCKET_WAKE=0
MAX_CACHED=64
SWAPPINESS=60
EOF
fi

fail() { echo "$*" >&2; exit 1; }

exec 9> "$BASE/control.lock"
flock -n 9 9>&9 || fail "Another operation is in progress."

load_cfg() {
  FIX_SENSOR_NOTIFIER=1
  OPT_POWERHINT=1
  OPT_CORE_CTL=1
  OPT_VM_CACHED=1
  OPT_FAST_DOZE=1
  OPT_POCKET_WAKE=0
  MAX_CACHED=64
  SWAPPINESS=60
  if [ -f "$CFG" ]; then
    for k in FIX_SENSOR_NOTIFIER OPT_POWERHINT OPT_CORE_CTL OPT_VM_CACHED OPT_FAST_DOZE OPT_POCKET_WAKE; do
      v=$(sed -n "s/^${k}=//p" "$CFG" | head -n 1)
      case "$v" in 0|1) eval "$k=$v" ;; esac
    done
    v_mc=$(sed -n 's/^MAX_CACHED=//p' "$CFG" | head -n 1)
    case "$v_mc" in ''|*[!0-9]*) ;; *)
      [ "$v_mc" -ge 16 ] && [ "$v_mc" -le 1024 ] && MAX_CACHED=$v_mc
    esac
    v_sw=$(sed -n 's/^SWAPPINESS=//p' "$CFG" | head -n 1)
    case "$v_sw" in ''|*[!0-9]*) ;; *)
      [ "$v_sw" -ge 0 ] && [ "$v_sw" -le 200 ] && SWAPPINESS=$v_sw
    esac
  fi
}

is_mounted() {
  grep -Fq " $1 " /proc/mounts 2>/dev/null
}

capture_stock_originals() {
  # Refresh stock backup automatically across ROM OTA updates whenever /vendor target is not bind-mounted
  if [ -f /vendor/bin/sensor-notifier ] && ! is_mounted /vendor/bin/sensor-notifier; then
    if [ ! -f "$STOCK/sensor-notifier.orig" ] || ! cmp -s /vendor/bin/sensor-notifier "$STOCK/sensor-notifier.orig" 2>/dev/null; then
      cp -f /vendor/bin/sensor-notifier "$STOCK/sensor-notifier.orig"
      rm -f "$RUNTIME/sensor-notifier.patched"
    fi
  fi
  if [ -f /vendor/etc/powerhint.json ] && ! is_mounted /vendor/etc/powerhint.json; then
    if [ ! -f "$STOCK/powerhint.json.orig" ] || ! cmp -s /vendor/etc/powerhint.json "$STOCK/powerhint.json.orig" 2>/dev/null; then
      cp -f /vendor/etc/powerhint.json "$STOCK/powerhint.json.orig"
      rm -f "$RUNTIME/powerhint.json.patched"
    fi
  fi
}

apply_sensor_fix() {
  if [ "$FIX_SENSOR_NOTIFIER" = "1" ] && [ -f "$STOCK/sensor-notifier.orig" ]; then
    if [ ! -f "$RUNTIME/sensor-notifier.patched" ]; then
      patch_res=$(CLASSPATH="$MODDIR/patcher.dex" /system/bin/app_process /system/bin PowerPatcher patch-sensor "$STOCK/sensor-notifier.orig" "$RUNTIME/sensor-notifier.patched" 2>&1)
      printf '%s\n' "$patch_res" > "$BASE/sensor_patch.status"
    fi
    if [ -f "$RUNTIME/sensor-notifier.patched" ]; then
      if ! cmp -s "$RUNTIME/sensor-notifier.patched" /vendor/bin/sensor-notifier 2>/dev/null; then
        stop vendor.sensor-notifier 2>/dev/null
        umount /vendor/bin/sensor-notifier 2>/dev/null || true
        mkdir -p /dev/.poco_opt_bin
        umount /dev/.poco_opt_bin 2>/dev/null || true
        # suid tmpfs avoids Android 14-17 SELinux nosuid_transition denial when init execs /vendor/bin/sensor-notifier
        mount -t tmpfs -o size=256k,mode=0755,suid tmpfs /dev/.poco_opt_bin
        cp -f "$RUNTIME/sensor-notifier.patched" /dev/.poco_opt_bin/sensor-notifier
        chown 0:2000 /dev/.poco_opt_bin/sensor-notifier
        chmod 0755 /dev/.poco_opt_bin/sensor-notifier
        chcon u:object_r:vendor_sensor_notifier_exec:s0 /dev/.poco_opt_bin/sensor-notifier 2>/dev/null || true
        mount -o bind /dev/.poco_opt_bin/sensor-notifier /vendor/bin/sensor-notifier
        start vendor.sensor-notifier 2>/dev/null
      fi
    fi
  else
    if is_mounted /vendor/bin/sensor-notifier; then
      stop vendor.sensor-notifier 2>/dev/null
      umount /vendor/bin/sensor-notifier 2>/dev/null || true
      umount /dev/.poco_opt_bin 2>/dev/null || true
      rmdir /dev/.poco_opt_bin 2>/dev/null || true
      start vendor.sensor-notifier 2>/dev/null
    fi
  fi
}

apply_powerhint() {
  mode=$1
  if [ "$OPT_POWERHINT" = "1" ] && [ -f "$STOCK/powerhint.json.orig" ]; then
    if [ ! -f "$RUNTIME/powerhint.json.patched" ]; then
      ph_res=$(CLASSPATH="$MODDIR/patcher.dex" /system/bin/app_process /system/bin PowerPatcher patch-powerhint "$STOCK/powerhint.json.orig" "$RUNTIME/powerhint.json.patched" 2>&1)
      printf '%s\n' "$ph_res" > "$BASE/powerhint_patch.status"
    fi
    if [ -f "$RUNTIME/powerhint.json.patched" ]; then
      need_restart=0
      if ! cmp -s "$RUNTIME/powerhint.json.patched" /vendor/etc/powerhint.json 2>/dev/null; then
        chmod 0644 "$RUNTIME/powerhint.json.patched"
        chcon u:object_r:vendor_configs_file:s0 "$RUNTIME/powerhint.json.patched" 2>/dev/null || true
        umount /vendor/etc/powerhint.json 2>/dev/null || true
        mount -o bind "$RUNTIME/powerhint.json.patched" /vendor/etc/powerhint.json && need_restart=1
      fi
      if [ "$mode" = "boot" ] || [ "$need_restart" = "1" ]; then
        setprop vendor.powerhal.state ""
        setprop vendor.powerhal.rendering ""
        stop vendor.power-hal-aidl 2>/dev/null
        sleep 0.3 2>/dev/null || sleep 1
        start vendor.power-hal-aidl 2>/dev/null
      fi
    fi
  else
    if is_mounted /vendor/etc/powerhint.json; then
      umount /vendor/etc/powerhint.json 2>/dev/null || true
      setprop vendor.powerhal.state ""
      setprop vendor.powerhal.rendering ""
      stop vendor.power-hal-aidl 2>/dev/null
      sleep 0.3 2>/dev/null || sleep 1
      start vendor.power-hal-aidl 2>/dev/null
    fi
  fi
}

apply_core_ctl() {
  if [ "$OPT_CORE_CTL" = "1" ]; then
    echo 1 > /sys/devices/system/cpu/cpu3/core_ctl/min_cpus 2>/dev/null
    echo 364800 > /sys/devices/system/cpu/cpufreq/policy0/walt/rtg_boost_freq 2>/dev/null
    echo 0 > /proc/sys/walt/input_boost/input_boost_ms 2>/dev/null
  else
    echo 3 > /sys/devices/system/cpu/cpu3/core_ctl/min_cpus 2>/dev/null
    echo 595200 > /sys/devices/system/cpu/cpufreq/policy0/walt/rtg_boost_freq 2>/dev/null
    echo 120 > /proc/sys/walt/input_boost/input_boost_ms 2>/dev/null
  fi
}

apply_vm_cached() {
  if [ "$OPT_VM_CACHED" = "1" ]; then
    sysctl -w vm.swappiness="$SWAPPINESS" >/dev/null 2>&1
    sysctl -w vm.dirty_background_ratio=5 >/dev/null 2>&1
    sysctl -w vm.dirty_ratio=15 >/dev/null 2>&1
    sysctl -w vm.vfs_cache_pressure=80 >/dev/null 2>&1
    device_config set_sync_disabled_for_tests persistent </dev/null >/dev/null 2>&1
    device_config put activity_manager max_cached_processes "$MAX_CACHED" </dev/null >/dev/null 2>&1
    device_config put activity_manager max_phantom_processes 32 </dev/null >/dev/null 2>&1
    settings put global activity_manager_constants "max_cached_processes=$MAX_CACHED" </dev/null >/dev/null 2>&1
  else
    sysctl -w vm.swappiness=100 >/dev/null 2>&1
    sysctl -w vm.dirty_background_ratio=10 >/dev/null 2>&1
    sysctl -w vm.dirty_ratio=20 >/dev/null 2>&1
    sysctl -w vm.vfs_cache_pressure=50 >/dev/null 2>&1
    settings delete global activity_manager_constants </dev/null >/dev/null 2>&1
    device_config delete activity_manager max_cached_processes </dev/null >/dev/null 2>&1
    device_config set_sync_disabled_for_tests none </dev/null >/dev/null 2>&1
  fi
}

apply_fast_doze() {
  if [ "$OPT_FAST_DOZE" = "1" ]; then
    settings put system ax_gaming_mode_active 0 </dev/null >/dev/null 2>&1
    dumpsys deviceidle whitelist -io.chaldeaprjkt.gamespace </dev/null >/dev/null 2>&1
    settings put global adaptive_battery_management_enabled 1 </dev/null >/dev/null 2>&1
    settings put global app_standby_enabled 1 </dev/null >/dev/null 2>&1
    settings put global device_idle_constants "light_after_inactive_to=30000,light_pre_idle_to=60000,light_idle_to=300000,light_idle_factor=2.0,light_max_idle_to=900000,inactive_to=300000,sensing_to=0,locating_to=0,location_accuracy=20.0,motion_inactive_to=60000,idle_after_inactive_to=0,idle_pending_to=120000,max_idle_pending_to=240000,idle_pending_factor=2.0,idle_to=1800000,max_idle_to=21600000,idle_factor=2.0" </dev/null >/dev/null 2>&1
  else
    settings delete global device_idle_constants </dev/null >/dev/null 2>&1
  fi
}

apply_pocket_wake() {
  if [ "$OPT_POCKET_WAKE" = "1" ]; then
    if [ ! -f "$POCKET_PREV" ]; then
      prev_pj=$(settings get system pocket_judge </dev/null 2>/dev/null)
      prev_wg=$(settings get secure wake_gesture_enabled </dev/null 2>/dev/null)
      printf 'POCKET_JUDGE=%s\nWAKE_GESTURE=%s\n' "$prev_pj" "$prev_wg" > "$POCKET_PREV"
    fi
    settings put system pocket_judge 1 </dev/null >/dev/null 2>&1
    settings put secure wake_gesture_enabled 0 </dev/null >/dev/null 2>&1
  elif [ -f "$POCKET_PREV" ]; then
    prev_pj=$(sed -n 's/^POCKET_JUDGE=//p' "$POCKET_PREV" | head -n 1)
    prev_wg=$(sed -n 's/^WAKE_GESTURE=//p' "$POCKET_PREV" | head -n 1)
    case "$prev_pj" in 0|1) settings put system pocket_judge "$prev_pj" </dev/null >/dev/null 2>&1 ;; esac
    case "$prev_wg" in 0|1) settings put secure wake_gesture_enabled "$prev_wg" </dev/null >/dev/null 2>&1 ;; esac
    rm -f "$POCKET_PREV"
  fi
}

load_cfg

case "$1" in
  apply)
    mode=${2:-live}
    capture_stock_originals
    apply_sensor_fix
    apply_powerhint "$mode"
    apply_core_ctl
    apply_vm_cached
    apply_fast_doze
    apply_pocket_wake
    echo "applied mode=$mode"
    ;;
  save)
    [ "$#" -ge 9 ] || fail "Expected 8 settings arguments"
    for b in "$2" "$3" "$4" "$5" "$6" "$7"; do
      case "$b" in 0|1) ;; *) fail "Invalid toggle value: $b" ;; esac
    done
    case "$8" in ''|*[!0-9]*) fail "MAX_CACHED must be numeric" ;; esac
    [ "$8" -ge 16 ] && [ "$8" -le 1024 ] || fail "MAX_CACHED must be between 16 and 1024"
    case "$9" in ''|*[!0-9]*) fail "SWAPPINESS must be numeric" ;; esac
    [ "$9" -ge 0 ] && [ "$9" -le 200 ] || fail "SWAPPINESS must be between 0 and 200"

    umask 077
    cat <<EOF > "$CFG.tmp" && mv -f "$CFG.tmp" "$CFG" || fail "Failed to save config"
FIX_SENSOR_NOTIFIER=$2
OPT_POWERHINT=$3
OPT_CORE_CTL=$4
OPT_VM_CACHED=$5
OPT_FAST_DOZE=$6
OPT_POCKET_WAKE=$7
MAX_CACHED=$8
SWAPPINESS=$9
EOF
    load_cfg
    capture_stock_originals
    apply_sensor_fix
    apply_powerhint force
    apply_core_ctl
    apply_vm_cached
    apply_fast_doze
    apply_pocket_wake
    echo "saved"
    ;;
  restore-all)
    FIX_SENSOR_NOTIFIER=0
    OPT_POWERHINT=0
    OPT_CORE_CTL=0
    OPT_VM_CACHED=0
    OPT_FAST_DOZE=0
    OPT_POCKET_WAKE=0
    apply_sensor_fix
    apply_powerhint force
    apply_core_ctl
    apply_vm_cached
    apply_fast_doze
    apply_pocket_wake
    echo "restored"
    ;;
  status)
    sn_mounted=0; is_mounted /vendor/bin/sensor-notifier && sn_mounted=1
    ph_mounted=0; is_mounted /vendor/etc/powerhint.json && ph_mounted=1
    sn_svc=$(getprop init.svc.vendor.sensor-notifier)
    ph_svc=$(getprop init.svc.vendor.power-hal-aidl)
    p0_min=$(cat /sys/devices/system/cpu/cpufreq/policy0/scaling_min_freq 2>/dev/null)
    gold_min=$(cat /sys/devices/system/cpu/cpu3/core_ctl/min_cpus 2>/dev/null)
    gold_act=$(cat /sys/devices/system/cpu/cpu3/core_ctl/active_cpus 2>/dev/null)
    cur_swap=$(cat /proc/sys/vm/swappiness 2>/dev/null)
    cur_cached=$(dumpsys activity settings </dev/null 2>/dev/null | awk -F= '/CUR_MAX_CACHED_PROCESSES/ {gsub(/[[:space:]]/, "", $2); print $2; exit}')
    printf 'fix_sensor_notifier=%s\nopt_powerhint=%s\nopt_core_ctl=%s\nopt_vm_cached=%s\nopt_fast_doze=%s\nopt_pocket_wake=%s\nmax_cached=%s\nswappiness=%s\nsn_mounted=%s\nph_mounted=%s\nsn_svc=%s\nph_svc=%s\np0_min=%s\ngold_min=%s\ngold_act=%s\ncur_swap=%s\ncur_cached=%s\n' \
      "$FIX_SENSOR_NOTIFIER" "$OPT_POWERHINT" "$OPT_CORE_CTL" "$OPT_VM_CACHED" "$OPT_FAST_DOZE" "$OPT_POCKET_WAKE" \
      "$MAX_CACHED" "$SWAPPINESS" "$sn_mounted" "$ph_mounted" "${sn_svc:-unknown}" "${ph_svc:-unknown}" \
      "${p0_min:-0}" "${gold_min:-0}" "${gold_act:-0}" "${cur_swap:-0}" "${cur_cached:-$MAX_CACHED}"
    ;;
  summary)
    sn_mounted=0; is_mounted /vendor/bin/sensor-notifier && sn_mounted=1
    ph_mounted=0; is_mounted /vendor/etc/powerhint.json && ph_mounted=1
    cached=$(dumpsys activity settings </dev/null 2>/dev/null | awk -F= '/CUR_MAX_CACHED_PROCESSES/ {gsub(/[[:space:]]/, "", $2); print $2; exit}')
    echo "PowerHAL        : $(getprop init.svc.vendor.power-hal-aidl) (optimized=$ph_mounted)"
    echo "SensorNotifier  : $(getprop init.svc.vendor.sensor-notifier) (spin-patched=$sn_mounted)"
    echo "Little MinFreq  : $(cat /sys/devices/system/cpu/cpufreq/policy0/scaling_min_freq 2>/dev/null) kHz"
    echo "Gold CoreCtl    : min=$(cat /sys/devices/system/cpu/cpu3/core_ctl/min_cpus 2>/dev/null) / active=$(cat /sys/devices/system/cpu/cpu3/core_ctl/active_cpus 2>/dev/null)"
    echo "VM Swappiness   : $(cat /proc/sys/vm/swappiness 2>/dev/null)"
    echo "Max Cached Apps : ${cached:-$MAX_CACHED}"
    ;;
  *)
    fail "Usage: $0 {apply|save|restore-all|status|summary}"
    ;;
esac
