package com.google.android.exoplayer2.source.sabr.parser.exceptions;

import androidx.annotation.Nullable;

public class SabrStreamError extends RuntimeException {
    /**
     * The media server that said it (e.g. rr3---sn-4g5e6nzl.googlevideo.com), set where its chunk failed (see
     * DefaultSabrChunkSource#onChunkLoadError): what the user is told names it. Null when not known.
     */
    @Nullable
    private volatile String host;

    public SabrStreamError(String msg) {
        super(msg);
    }

    @Nullable
    public String getHost() {
        return host;
    }

    public void setHost(@Nullable String host) {
        this.host = host;
    }
}
