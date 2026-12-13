package com.hub.logging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import ch.qos.logback.core.ConsoleAppender;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 通过实际应用的 Logback 配置验证控制台和文件均不泄露凭证。 */
class CredentialMaskingConverterTest {

    /**
     * 重放 Nacos 重试日志并检查异常栈不会在转换后被重复输出。
     *
     * @param directory 隔离的文件日志目录。
     * @throws Exception 配置加载或读写失败。
     */
    @Test
    void masksRenderedMessagesAndExceptions(@TempDir Path directory) throws Exception {
        var context = new LoggerContext();
        var console = new ByteArrayOutputStream();
        var file = directory.resolve("hub.log");
        try {
            context.setMDCAdapter(new LogbackMDCAdapter());
            context.putProperty("LOG_FILE", file.toString());
            var config = new JoranConfigurator();
            config.setContext(context);
            config.doConfigure(getClass().getResource("/logback.xml"));
            var appender = (ConsoleAppender<?>) context.getLogger("ROOT").getAppender("CONSOLE");
            appender.setOutputStream(console);
            context.getLogger("com.alibaba.nacos.common.remote.client").error(
                    "Send request fail, request = {} retryTimes = 2",
                    "SubscribeServiceRequest{headers={accessToken=fake.jwt.value, app=hub}, requestId='123'}",
                    new IllegalStateException("GET /?access_token=fake-query&group=test",
                            new IllegalArgumentException("Authorization: Bearer fake-token")));
        } finally {
            context.stop();
        }
        assertSafe(console.toString(StandardCharsets.UTF_8));
        assertSafe(Files.readString(file));
    }

    /**
     * 确认诊断字段仍可用，异常没有二次泄露。
     *
     * @param log 单个输出端的日志。
     */
    private void assertSafe(String log) {
        assertFalse(log.contains("fake"));
        assertFalse(log.contains("%nopex"));
        assertFalse(log.contains("PARSER_ERROR"));
        assertTrue(log.contains("accessToken=[REDACTED], app=hub"));
        assertTrue(log.contains("requestId='123'"));
        assertTrue(log.contains("retryTimes = 2"));
        assertTrue(log.contains("access_token=[REDACTED]&group=test"));
        assertTrue(log.contains("Authorization: [REDACTED]"));
        assertEquals(1, log.lines().filter(line -> line.contains("IllegalStateException")).count());
    }

    /** 验证 JSON 引号、空白、多项凭证和普通业务计量字段的处理边界。 */
    @Test
    void handlesQuotedValuesWithoutMaskingUsage() {
        var converter = new CredentialMaskingConverter();
        assertEquals("{\"accessToken\": [REDACTED], \"password\":[REDACTED]}",
                converter.transform(null, "{\"accessToken\": \"x\\\" y\", \"password\":\"a b\"}"));
        assertEquals("secretKey=[REDACTED];Authorization=[REDACTED]",
                converter.transform(null, "secretKey=foo;Authorization=Basic abc="));
        assertEquals("Authorization=[REDACTED], x=1",
                converter.transform(null, "Authorization=[Bearer abc.def], x=1"));
        String safe = "actualTokens=12 accessTokenCount=3 accessToken=, retries=0";
        assertEquals(safe, converter.transform(null, safe));
        assertEquals("", converter.transform(null, ""));
    }
}
