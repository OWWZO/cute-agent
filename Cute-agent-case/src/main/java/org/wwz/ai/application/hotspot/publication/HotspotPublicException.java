package org.wwz.ai.application.hotspot.publication;

public class HotspotPublicException extends RuntimeException {

    private final Code code;
    private final Integer retryAfterSeconds;
    private final String location;

    public HotspotPublicException(Code code, String message) {
        this(code, message, null, null);
    }

    public HotspotPublicException(Code code, String message, Integer retryAfterSeconds) {
        this(code, message, retryAfterSeconds, null);
    }

    public HotspotPublicException(Code code, String message, Integer retryAfterSeconds, String location) {
        super(message);
        this.code = code;
        this.retryAfterSeconds = retryAfterSeconds;
        this.location = location;
    }

    public Code code() {
        return code;
    }

    public Integer retryAfterSeconds() {
        return retryAfterSeconds;
    }

    public String location() {
        return location;
    }

    public enum Code {
        INVALID_REQUEST, INVALID_CURSOR, SNAPSHOT_REQUIRED, NOT_FOUND, SEARCH_BUSY,
        TEMPORARILY_UNAVAILABLE, MERGED, WITHDRAWN, REDIRECT
    }
}
