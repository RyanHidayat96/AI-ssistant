# Research Note: Java `Pattern` / `String.trim` vs Rust `regex` / `fancy-regex`

## Primary Semantic Traps
1. **`\w`, `\d`, `\s`, `\b` defaults**:
   - Java `Pattern` (without `Pattern.UNICODE_CHARACTER_CLASS` / `(?U)`) treats `\w`, `\d`, `\s`, and `\b` as **ASCII-only**.
   - Rust `regex` enables Unicode mode (`(?u)`) by default. Whenever porting Java patterns that use `\w`, `\d`, `\s`, or `\b`, either disable Unicode mode locally (`(?-u:...)`) or spell out explicit ASCII classes (`[A-Za-z0-9_]`, `[0-9]`) so non-ASCII text (Turkish `İ`/`ı`, Kelvin sign `K`, non-ASCII digits/spaces) behaves identically to Java.
2. **Case-insensitive flag `(?i)`**:
   - Java `(?i)` without `(?u)` (`UNICODE_CASE`) folds ASCII characters only (`A-Z` <-> `a-z`). In Rust `regex`, use `(?i-u)` where exact ASCII case-folding parity is required.
3. **Dotall `(?s)` and Multiline `(?m)`**:
   - `(?is)` in Java matches `.` across `\n`, `\r`, `\u0085`, `\u2028`, `\u2029`. Rust `(?s)` matches `\n` as well, which matches Java on `\n`/`\r\n` inputs.
4. **Lookaround & Backreferences**:
   - Rust `regex` does not support lookahead `(?=...)` / `(?!...)` or lookbehind `(?<=...)` / `(?<!...)`.
   - Use `fancy-regex` for patterns like `ToolWorkspace.normalizeKnownToolInvocation` (`(?<![A-Za-z0-9_.-])`, `(?=\s|$)`).
5. **`String.matches(...)` vs `Matcher.find()`**:
   - Java `String.matches(regex)` anchors the **entire** string (`\A...\z` / `^...$`), whereas `Matcher.find()` searches anywhere. Do not confuse the two in Rust.
6. **Java `String.trim()` vs Rust `str::trim()`**:
   - Java `String.trim()` removes leading and trailing characters with code point `<= '\u{0020}'` (ASCII space and ASCII control characters `0x00..=0x20`).
   - Rust `str::trim()` removes Unicode `White_Space` (such as `\u{00A0}`, `\u{2003}`) and does **not** remove ASCII control chars like `\u{0001}` or `\u{001F}`.
   - Use `s.trim_matches(|c: char| c <= '\u{0020}')` to match Java `String.trim()` behavior.
