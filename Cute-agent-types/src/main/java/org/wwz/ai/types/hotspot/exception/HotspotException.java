package org.wwz.ai.types.hotspot.exception;

public class HotspotException extends RuntimeException {

    private final HotspotErrorCode errorCode;

    public HotspotException(HotspotErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public HotspotException(HotspotErrorCode errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    public HotspotErrorCode getErrorCode() {
        return errorCode;
    }
}
