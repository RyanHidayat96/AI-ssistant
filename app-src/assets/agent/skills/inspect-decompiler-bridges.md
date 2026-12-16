# Decompiler and Debugger Bridges

Use when bridging to headless decompilers and command-line debuggers (`rizin`, `radare2`, `gdb`, `cutter`) running on the Android device or within Termux.

## Core Directives
1. Execute rizin/radare2 commands via `inspect_dispatch` with `execute_rizin_command` to analyze binary structures headlessly.
2. Bridge to GDB debugger sessions via `start_gdb_session` and `gdb_console` for native breakpoint debugging.
3. Manage rizin debug sessions with `start_rizin_debug_session` and `rizin_debug_command`.
4. Inspect disassembly with `inspect_with_objdump`.

## Analysis Procedures
- **Rizin Analysis**:
  Call `inspect_dispatch` with `{"tool": "execute_rizin_command", "target": "<binary_path>", "options": {"command": "aaa; afl"}}` to analyze all functions.
- **Rizin Instruction Print**:
  Call `inspect_dispatch` with `{"tool": "execute_rizin_command", "target": "<binary_path>", "options": {"command": "pdf @ <function_symbol>"}}` to print disassembled function.
- **Objdump Disassembly**:
  Call `inspect_dispatch` with `{"tool": "inspect_with_objdump", "target": "<binary_path>", "options": {"options": "-d -C"}}`.

## Evidence Output
Record debugger breakpoints, register states, memory addresses, and decompiled code blocks in the session evidence ledger.
