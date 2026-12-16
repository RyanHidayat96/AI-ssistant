# Binary Disassembly and Native Analysis

Use when analyzing native libraries (.so), executables (ELF, Mach-O, PE), symbols, sections, procedures, or decompiling instructions into assembly.

## Core Directives
1. Open and parse binary metadata via `inspect_dispatch` with `open_binary` to determine format (ELF32/64, DEX, PE, Mach-O), architecture, endianness, entry point, and imported libraries.
2. Inspect sections (.text, .rodata, .data, .dynsym) via `list_sections` and dynamic export symbols via `list_symbols`.
3. Disassemble procedure instructions with bounded output using `procedure_assembly` or `read_function_instructions`.
4. Demangle complex C++ (`_Z...`) and Swift (`$s...`) symbol signatures with `demangle_swift`.
5. Annotate discoveries using `set_comment` and `set_bookmark` for traceable reference points.

## Analysis Procedures
- **Binary Overview**:
  Call `inspect_dispatch` with `{"tool": "open_binary", "target": "<file_path>"}` to obtain SHA-256, section count, and architecture.
- **Symbol Enumeration**:
  Call `inspect_dispatch` with `{"tool": "list_symbols", "target": "<file_path>"}` to locate functions, JNI exports (`Java_...`), and critical imports (`strcmp`, `ptrace`, `mprotect`).
- **Procedure Disassembly**:
  Call `inspect_dispatch` with `{"tool": "procedure_assembly", "target": "<file_path>", "options": {"symbol": "<function_name>"}}` to inspect native assembly instructions.
- **Hex Dump & Byte Verification**:
  Call `inspect_dispatch` with `{"tool": "read_bytes", "target": "<file_path>", "options": {"offset": <offset>, "length": 128}}` to view formatted hex dump and ASCII gutter.

## Evidence Output
Record architecture, symbol names, function entry addresses, decisive branch instructions, and demangled signatures in the session evidence ledger.
