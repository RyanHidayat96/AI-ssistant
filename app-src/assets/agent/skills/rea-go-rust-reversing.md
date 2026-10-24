# REA Go and Rust Binary Reverse Engineering

Use when reversing compiled Go or Rust native binaries, recovering stripped symbol tables, analyzing Go `pclntab`, or inspecting Rust panic metadata.

## Core Directives
1. Detect and inspect Go binaries with `rea_dispatch` using `inspect_go_binary` to recover Go compiler version and function names from runtime symbol structures.
2. Detect Rust runtime indicators and panic unrolling artifacts with `inspect_rust_binary`.
3. Locate main package functions (`main.*`) and runtime initialization routines.
4. Demangle Rust symbols (`_ZN...`, `_R...`) to human-readable crate names.

## Analysis Procedures
- **Go Binary Inspection**:
  Call `rea_dispatch` with `{"tool": "inspect_go_binary", "target": "<binary_path>"}` to parse Go version string (e.g. `go1.22.4`) and discover functions in `main.*`.
- **Rust Binary Inspection**:
  Call `rea_dispatch` with `{"tool": "inspect_rust_binary", "target": "<binary_path>"}` to find references to `rust_begin_unwind`, `alloc::`, and `core::`.
- **Function Mapping**:
  Trace Go goroutine entry points and Rust crate symbols to understand core execution flow.

## Evidence Output
Record runtime language, compiler version, identified main functions, and crate dependencies in the session evidence ledger.
