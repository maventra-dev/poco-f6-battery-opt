// src/PowerPatcher.java — Dynamic AArch64 sensor-notifier & libperfmgr powerhint.json patcher
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class PowerPatcher {

    private PowerPatcher() {}

    public static void main(String[] args) {
        if (args.length < 1) {
            System.err.println("Usage: PowerPatcher <patch-sensor|patch-powerhint|self-test> ...");
            System.exit(1);
        }
        try {
            switch (args[0]) {
                case "patch-sensor":
                    if (args.length < 3) {
                        System.err.println("Usage: PowerPatcher patch-sensor <in-elf> <out-elf>");
                        System.exit(1);
                    }
                    String res = patchSensorNotifier(new File(args[1]), new File(args[2]));
                    System.out.println(res);
                    break;
                case "patch-powerhint":
                    if (args.length < 3) {
                        System.err.println("Usage: PowerPatcher patch-powerhint <in-json> <out-json>");
                        System.exit(1);
                    }
                    String pres = patchPowerhint(new File(args[1]), new File(args[2]));
                    System.out.println(pres);
                    break;
                case "self-test":
                    System.out.println("ok");
                    break;
                default:
                    System.err.println("Unknown command: " + args[0]);
                    System.exit(1);
            }
        } catch (Throwable t) {
            System.err.println("ERR: " + t.getMessage());
            t.printStackTrace(System.err);
            System.exit(2);
        }
    }

    /**
     * Dynamically locates and fixes the LineageOS/AOSP Xiaomi NonUiNotifier.cpp C++ short-circuit bug:
     *   if (readBool(fd0) || readBool(fd1) || readBool(fd2))
     * When fd0 (fod_longpress_gesture_enabled) is '1', short-circuit '||' skips readBool(fd1) and readBool(fd2),
     * leaving sysfs POLLPRI uncleared forever on fd1/fd2 so poll() spins at 100% CPU + HwBinder IPCs.
     * Replaces short-circuit branches with bitwise '|' across all 3 readBool() calls.
     */
    private static String patchSensorNotifier(File inFile, File outFile) throws IOException {
        byte[] data = readAllBytes(inFile);
        if (data.length < 64 || data[0] != 0x7f || data[1] != 'E' || data[2] != 'L' || data[3] != 'F') {
            throw new IOException("Not a valid ELF binary: " + inFile);
        }
        if ((data[4] & 0xff) != 2 || (data[5] & 0xff) != 1) {
            throw new IOException("Expected 64-bit little-endian ELF");
        }
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int machine = buf.getShort(0x12) & 0xffff;
        if (machine != 183) { // EM_AARCH64 = 183
            throw new IOException("Expected EM_AARCH64 (183), got " + machine);
        }

        long phoff = buf.getLong(0x20);
        int phentsize = buf.getShort(0x36) & 0xffff;
        int phnum = buf.getShort(0x38) & 0xffff;

        int patchedCount = 0;
        int alreadyCount = 0;

        for (int s = 0; s < phnum; s++) {
            int p = (int) (phoff + (long) s * phentsize);
            int pType = buf.getInt(p);
            int pFlags = buf.getInt(p + 4);
            long pOffset = buf.getLong(p + 8);
            long pVaddr = buf.getLong(p + 16);
            long pFilesz = buf.getLong(p + 32);

            if (pType != 1 || (pFlags & 1) == 0) continue; // PT_LOAD & PF_X
            int start = (int) pOffset;
            int end = (int) Math.min(data.length - 44, pOffset + pFilesz - 44);

            for (int off = start; off <= end; off += 4) {
                long pc = pVaddr + (off - pOffset);
                int i0 = buf.getInt(off);
                // ldr w0, [xRn] -> 0xb9400000 | (rn << 5)
                if ((i0 & 0xfffffc1f) != 0xb9400000) continue;
                int rn = (i0 >>> 5) & 0x1f;

                int i1 = buf.getInt(off + 4);
                int i3 = buf.getInt(off + 12);
                int i4 = buf.getInt(off + 16);
                int i6 = buf.getInt(off + 24);
                int i7 = buf.getInt(off + 28);

                if (i3 != (0xb9400800 | (rn << 5))) continue; // ldr w0, [xRn, #8]
                if (i6 != (0xb9401000 | (rn << 5))) continue; // ldr w0, [xRn, #16]
                if ((i1 & 0xfc000000) != 0x94000000) continue; // bl readBool
                if ((i4 & 0xfc000000) != 0x94000000) continue;
                if ((i7 & 0xfc000000) != 0x94000000) continue;

                long target1 = (pc + 4) + signExtend(i1 & 0x03ffffff, 26) * 4L;
                long target4 = (pc + 16) + signExtend(i4 & 0x03ffffff, 26) * 4L;
                long target7 = (pc + 28) + signExtend(i7 & 0x03ffffff, 26) * 4L;
                if (target1 != target4 || target1 != target7) continue;

                int i2 = buf.getInt(off + 8);
                int i5 = buf.getInt(off + 20);
                int i8 = buf.getInt(off + 32);
                int i9 = buf.getInt(off + 36);

                // Check if already patched by us: mov wReg, w0 (0x2a0003e0 | reg)
                if ((i2 & 0xffffffe0) == 0x2a0003e0 && (i9 & 0xff000000) == 0x34000000) {
                    alreadyCount++;
                    continue;
                }

                // Unpatched pattern:
                // i2: tbnz w0, #0, enableAddr (0x37000000 | imm14<<5)
                // i5: tbnz w0, #0, enableAddr
                // i8: tbz  w0, #0, disableAddr (0x36000000 | imm14<<5)
                if ((i2 & 0xfff8001f) != 0x37000000) continue;
                if ((i5 & 0xfff8001f) != 0x37000000) continue;
                if ((i8 & 0xfff8001f) != 0x36000000) continue;

                long enable2 = (pc + 8) + signExtend((i2 >>> 5) & 0x3fff, 14) * 4L;
                long enable5 = (pc + 20) + signExtend((i5 >>> 5) & 0x3fff, 14) * 4L;
                long disable8 = (pc + 32) + signExtend((i8 >>> 5) & 0x3fff, 14) * 4L;
                if (enable2 != enable5) continue;

                // Ensure i9 is nop (0xd503201f) and enable2 lands right at pc + 40
                if (i9 != 0xd503201f || enable2 != pc + 40) continue;

                // Pick a safe callee-saved register (w25..w27) not equal to rn and overwritten before read
                int scratchReg = pickSafeCalleeSavedReg(buf, start, (int) (pOffset + pFilesz), pOffset, pVaddr, enable2, disable8, rn);
                if (scratchReg < 0) {
                    throw new IOException("No safe callee-saved scratch register verified at 0x" + Long.toHexString(pc));
                }

                long relDisableWords = (disable8 - (pc + 36)) / 4L;
                if (relDisableWords < -(1 << 18) || relDisableWords >= (1 << 18)) {
                    throw new IOException("cbz branch displacement out of range");
                }

                int movWregW0 = 0x2a0003e0 | scratchReg; // orr wReg, wzr, w0
                int orrWregW0 = 0x2a000000 | (scratchReg << 5) | scratchReg; // orr wReg, wReg, w0
                int cbzWregDisable = 0x34000000 | (((int) relDisableWords & 0x7ffff) << 5) | scratchReg;

                buf.putInt(off + 8, movWregW0);
                buf.putInt(off + 20, orrWregW0);
                buf.putInt(off + 32, orrWregW0);
                buf.putInt(off + 36, cbzWregDisable);
                patchedCount++;
            }
        }

        if (patchedCount == 0 && alreadyCount == 0) {
            return "NO_MATCH";
        }
        writeAtomic(outFile, data);
        return patchedCount > 0 ? "PATCHED:" + patchedCount : "ALREADY_PATCHED";
    }

    private static int pickSafeCalleeSavedReg(ByteBuffer buf, int segStart, int segEnd, long pOffset, long pVaddr,
                                              long enableVa, long disableVa, int rn) {
        int[] candidates = {25, 26, 27, 24};
        for (int reg : candidates) {
            if (reg == rn) continue;
            if (isOverwrittenBeforeRead(buf, segStart, segEnd, pOffset, pVaddr, enableVa, reg)
                    && isOverwrittenBeforeRead(buf, segStart, segEnd, pOffset, pVaddr, disableVa, reg)) {
                return reg;
            }
        }
        return -1;
    }

    private static boolean isOverwrittenBeforeRead(ByteBuffer buf, int segStart, int segEnd, long pOffset, long pVaddr,
                                                   long startVa, int reg) {
        int off = (int) (pOffset + (startVa - pVaddr));
        for (int k = 0; k < 20 && off + k * 4 + 4 <= segEnd && off + k * 4 >= segStart; k++) {
            int insn = buf.getInt(off + k * 4);
            // Check common load/mov writes to wReg/xReg where Rd == reg and Rn != reg:
            // LDR Wt/Xt, [Xn, #imm] (unsigned offset): (insn & 0xbfc00000) == 0xb9400000
            if ((insn & 0xbfc00000) == 0xb9400000) {
                int rd = insn & 0x1f;
                int base = (insn >>> 5) & 0x1f;
                if (base == reg) return false;
                if (rd == reg) return true;
            }
            // MOVZ/ORR-mov to Wt/Xt
            if ((insn & 0x7f800000) == 0x52800000 && (insn & 0x1f) == reg) {
                return true;
            }
        }
        return false;
    }

    private static long signExtend(int val, int bits) {
        int shift = 32 - bits;
        return (val << shift) >> shift;
    }

    /**
     * Dynamically optimizes LineageOS/AOSP libperfmgr powerhint.json while strictly validating
     * every Action Value against the device's own Nodes table.
     */
    private static String patchPowerhint(File inFile, File outFile) throws Exception {
        String raw = new String(readAllBytes(inFile), StandardCharsets.UTF_8);
        JSONObject root = new JSONObject(raw);
        JSONArray nodes = root.getJSONArray("Nodes");

        Map<String, JSONObject> nodeMap = new HashMap<>();
        Map<String, List<String>> nodeValues = new HashMap<>();

        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.getJSONObject(i);
            String name = n.getString("Name");
            nodeMap.put(name, n);
            JSONArray vals = n.getJSONArray("Values");
            List<String> list = new ArrayList<>(vals.length());
            for (int j = 0; j < vals.length(); j++) {
                list.add(vals.getString(j));
            }
            nodeValues.put(name, list);
        }

        // 1. Unlock hardware lower idle frequencies on policy0 (Little cluster)
        List<Long> hwLittleFreqs = readAvailableFreqs("/sys/devices/system/cpu/cpufreq/policy0/scaling_available_frequencies");
        if (!hwLittleFreqs.isEmpty()) {
            Collections.sort(hwLittleFreqs, Collections.reverseOrder());
            for (String nm : new String[]{"CPULittleClusterMaxFreq", "CPULittleClusterMinFreq"}) {
                JSONObject node = nodeMap.get(nm);
                List<String> vals = nodeValues.get(nm);
                if (node != null && vals != null && !vals.isEmpty()) {
                    long currentLowest = parseLongSafe(vals.get(vals.size() - 1), Long.MAX_VALUE);
                    for (long f : hwLittleFreqs) {
                        String fs = String.valueOf(f);
                        if (f < currentLowest && !vals.contains(fs)) {
                            vals.add(fs);
                            node.getJSONArray("Values").put(fs);
                        }
                    }
                }
            }
        }

        // 2. Unlock deep C3 / Cluster Rail-PC in PMQoSCpuDmaLatency (default >= 20000 us)
        JSONObject pmqos = nodeMap.get("PMQoSCpuDmaLatency");
        if (pmqos != null) {
            JSONArray newPmqos = new JSONArray();
            newPmqos.put("44");
            newPmqos.put("67");
            newPmqos.put("20000");
            pmqos.put("Values", newPmqos);
            pmqos.put("DefaultIndex", 2);
            List<String> list = new ArrayList<>();
            list.add("44");
            list.add("67");
            list.add("20000");
            nodeValues.put("PMQoSCpuDmaLatency", list);
        }

        // 3. Rebuild Actions cleanly, preserving untouched hints and tuning battery-critical hints
        Set<String> replacedHints = new HashSet<>();
        Collections.addAll(replacedHints,
                "INTERACTION", "LAUNCH", "EXPENSIVE_RENDERING", "FP_BOOST", "DISPLAY_UPDATE_IMMINENT", "DEVICE_IDLE");

        JSONArray oldActions = root.getJSONArray("Actions");
        JSONArray newActions = new JSONArray();
        for (int i = 0; i < oldActions.length(); i++) {
            JSONObject a = oldActions.getJSONObject(i);
            String hint = a.optString("PowerHint", "");
            if (!replacedHints.contains(hint)) {
                newActions.put(a);
            }
        }

        // INTERACTION: finite 160ms smooth 90/120Hz floors (eliminates Duration:0 infinite locks)
        addActionIfNodeExists(newActions, nodeValues, "INTERACTION", "CPULittleClusterMinFreq", 160, 1113600L);
        addActionIfNodeExists(newActions, nodeValues, "INTERACTION", "CPUBigClusterMinFreq", 160, 1190400L);
        addActionIfNodeExists(newActions, nodeValues, "INTERACTION", "CPUBigPlusClusterMinFreq", 160, 960000L);
        addActionIfNodeExists(newActions, nodeValues, "INTERACTION", "UclampTAMin", 160, 30L);
        addActionExactIfValid(newActions, nodeValues, "INTERACTION", "UclampTALatency", 160, "1");
        addActionIfNodeExists(newActions, nodeValues, "INTERACTION", "SchedBusyHystNs", 160, 3000000L);
        addActionIfNodeExists(newActions, nodeValues, "INTERACTION", "SchedBusyHystEnableCPUs", 160, 15L);
        addActionIfNodeExists(newActions, nodeValues, "INTERACTION", "CPUBWMinFreq", 160, 1555000L);
        addActionIfNodeExists(newActions, nodeValues, "INTERACTION", "L3MinFreq", 160, 902400L);

        // LAUNCH: 1200ms responsive cold-start (down from 3000ms)
        addActionIfNodeExists(newActions, nodeValues, "LAUNCH", "PMQoSCpuDmaLatency", 800, 67L);
        addActionIfNodeExists(newActions, nodeValues, "LAUNCH", "CPUBigClusterMinFreq", 1200, 2073600L);
        addActionIfNodeExists(newActions, nodeValues, "LAUNCH", "CPULittleClusterMinFreq", 1200, 1593600L);
        addActionIfNodeExists(newActions, nodeValues, "LAUNCH", "CPUBigPlusClusterMinFreq", 1200, 2457600L);
        addActionIfNodeExists(newActions, nodeValues, "LAUNCH", "UclampTAMin", 1200, 50L);
        addActionIfNodeExists(newActions, nodeValues, "LAUNCH", "UclampFGMin", 1200, 50L);
        addActionExactIfValid(newActions, nodeValues, "LAUNCH", "CPUBWHystTriggerCount", 1200, "0");
        addActionExactIfValid(newActions, nodeValues, "LAUNCH", "CPUBWHystLength", 1200, "0");
        addActionExactIfValid(newActions, nodeValues, "LAUNCH", "CPUBWHistMemory", 1200, "0");
        addActionIfNodeExists(newActions, nodeValues, "LAUNCH", "CPUBWMinFreq", 1200, 3187000L);
        addActionIfNodeExists(newActions, nodeValues, "LAUNCH", "L3MinFreq", 1200, 1497600L);
        addActionIfNodeExists(newActions, nodeValues, "LAUNCH", "GPUIdleTimer", 1200, 10000L);

        // EXPENSIVE_RENDERING: efficient sustained floors while governors scale freely under real load
        addActionExactIfValid(newActions, nodeValues, "EXPENSIVE_RENDERING", "PowerHALRenderingState", 0, "EXPENSIVE_RENDERING");
        addActionIfNodeExists(newActions, nodeValues, "EXPENSIVE_RENDERING", "GPUMinFreq", 0, 353000000L);
        addActionIfNodeExists(newActions, nodeValues, "EXPENSIVE_RENDERING", "CPUBigClusterMinFreq", 0, 1286400L);
        addActionIfNodeExists(newActions, nodeValues, "EXPENSIVE_RENDERING", "CPUBigPlusClusterMinFreq", 0, 1209600L);
        addActionIfNodeExists(newActions, nodeValues, "EXPENSIVE_RENDERING", "CPULittleClusterMinFreq", 0, 1017600L);
        addActionIfNodeExists(newActions, nodeValues, "EXPENSIVE_RENDERING", "L3MinFreq", 0, 902400L);
        addActionIfNodeExists(newActions, nodeValues, "EXPENSIVE_RENDERING", "CPUBWMinFreq", 0, 1555000L);
        JSONObject endHint = new JSONObject();
        endHint.put("PowerHint", "EXPENSIVE_RENDERING");
        endHint.put("Type", "EndHint");
        endHint.put("Value", "INTERACTION");
        newActions.put(endHint);

        // FP_BOOST: 800ms fast fingerprint unlock (down from 3000ms)
        addActionExactIfValid(newActions, nodeValues, "FP_BOOST", "CPUBigPlusClusterMaxFreq", 800, "9999999");
        addActionIfNodeExists(newActions, nodeValues, "FP_BOOST", "CPUBigPlusClusterMinFreq", 800, 2457600L);

        // DISPLAY_UPDATE_IMMINENT: 30ms gentle wake floor (eliminates 80ms 2.15GHz Prime + 500MHz GPU lock)
        addActionIfNodeExists(newActions, nodeValues, "DISPLAY_UPDATE_IMMINENT", "CPUBigClusterMinFreq", 30, 940800L);
        addActionIfNodeExists(newActions, nodeValues, "DISPLAY_UPDATE_IMMINENT", "CPULittleClusterMinFreq", 30, 902400L);
        addActionIfNodeExists(newActions, nodeValues, "DISPLAY_UPDATE_IMMINENT", "CPUBWMinFreq", 30, 768000L);
        addActionIfNodeExists(newActions, nodeValues, "DISPLAY_UPDATE_IMMINENT", "L3MinFreq", 30, 614400L);

        // DEVICE_IDLE: true lowest hardware floors
        addActionLowestIfNodeExists(newActions, nodeValues, "DEVICE_IDLE", "CPUBigPlusClusterMinFreq", 0);
        addActionLowestIfNodeExists(newActions, nodeValues, "DEVICE_IDLE", "CPUBigClusterMinFreq", 0);
        addActionLowestIfNodeExists(newActions, nodeValues, "DEVICE_IDLE", "CPULittleClusterMinFreq", 0);
        addActionLowestIfNodeExists(newActions, nodeValues, "DEVICE_IDLE", "GPUMinFreq", 0);
        addActionExactIfValid(newActions, nodeValues, "DEVICE_IDLE", "UclampTAMin", 0, "0");
        addActionExactIfValid(newActions, nodeValues, "DEVICE_IDLE", "UclampFGMin", 0, "0");

        root.put("Actions", newActions);

        JSONArray adpf = root.optJSONArray("AdpfConfig");
        if (adpf != null) {
            for (int i = 0; i < adpf.length(); i++) {
                JSONObject c = adpf.getJSONObject(i);
                if (c.has("UclampMin_Init") && c.optInt("UclampMin_Init", 0) > 100) {
                    c.put("UclampMin_Init", 100);
                }
            }
        }

        // Final strict validation: every Action Node + Value must exist in Nodes
        for (int i = 0; i < newActions.length(); i++) {
            JSONObject a = newActions.getJSONObject(i);
            if ("EndHint".equals(a.optString("Type", ""))) continue;
            String nd = a.getString("Node");
            String val = a.getString("Value");
            List<String> valid = nodeValues.get(nd);
            if (valid == null || !valid.contains(val)) {
                throw new IOException("Schema validation failed for " + nd + "=" + val);
            }
        }

        byte[] outBytes = (root.toString(2) + "\n").getBytes(StandardCharsets.UTF_8);
        writeAtomic(outFile, outBytes);
        return "OPTIMIZED:" + newActions.length();
    }

    private static void addActionIfNodeExists(JSONArray actions, Map<String, List<String>> nodeValues,
                                              String hint, String node, int duration, long targetVal) throws Exception {
        List<String> vals = nodeValues.get(node);
        if (vals == null || vals.isEmpty()) return;
        String chosen = pickClosestNumeric(vals, targetVal);
        if (chosen == null) return;
        JSONObject a = new JSONObject();
        a.put("PowerHint", hint);
        a.put("Node", node);
        a.put("Duration", duration);
        a.put("Value", chosen);
        actions.put(a);
    }

    private static void addActionLowestIfNodeExists(JSONArray actions, Map<String, List<String>> nodeValues,
                                                    String hint, String node, int duration) throws Exception {
        List<String> vals = nodeValues.get(node);
        if (vals == null || vals.isEmpty()) return;
        String lowest = null;
        long minNum = Long.MAX_VALUE;
        for (String v : vals) {
            long n = parseLongSafe(v, Long.MAX_VALUE);
            if (n < minNum) {
                minNum = n;
                lowest = v;
            }
        }
        if (lowest == null) return;
        JSONObject a = new JSONObject();
        a.put("PowerHint", hint);
        a.put("Node", node);
        a.put("Duration", duration);
        a.put("Value", lowest);
        actions.put(a);
    }

    private static void addActionExactIfValid(JSONArray actions, Map<String, List<String>> nodeValues,
                                              String hint, String node, int duration, String exact) throws Exception {
        List<String> vals = nodeValues.get(node);
        if (vals == null || !vals.contains(exact)) return;
        JSONObject a = new JSONObject();
        a.put("PowerHint", hint);
        a.put("Node", node);
        a.put("Duration", duration);
        a.put("Value", exact);
        actions.put(a);
    }

    private static String pickClosestNumeric(List<String> vals, long target) {
        String best = null;
        long bestDiff = Long.MAX_VALUE;
        for (String v : vals) {
            long n = parseLongSafe(v, Long.MIN_VALUE);
            if (n == Long.MIN_VALUE) continue;
            long diff = Math.abs(n - target);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = v;
            }
        }
        return best;
    }

    private static long parseLongSafe(String s, long fallback) {
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static List<Long> readAvailableFreqs(String path) {
        List<Long> res = new ArrayList<>();
        File f = new File(path);
        if (!f.isFile()) return res;
        try {
            String txt = new String(readAllBytes(f), StandardCharsets.UTF_8);
            for (String tok : txt.trim().split("\\s+")) {
                if (!tok.isEmpty()) {
                    long v = parseLongSafe(tok, -1L);
                    if (v > 0) res.add(v);
                }
            }
        } catch (IOException ignored) {}
        return res;
    }

    private static byte[] readAllBytes(File f) throws IOException {
        try (FileInputStream fis = new FileInputStream(f);
             ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.max(1024, f.length()))) {
            byte[] buf = new byte[8192];
            int r;
            while ((r = fis.read(buf)) != -1) {
                bos.write(buf, 0, r);
            }
            return bos.toByteArray();
        }
    }

    private static void writeAtomic(File out, byte[] data) throws IOException {
        File parent = out.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(out.getAbsolutePath() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(data);
            fos.getFD().sync();
        }
        if (!tmp.renameTo(out)) {
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(data);
                fos.getFD().sync();
            }
            tmp.delete();
        }
    }
}
