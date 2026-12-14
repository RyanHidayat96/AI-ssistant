package com.aissistant.app.execution;

import com.aissistant.core.NativeCore;

/** Small shell-shape classifier shared by runtime guards. It never executes a command. */
public final class ShellCommandShape {
    private ShellCommandShape() { }

    /**
     * Detects a standalone shell background operator while ignoring quoted text, redirections
     * such as {@code 2>&1}, and the {@code &&} control operator.
     */
    public static boolean hasBackgroundProcess(String command) {
        if (command == null || command.trim().isEmpty()) return false;
        return NativeCore.callBoolean("execution.workspace", "hasBackgroundProcess", command);
    }
}
