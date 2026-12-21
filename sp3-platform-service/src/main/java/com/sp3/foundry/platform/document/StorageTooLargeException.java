package com.sp3.foundry.platform.document;

import java.io.IOException;

/** The stream was longer than the limit; nothing was stored. */
class StorageTooLargeException extends IOException {

    StorageTooLargeException(long limit) {
        super("The file is larger than " + limit + " bytes");
    }
}
