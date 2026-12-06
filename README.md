# POCO F6 PowerHAL, Sensor & Doze Optimizer

Universal **KernelSU / KernelSU Next / APatch / Magisk** battery & CPU optimization suite designed for **Xiaomi POCO F6 / Redmi Turbo 3 (`peridot`, Snapdragon 8s Gen 3 `SM8635`)** running LineageOS / AOSP-based ROMs (AxionAOSP, LineageOS, crDroid, Evolution X, ArrowOS, Paranoid Android, PixelOS, etc.).

Zero proprietary blobs in Git: includes an on-device **dynamic AArch64 ELF + `libperfmgr` JSON patcher (`PowerPatcher.java`)** that automatically adapts to your installed ROM version and survives OTA updates.

---

## Features (English)

1. **Fixes `sensor-notifier` 100% CPU `HwBinder` Infinite Spin Bug:**
   - In `device/xiaomi/peridot/sensors/notifiers/NonUiNotifier.cpp`, `poll()` watches three `sysfs` nodes (`fod_longpress_gesture_enabled`, `gesture_single_tap_enabled`, `gesture_double_tap_enabled`) with `POLLPRI`, then evaluates `if (readBool(fd0) || readBool(fd1) || readBool(fd2))`.
   - When Fingerprint-on-Display (`fd0 = 1`) is enabled, C++ `||` short-circuits over `readBool(fd1)` and `readBool(fd2)`. Because Linux `kernfs` only clears pending `POLLPRI` when `read()` is called on each FD, `poll()` returns immediately without blocking and hammers `system_server` (`HidlSensorManager`) tens of thousands of times per second — burning **100% of a CPU core 24/7 (`>2,000 mAh` per charge)**.
   - `PowerPatcher` dynamically locates the 9-instruction AArch64 short-circuit block in your ROM's `/vendor/bin/sensor-notifier` and rewrites `||` to bitwise `|` across all 3 FDs — dropping idle CPU usage from **100% -> 0.00%** while preserving FOD and Double-Tap to Wake.
2. **Dynamic `libperfmgr` PowerHAL (`powerhint.json`) Optimization:**
   - **Unlocks `364.8 MHz` Little Cluster Floor:** Appends missing hardware frequencies (`441600`, `364800` kHz) from `policy0/scaling_available_frequencies` so Cortex-A520 cores drop to `364.8 MHz` instead of staying pinned at `595.2 MHz`.
   - **Unlocks Deep C3 & Cluster Rail Power Collapse:** Raises default `PMQoSCpuDmaLatency` from `67 µs` (which blocked `1150–1850 µs` C3/Rail-PC states) to `20000 µs` (`20 ms`).
   - **Fixes Indefinite `INTERACTION` (`Duration: 0`) & Frame Boost Spikes:** Replaces `Duration: 0` touch locks with crisp `160 ms` 90/120Hz floors, tones down `DISPLAY_UPDATE_IMMINENT` (`80 ms` `2.15 GHz` Prime + `500 MHz` GPU on every frame -> `30 ms` light floor), and trims `LAUNCH` / `FP_BOOST` from `3000 ms` to `1200 / 800 ms`. Every `(Node, Value)` pair is schema-validated against the ROM's own `Nodes` table.
3. **Gold Cluster `core_ctl` & WALT Tuning:**
   - Lowers Cortex-A720 (`cpu3..cpu6`) `core_ctl/min_cpus` from `3` to `1` at idle and disables redundant `walt/input_boost_ms`.
4. **Cached Process Limit & ZRAM/VM Tuning:**
   - Reduces `max_cached_processes` from `1024` to `64` (configurable in WebUI) and tunes `vm.swappiness=60` (for 12 GB LPDDR5X RAM), `dirty_background_ratio=5`, `dirty_ratio=15`, and `vfs_cache_pressure=80`.
5. **Fast Deep Doze & Zero-Sensor-Wakelock Standby:**
   - Enters Light Doze in `30s` and Deep Doze in `5m` (vs. `60m` stock) with `sensing_to=0,locating_to=0` (eliminating `AnyMotionDetector` wakelocks while keeping push notifications, calls, and Double-Tap to Wake 100% active).
6. **Built-in Bilingual WebUI (EN / TR):** Toggle any subsystem live without rebooting or restore stock values in one tap.

### Installation
1. Download `poco-f6-battery-opt-v1.2.0.zip` from [Releases](https://github.com/maventra-dev/poco-f6-battery-opt/releases).
2. Flash in **KernelSU**, **KernelSU Next**, **APatch**, or **Magisk** and reboot (or tap **Action** / open **WebUI** to apply immediately).

---

## Özellikler (Türkçe)

1. **`sensor-notifier` %100 CPU `HwBinder` Sonsuz Döngü Onarımı:**
   - LineageOS / AOSP tabanlı POCO F6 (`peridot`) ROM'larında `NonUiNotifier.cpp` içindeki `readBool(fd0) || readBool(fd1) || readBool(fd2)` kısa-devre (`||`) hatası yüzünden ekran altı parmak izi açıkken diğer `sysfs` dosyalarının `POLLPRI` bayrağı temizlenmez; servis saniyede on binlerce kez `system_server` ile haberleşip tek çekirdeği **7/24 %100 yükte** tutar.
   - Modül, cihazdaki mevcut `/vendor/bin/sensor-notifier` dosyasını dinamik olarak tarayıp bitwise `|` ile onarır: parmak izi ve çift dokunmayla uyanma korunurken boşta CPU tüketimi **`%100 -> %0.00`** seviyesine iner ve ROM güncellemelerine (OTA) tam uyumludur.
2. **Dinamik PowerHAL (`powerhint.json`) Optimizasyonu:**
   - Little (3× A520) kümesinde **`364.8 MHz`** taban frekansını açar (`595.2 MHz` kilidini kaldırır).
   - Derin C3 / Rail Power Collapse uyku modları için `PMQoSCpuDmaLatency` varsayılanını `67 µs -> 20000 µs` yapar.
   - `INTERACTION` içindeki `Duration: 0` takılmalarını ve her ekran karesinde `2.15 GHz` + `500 MHz` GPU basan `DISPLAY_UPDATE_IMMINENT` aşırı boostlarını dengeler.
3. **Gold `core_ctl`, Önbellek Uygulama (`64`), ZRAM (`swappiness=60`) ve Hızlı Deep Doze (`5 dk`):**
   - Boşta açık tutulan Gold çekirdek sayısını `3 -> 1` yapar, arka plan önbellek uygulama sınırını `1024 -> 64` seviyesine çeker ve bildirimleri bozmadan 5 dakikada derin Doze uykusuna geçer.
4. **Çift Dilli WebUI (TR / EN):** KernelSU Next / APatch içinden canlı frekans/servis durumunu izleyin, istediğiniz ayarı yeniden başlatmadan açıp kapatın veya tek dokunuşla stok değerlere dönün.

## License
MIT
