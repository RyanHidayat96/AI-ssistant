package com.aissistant.app.runtime;

import java.util.Collections;
import java.util.List;
import com.aissistant.core.NativeCore;

/** Pure parsing and compact presentation for shell commands shown in the transcript. */
public final class CommandText {
    private CommandText() { }

    /** Extract executable shell blocks, DSML/XML invocations, and legacy RUN lines, preserving order. */
    public static List<String> extractCommands(String text) {
        if (text == null || text.isEmpty()) return Collections.emptyList();
        return NativeCore.callStringList("runtime.command", "extractCommands", text);
    }

    /** Removes executable shell blocks and DSML/XML tags from model prose before it becomes an assistant bubble. */
    public static String stripFences(String text) {
        if (text == null || text.isEmpty()) return "";
        return NativeCore.callString("runtime.command", "stripFences", text);
    }

    /** Runtime/bootstrap setup is execution plumbing; transcript cards show the action. */
    public static String display(String command) {
        if (command == null || command.isEmpty()) return "";
        return NativeCore.callString("runtime.command", "display", command);
    }

    public static String firstLine(String text) {
        if (text == null || text.isEmpty()) return "";
        return NativeCore.callString("runtime.command", "firstLine", text);
    }
}
