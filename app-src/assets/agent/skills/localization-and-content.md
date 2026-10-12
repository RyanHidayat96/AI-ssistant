# Localization and content

Use for system-language behavior, translated strings, locale-sensitive formatting, technical copy, and multilingual UI consistency.

1. Keep user-visible strings in resources; keep identifiers, protocol literals, logs, and code contracts stable unless the task changes them.
2. Define the supported locales, fallback behavior, plural/number/date formatting, text direction, and text-expansion constraints.
3. Translate intent, action, and state consistently across screen, notification, overlay, error, and accessibility label.
4. Verify locale switch, system-follow mode, activity recreation, truncation, and formatting with representative Indonesian and English strings.
5. Never machine-translate a technical token whose meaning depends on exact spelling (command names, error codes, file paths).

## Report
- Resource changes, fallback locale, untranslatable technical tokens, visual verification result.
