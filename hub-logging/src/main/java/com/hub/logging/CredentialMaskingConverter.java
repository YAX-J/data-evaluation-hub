package com.hub.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.pattern.CompositeConverter;
import java.util.regex.Pattern;

/** 在日志最终格式化后遮蔽 Nacos 请求头、URL 和异常链中的凭证，保留重试次数与请求标识。 */
public final class CredentialMaskingConverter extends CompositeConverter<ILoggingEvent> {

    /** 支持 Map、查询参数和 JSON，按值边界分别处理同一行的多个凭证。 */
    private static final Pattern CREDENTIAL = Pattern.compile(
            "(?i)(\\b(?:access[_-]?token|refresh[_-]?token|authorization|password|secret[_-]?key)"
                    + "[\"']?\\h*+[:=]\\h*+)"
                    + "(?:\\[[^\\]\\r\\n]*+\\]|\"(?:[^\"\\\\\\r\\n]++|\\\\.)*+\"|'(?:[^'\\\\\\r\\n]++|\\\\.)*+'"
                    + "|(?:(?:Bearer|Basic)\\h++)?[^\\s,;&}\\]\\)\"']++)");

    /**
     * 对完整日志执行转换，不改变业务事件或原始请求。
     *
     * @param event 当前日志事件。
     * @param text 已格式化的日志及异常栈。
     * @return 脱敏后的文本。
     */
    @Override
    protected String transform(ILoggingEvent event, String text) {
        return CREDENTIAL.matcher(text).replaceAll("$1[REDACTED]");
    }
}
