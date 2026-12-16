package com.aissistant.app;

import android.content.Context;

/**
 * Device hygiene: the assistant is allowed to use heavy tooling (frida, hook scripts, adb tricks)
 * while a task runs, but it must never leave the phone in a state that trips other apps' tamper
 * detection. An anti-tamper SDK sees a running frida-server, its default port 27042, a permissive
 * kernel, or leftover artefacts - and then a banking / HR / game app refuses to start with
 * "suspicious activity detected in the OS".
 *
 * clean() is called automatically at the end of every run; scan() explains the current state.
 *
 * Locale rule: the shell scripts emit locale-neutral markers (AISS-*, ##SECTION) and every
 * user-visible sentence is resolved here through R.string, so the triage follows the app language
 * instead of being hardcoded to one language.
 */
public final class Hygiene {

    /** clean() markers */
    static final String M_SELINUX_RESTORED = "AISS-SELINUX-RESTORED";
    static final String M_SKIP_PID = "AISS-SKIP-PID";
    static final String M_KILLED_PID = "AISS-KILLED-PID";
    static final String M_STATE_CLEAN = "AISS-STATE-CLEAN";
    static final String M_STATE_RESIDUE = "AISS-STATE-RESIDUE";

    /** scan() section markers */
    static final String S_FRIDA = "##FRIDA";
    static final String S_PORTS = "##PORTS";
    static final String S_SELINUX = "##SELINUX";
    static final String S_DEVOPTS = "##DEVOPTS";
    static final String S_MOCK = "##MOCK";
    static final String S_PROPS = "##PROPS";
    static final String S_SU = "##SU";
    static final String S_BINARIES = "##BINARIES";
    static final String S_MOUNT = "##MOUNT";

    private Hygiene() { }

    /** kill hooking servers, delete their binaries, restore SELinux - never touches /data/adb */
    static String clean() {
        if (!Boolean.TRUE.equals(RootShell.state())) return "";
        String out = RootShell.run(cleanCmd(), 30);
        return out == null ? "" : out.trim();
    }

    /**
     * The shell reports facts, never prose: counters stay as `key: value`, and each state change
     * is one AISS-* marker that {@link #describeClean} turns into the app's language.
     */
    public static String cleanCmd() {
        return com.aissistant.core.NativeCore.callString("platform.hygiene", "cleanCmd");
    }

    /** did that cleanup actually kill something? (marker-based, so it survives any language) */
    public static boolean cleanFoundSomething(String cleanOutput) {
        if (cleanOutput == null) return false;
        return com.aissistant.core.NativeCore.callBoolean(
                "platform.hygiene", "cleanFoundSomething", cleanOutput);
    }

    /** the runtime line shown to the user: scripts emit markers, the language comes from resources */
    static String describeClean(Context ctx, String cleanOutput) {
        if (cleanOutput == null || cleanOutput.isEmpty()) return "";
        String out = cleanOutput.trim();
        if (out.contains(M_SELINUX_RESTORED)) {
            out = out.replace(M_SELINUX_RESTORED, ctx.getString(R.string.hygiene_selinux_restored));
        }
        if (out.contains(M_STATE_CLEAN)) {
            out = out.replace(M_STATE_CLEAN, ctx.getString(R.string.hygiene_state_clean));
        }
        if (out.contains(M_STATE_RESIDUE)) {
            out = out.replace(M_STATE_RESIDUE, ctx.getString(R.string.hygiene_state_residue));
        }
        out = mapPrefixedLines(ctx, out, M_SKIP_PID, R.string.hygiene_skip_module, 1);
        out = mapPrefixedLines(ctx, out, M_KILLED_PID, R.string.hygiene_hook_killed, 2);
        return out.replace("\n", " \u00b7 ");
    }

    /** "AISS-KILLED-PID 42 /path" -> "hook-port listener stopped: pid 42 (/path)" */
    private static String mapPrefixedLines(Context ctx, String text, String marker, int resId, int args) {
        StringBuilder out = new StringBuilder();
        for (String line : text.split("\n", -1)) {
            String value = line.trim();
            if (!value.startsWith(marker)) {
                out.append(line).append('\n');
                continue;
            }
            String[] parts = value.substring(marker.length()).trim().split("\\s+");
            String pid = parts.length > 0 ? parts[0] : "?";
            if (args == 2) {
                String exe = parts.length > 1 ? parts[1] : "?";
                out.append(ctx.getString(resId, pid, exe));
            } else {
                out.append(ctx.getString(resId, pid));
            }
            out.append('\n');
        }
        String result = out.toString();
        return result.endsWith("\n") ? result.substring(0, result.length() - 1) : result;
    }

