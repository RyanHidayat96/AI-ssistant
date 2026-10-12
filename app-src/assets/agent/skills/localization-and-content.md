# Localization and content

Use for system-language behaviour, translated strings, locale-sensitive formatting, technical copy, and multilingual UI consistency.

1. Keep user-visible strings in resources; keep identifiers, protocol literals, logs, and code contracts stable unless the task changes them.
2. Define the supported locales, fallback behaviour, plural/number/date formatting, text direction, and text-expansion constraints.
3. Translate intent, action, and state consistently across screen, notification, overlay, error, and accessibility label.
4. Verify locale switch, system-follow mode, activity recreation, truncation, and formatting with representative Indonesian and English strings.
5. Never machine-translate a technical token whose meaning depends on exact spelling (command names, error codes, file paths).
6. Reply language: match the user's language for prose, keep technical identifiers in their original form, and do not switch language mid-answer.
7. Text expansion is real: Indonesian is usually longer than English and German longer still; a label that fits in one language can clip in another. Check the longest supported locale on the narrowest screen.
8. Locale-sensitive behaviour beyond strings: date/number/currency formatting, first-day-of-week, sorting, and case folding differ per locale and change test expectations.
9. If an app's locale is forced per-app (a locale setting that only applies after recreation), verify by relaunching the activity, not by re-rendering the screen.

## Report
- Resource changes, fallback locale, untranslatable technical tokens, visual verification result, locales actually tested.
