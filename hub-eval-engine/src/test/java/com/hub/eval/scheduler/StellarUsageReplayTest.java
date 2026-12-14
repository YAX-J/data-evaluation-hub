package com.hub.eval.scheduler;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.enums.TaskStatus;
import com.hub.core.enums.TaskType;
import com.hub.core.model.DataSample;
import com.hub.core.vo.task.TaskLeaseVO;
import com.hub.core.vo.task.TaskRunVO;
import com.hub.eval.mapper.sut.InferenceCheckpointMapper;
import com.hub.eval.report.ReportPricing;
import com.hub.eval.sut.HttpRestSutAdapter;
import com.hub.eval.sut.SutAdapters;
import com.hub.eval.sut.SutEndpointPolicy;
import com.hub.eval.sut.SutExecutionProperties;
import com.hub.eval.sut.SutHttpTransport;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/** 回放星笺两轮归档的用量，走实际 HTTP、预算计算与断点序列化，不写开发数据库。 */
class StellarUsageReplayTest {

    /** 回环端口仅提供用量响应，不传输原题、正文或凭证。 */
    @RegisterExtension
    static final WireMockExtension SERVER = WireMockExtension.newInstance()
            .options(options().bindAddress("127.0.0.1").dynamicPort()).build();

    /** 回放与持久化使用相同的 JSON 格式。 */
    private final ObjectMapper json = new ObjectMapper();

    /**
     * 默认使用两轮一致的脱敏计数，可指定 S1 重导根目录分别读取真实归档。
     *
     * @throws Exception 读取归档或序列化观测失败。
     */
    @Test
    void replaysPublishedUsageThroughCheckpointAndPricing() throws Exception {
        String root = System.getProperty("stellar.replayRoot");
        if (root == null) {
            var fixture = getClass().getResource("/stellar/usage.jsonl");
            assertThat(fixture).isNotNull();
            replay(Files.readAllLines(Path.of(fixture.toURI())));
            return;
        }
        for (String run : List.of("20261211-134331-44e9b733", "reusable-20261211-134743")) {
            replay(Files.readAllLines(Path.of(root, run, "predictions.jsonl")));
        }
    }

    /**
     * 逐题检查预算与报告只计算顶层用量，未配置单价时费用为空。
     *
     * @param lines 单个任务的逐样本 JSONL。
     * @throws Exception 回放调用或断点内容读取失败。
     */
    private void replay(List<String> lines) throws Exception {
        var origin = "http://127.0.0.1:" + SERVER.getPort();
        var properties = new SutExecutionProperties();
        properties.setPrivateOrigins(Set.of(origin));
        var policy = new SutEndpointPolicy(properties);
        var adapter = new HttpRestSutAdapter(new SutHttpTransport(policy, json, Optional.empty()), json);
        var registry = new SutAdapters(List.of(adapter), policy);
        var cache = new InferenceCache(null, null, json);
        var checkpoints = mock(InferenceCheckpointMapper.class);
        var store = new InferenceResultStore(checkpoints, null, json, new ReportPricing(new ReportPricing.Properties()));
        var task = TaskRunVO.builder().id("task").type(TaskType.EVALUATION).progress(0)
                .status(TaskStatus.RUNNING).createdAt(OffsetDateTime.now()).build();
        var lease = new TaskLeaseVO(task, "project", "lease",
                Map.of("targetId", "stellar", "datasetVersionId", "version"), 1);
        var budget = new HashMap<String, Long>();
        var records = new ArrayList<String>();
        when(checkpoints.save(eq("project"), eq("task"), anyString(), eq(1), eq(true), anyLong(),
                anyString(), anyString())).thenAnswer(call -> {
                    records.add(call.getArgument(6));
                    return budget.putIfAbsent(call.getArgument(2), call.getArgument(5)) == null;
                });

        assertThat(lines).hasSize(16);
        for (String line : lines) {
            var row = json.readTree(line);
            String id = row.required("sampleId").asText();
            assertThat(id).matches("v3(0[1-9]|1[0-6])");
            var usage = row.required("prediction").required("output").required("usage");
            var response = json.writeValueAsString(Map.of("data", Map.of("usage", usage)));
            SERVER.stubFor(post(urlEqualTo("/" + id)).willReturn(aResponse().withBody(response)));
            var config = new SutConfig("project", "v1", URI.create(origin + "/" + id), null, Map.of(
                    "responsePath", "$.data", "usageMapping", Map.of(
                            "inputTokens", "$.usage.promptTokens", "outputTokens", "$.usage.completionTokens",
                            "totalTokens", "$.usage.totalTokens", "usageComplete", "$.usage.usageComplete")));
            registry.validate(adapter.type(), config);
            var sample = new DataSample(id, Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), Map.of("prompt", id));
            var result = cache.predictFresh(adapter, config, sample, () -> null,
                    outcome -> store.record(lease, config, adapter.canonicalConfigHash(config), outcome));
            assertThat(result.getUsageComplete()).isTrue();
            assertThat(json.valueToTree(result.getOutput()).required("usage")).isEqualTo(usage);
            assertThat(budget.get(id)).isEqualTo(usage.required("totalTokens").longValue());
        }
        assertThat(budget).hasSize(16);
        assertThat(budget.values().stream().mapToLong(Long::longValue).sum()).isEqualTo(28702L);
        long input = 0;
        long output = 0;
        for (String record : records) {
            var row = json.readTree(record);
            var billing = json.readTree(row.required("prediction_json").textValue()).required("reporting");
            assertThat(billing.required("sutUsageUnknown").booleanValue()).isFalse();
            assertThat(billing.required("cost").isNull()).isTrue();
            assertThat(billing.required("billedInputTokens")).isEqualTo(row.required("input_tokens"));
            assertThat(billing.required("billedOutputTokens")).isEqualTo(row.required("output_tokens"));
            input += billing.required("billedInputTokens").longValue();
            output += billing.required("billedOutputTokens").longValue();
        }
        assertThat(input).isEqualTo(28420L);
        assertThat(output).isEqualTo(282L);
    }
}
