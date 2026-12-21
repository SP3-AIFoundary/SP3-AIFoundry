package com.sp3.foundry.platform.document;

import java.io.IOException;
import java.io.InputStream;

/** Turns one stored file into text segments. Implementations must bound memory and fail with {@link ExtractionException}. */
interface TextExtractor {

    boolean supports(DetectedType type);

    /** Reads at most {@code maxBytes} from the stream; the caller owns and closes it. */
    ExtractionResult extract(InputStream in, long maxBytes) throws IOException, ExtractionException;
}
