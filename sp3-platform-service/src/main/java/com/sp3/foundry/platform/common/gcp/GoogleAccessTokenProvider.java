package com.sp3.foundry.platform.common.gcp;

/** Supplies an OAuth access token for calls to Google APIs. Tokens are never logged. */
public interface GoogleAccessTokenProvider {

    /** A valid token. Throws {@link GcpException} when none can be obtained. */
    String token();
}
