package com.g2rain.gateway.enums;

import com.g2rain.common.exception.ErrorCode;
import com.g2rain.common.exception.ErrorKind;

/**
 * 网关错误码。
 *
 * @author jagger
 * @since 2026/3/24-19:28
 */
public enum GatewayErrorCode implements ErrorCode {
    TOKEN_INVALID("gateway.40001", ErrorKind.UNAUTHENTICATED, "令牌无效"),
    TOKEN_EXPIRED("gateway.40002", ErrorKind.INVALID_ARGUMENT, "令牌已过期"),
    SUBSCRIPTION_EXPIRED("gateway.40003", ErrorKind.INVALID_ARGUMENT, "订阅已过期，请续费"),
    API_KEY_INVALID("gateway.40005", ErrorKind.UNAUTHENTICATED, "API Key 无效"),
    API_KEY_REVOKED("gateway.40006", ErrorKind.UNAUTHENTICATED, "API Key 已吊销"),
    MEMBER_PERM_UNAVAILABLE("gateway.50301", ErrorKind.UNAVAILABLE, "MEMBER 权限缓存不可用"),
    ANONYMOUS_PERM_UNAVAILABLE("gateway.50302", ErrorKind.UNAVAILABLE, "ANONYMOUS 权限缓存不可用");

    private final String code;

    private final ErrorKind kind;

    private final String messageTemplate;

    GatewayErrorCode(String code, ErrorKind kind, String messageTemplate) {
        this.code = code;
        this.kind = kind;
        this.messageTemplate = messageTemplate;
    }

    @Override
    public String code() {
        return code;
    }

    @Override
    public ErrorKind kind() {
        return kind;
    }

    @Override
    public String messageTemplate() {
        return messageTemplate;
    }
}