    /** human-readable integrity triage: what an anti-tamper SDK would see right now */
    static String scan() {
        String out = RootShell.run(scanCmd(), 40);
        return out == null ? "" : out.trim();
    }

    /** Section markers with raw values; labels are resolved at render time (see renderScan). */
    public static String scanCmd() {
        return com.aissistant.core.NativeCore.callString("platform.hygiene", "scanCmd");
    }

    /** section value, "-" means the probe found nothing */
    public static String section(String scanOutput, String marker) {
        if (scanOutput == null || marker == null) return "";
        return com.aissistant.core.NativeCore.callString(
                "platform.hygiene", "section", scanOutput, marker);
    }

    /** the triage bubble: localized section labels plus the raw values, or "none" per section */
    static String renderScan(Context ctx, String scanOutput) {
        if (scanOutput == null || scanOutput.isEmpty()) {
            return ctx.getString(R.string.hygiene_scan_unavailable);
        }
        String none = ctx.getString(R.string.hygiene_none);
        StringBuilder out = new StringBuilder();
        appendSection(ctx, out, scanOutput, S_FRIDA, R.string.hygiene_label_frida, none);
        appendSection(ctx, out, scanOutput, S_PORTS, R.string.hygiene_label_ports, none);
        appendSection(ctx, out, scanOutput, S_SELINUX, R.string.hygiene_label_selinux, none);
        appendSection(ctx, out, scanOutput, S_DEVOPTS, R.string.hygiene_label_devopts, none);
        appendSection(ctx, out, scanOutput, S_MOCK, R.string.hygiene_label_mock, none);
        appendSection(ctx, out, scanOutput, S_PROPS, R.string.hygiene_label_props, none);
        appendSection(ctx, out, scanOutput, S_SU, R.string.hygiene_label_su, none);
        appendSection(ctx, out, scanOutput, S_BINARIES, R.string.hygiene_label_binaries, none);
        appendSection(ctx, out, scanOutput, S_MOUNT, R.string.hygiene_label_mount, none);
        return out.toString().trim();
    }

    private static void appendSection(Context ctx, StringBuilder out, String scanOutput,
                                      String marker, int labelRes, String none) {
        String value = section(scanOutput, marker);
        boolean present = !value.isEmpty();
        out.append(present ? value.replace("\n", " | ") : none)
           .append(" \u2014 ").append(ctx.getString(labelRes)).append('\n');
    }

    /** one-line verdict for the transcript, in the app language */
    static String verdict(Context ctx, String scanOutput) {
        if (scanOutput == null || scanOutput.isEmpty()) {
            return ctx.getString(R.string.hygiene_scan_unavailable);
        }
        StringBuilder bad = new StringBuilder();
        String ports = section(scanOutput, S_PORTS);
        if (!ports.isEmpty() && ports.contains(":")) {
            bad.append(ctx.getString(R.string.hygiene_find_port, firstLine(ports))).append(" \u00b7 ");
        }
        if (!section(scanOutput, S_FRIDA).isEmpty()) {
            bad.append(ctx.getString(R.string.hygiene_find_process)).append(" \u00b7 ");
        }
        if (section(scanOutput, S_SELINUX).toLowerCase(java.util.Locale.ROOT).contains("permissive")) {
            bad.append(ctx.getString(R.string.hygiene_find_selinux)).append(" \u00b7 ");
        }
        String[] devopts = section(scanOutput, S_DEVOPTS).split("\n");
        if (devopts.length > 0 && "1".equals(devopts[0].trim())) {
            bad.append(ctx.getString(R.string.hygiene_find_devopts)).append(" \u00b7 ");
        }
        if (devopts.length > 1 && "1".equals(devopts[1].trim())) {
            bad.append(ctx.getString(R.string.hygiene_find_adb)).append(" \u00b7 ");
        }
        if ("1".equals(section(scanOutput, S_MOCK).trim())) {
            bad.append(ctx.getString(R.string.hygiene_find_mock)).append(" \u00b7 ");
        }
        return bad.length() == 0 ? ctx.getString(R.string.hygiene_verdict_clean)
                : bad.substring(0, bad.length() - 3).toString();
    }

    public static String firstLine(String value) {
        if (value == null) return "";
        return com.aissistant.core.NativeCore.callString(
                "platform.hygiene", "firstLine", value);
    }
}
