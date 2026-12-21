package com.sp3.foundry.platform.document;

/** A piece of extracted text with where it came from: a PDF page, or a heading path in DOCX and Markdown. */
record ExtractedSegment(Integer page, String section, String text) {}
