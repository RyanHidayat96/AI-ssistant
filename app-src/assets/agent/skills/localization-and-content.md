# Localization and content

Use for system-language behavior, translated strings, locale-sensitive formatting, technical copy, and multilingual UI consistency.

1. Keep user-visible strings in resources; keep identifiers, protocol literals, logs, and code contracts stable unless task changes them.
2. Define supported locales, fallback behavior, plural/number/date formatting, text direction, and text-expansion constraints.
3. Translate intent, action, and state consistently across screen, notification, overlay, error, and accessibility label.
4. Verify locale switch, system-follow mode, activity recreation, truncation, and formatting with representative Indonesian and English strings.

Report resource changes, fallback locale, untranslatable technical tokens, and visual verification result.
