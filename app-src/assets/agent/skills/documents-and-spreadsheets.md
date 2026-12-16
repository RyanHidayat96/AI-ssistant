# Documents and spreadsheets

Use for a document, PDF, presentation, spreadsheet, table, formula, render, import, or export task.

1. Identify format, source, schema, formulas, styles, page/sheet constraints, output path, and acceptance criteria before editing.
2. Preserve the source. Make bounded edits and retain structure, formulas, links, layout, and metadata unless the task changes them.
3. Validate formulas, counts, values, and parseability. Render or reopen the output when visual layout matters.
4. Text extraction: `read_file` and `grep_files` natively extract UTF-8/UTF-16 text, PDF, DOCX, XLSX, PPTX, ODT/ODS/ODP, and EPUB on-device — prefer them over external CLI converters (`pdftotext`, `pymupdf`); scanned PDFs render pages visually for Vision models or need OCR, and state which path was used.
5. Spreadsheets: keep formulas live rather than pasting computed values unless the task says otherwise; verify the recalculated output by reopening the file.
6. Report changed ranges, pages, sections, and files rather than dumping whole artefacts. Distinguish data correctness from visual correctness - both need verification when people view the output.
7. Generating a document for someone else? Match the recipient's constraints: page size, fonts available, field names, required sections, and the file type their tool actually opens.
8. On-device generation limits: there is usually no LibreOffice; hosts do the heavy rendering. State which side produced the artefact and how it was verified.

## Report
- Output path, what changed, validation performed, render/visual check, remaining uncertainty.
