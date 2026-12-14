package com.chat.common.protocol;

/**
 * 错误码。完整清单见方案书 4.1.4。
 */
public final class ErrorCode {

    public static final int OK = 0;
    public static final int BAD_CREDENTIALS = 1001;
    public static final int USERNAME_TAKEN = 1002;
    public static final int INVALID_INPUT = 1003;
    public static final int UNAUTHORIZED = 1004;
    public static final int ILLEGAL_TARGET = 1005;
    public static final int NO_PERMISSION = 1006;
    public static final int NOT_FOUND = 1007;
    public static final int RECALL_TIMEOUT = 1008;
    public static final int MEDIA_LIMIT = 1009;
    public static final int ANON_LIMIT = 1010;
    public static final int RATE_LIMITED = 1012;
    public static final int INTERNAL = 2001;

    private ErrorCode() {
    }
}
