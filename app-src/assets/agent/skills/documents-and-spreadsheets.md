# Documents and spreadsheets

Use for a document, PDF, presentation, spreadsheet, table, formula, render, import, or export task.

1. Identify format, source, schema, formulas, styles, page/sheet constraints, output path, and acceptance criteria before editing.
2. Preserve the source. Make bounded edits and retain structure, formulas, links, layout, and metadata unless the task changes them.
3. Validate formulas, counts, values, and parseability. Render or reopen the output when visual layout matters.
4. Text extraction: prefer a real converter (pdftotext, pymupdf) over regex over binary; scanned PDFs need OCR, and state which path was used.
5. Spreadsheets: keep formulas live rather than pasting computed values unless the task says otherwise; verify the recalculated output by reopening the file.
6. Report changed ranges, pages, sections, and files rather than dumping whole artifacts. Distinguish data correctness from visual correctness — both need verification when people view the output.

## Report
- Output path, what changed, validation performed, remaining uncertainty.
