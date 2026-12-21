package com.sp3.foundry.platform.document;

import java.util.List;

/** Text of one file. {@code pageCount} is only known for PDF. */
record ExtractionResult(List<ExtractedSegment> segments, Integer pageCount) {}
