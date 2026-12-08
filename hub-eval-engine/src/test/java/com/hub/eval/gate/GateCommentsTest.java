package com.hub.eval.gate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.dto.gate.GateRunRequest;
import com.hub.core.enums.GateStatus;
import com.hub.core.vo.gate.GateAuditVO;
import com.hub.core.vo.gate.GateRuleResult;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 测试受控外部回写请求和相同审计的远端去重。 */
class GateCommentsTest {

    /** 独立的测试编解码器。 */
    private final ObjectMapper json = new ObjectMapper();

    /**
     * 验证 GitLab 仅向约定固定路由写入一次，并携带摘要标记。
     *
     * @throws Exception 模拟客户端调用失败。
     */
    @Test
    void postsGitlabNoteOnceAcrossRetries() throws Exception {
        var config = new GateWebhookProperties();
        config.setReportBaseUrl(URI.create("https://hub.example.test"));
        var client = mock(HttpClient.class);
        var invoked = new ArrayList<HttpRequest>();
        when(client.send(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<Object>>any()))
                .thenAnswer(call -> {
                    HttpRequest request = call.getArgument(0);
                    invoked.add(request);
                    if (request.method().equals("POST")) {
                        return response(201, "");
                    }
                    return invoked.size() == 1 ? response(200, "[]")
                            : response(200, "[{\"body\":\"<!-- hub-gate:audit -->\"}]");
                });
        var renderer = new GateComments(config, json, client);
        var binding = new GateWebhookProperties.Binding();
        binding.setGitlabUrl(URI.create("https://gitlab.example.test"));
        binding.setGitlabProjectId("314");
        binding.setGitlabToken("test-access-token");
        var request = new GateRunRequest();
        request.setMrId("26");
        renderer.validate(binding, request);
        String markdown = renderer.markdown("project", audit());
        assertTrue(markdown.contains("https://hub.example.test/evaluations/task?projectId=project&tab=report"));
        assertTrue(markdown.contains("| -0.25 |"));
        assertFalse(markdown.contains("private-sample"));
        renderer.publish(binding, request, "audit", markdown);
        renderer.publish(binding, request, "audit", markdown);
        assertEquals(List.of("GET", "POST", "GET"), invoked.stream().map(HttpRequest::method).toList());
        assertEquals("https://gitlab.example.test/api/v4/projects/314/merge_requests/26/notes",
                invoked.get(1).uri().toString());
        assertEquals("test-access-token", invoked.get(1).headers().firstValue("PRIVATE-TOKEN").orElseThrow());
    }

    /**
     * 验证 Jenkins 构建描述写回后重新读取，只认可持久化标记。
     *
     * @throws Exception 模拟客户端调用失败。
     */
    @Test
    void confirmsJenkinsDescriptionAtFixedBuild() throws Exception {
        var config = new GateWebhookProperties();
        config.setReportBaseUrl(URI.create("https://hub.example.test"));
        var client = mock(HttpClient.class);
        var invoked = new ArrayList<HttpRequest>();
        when(client.send(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<Object>>any()))
                .thenAnswer(call -> {
                    HttpRequest request = call.getArgument(0);
                    invoked.add(request);
                    if (request.method().equals("POST")) {
                        return response(302, "");
                    }
                    return invoked.size() == 1 ? response(200, "{\"description\":\"Existing\"}")
                            : response(200, "{\"description\":\"Existing\\n<!-- hub-gate:audit -->\"}");
                });
        var renderer = new GateComments(config, json, client);
        var binding = new GateWebhookProperties.Binding();
        binding.setJenkinsJobUrl(URI.create("https://ci.example.test/job/release/"));
        binding.setJenkinsUser("gate");
        binding.setJenkinsToken("test-purpose-token");
        var request = new GateRunRequest();
        request.setBuildNumber("78");
        renderer.validate(binding, request);
        renderer.publish(binding, request, "audit", renderer.markdown("project", audit()));
        assertEquals(List.of("GET", "POST", "GET"), invoked.stream().map(HttpRequest::method).toList());
        assertEquals("https://ci.example.test/job/release/78/submitDescription", invoked.get(1).uri().toString());
        verify(client, times(3)).send(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<Object>>any());
    }

    /**
     * 创建代表性的门禁审计。
     *
     * @return 固定测试审计。
     */
    private GateAuditVO audit() {
        return new GateAuditVO("audit", "policy", "task", "sut", "baseline", GateStatus.FAIL,
                null, List.of(), List.of(new GateRuleResult("rule", "quality", GateStatus.FAIL,
                        "REGRESSION_LIMIT_EXCEEDED", 0.5, 0.75)), List.of("private-sample"),
                null, null, null);
    }

    /**
     * 生成可被流式读取的远端响应。
     *
     * @param status 返回码。
     * @param text 固定正文。
     * @return 模拟响应。
     */
    @SuppressWarnings("unchecked")
    private HttpResponse<InputStream> response(int status, String text) {
        HttpResponse<InputStream> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
        return response;
    }
}
