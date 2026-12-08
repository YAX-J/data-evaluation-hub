package com.hub.eval.gate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.dto.gate.GateRunRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.vo.gate.GateAuditVO;
import com.hub.core.vo.gate.GateRuleResult;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** 生成受限的摘要，并只向部署配置的固定 CI 目标回写。 */
@Component
@Profile("middleware")
public class GateComments {

    /** 外部端点配置。 */
    private final GateWebhookProperties config;

    /** 编解码器。 */
    private final ObjectMapper json;

    /** 禁止重定向和凭证转发。 */
    private final HttpClient http;

    /**
     * 创建回写器。
     *
     * @param config 部署配置。
     * @param json JSON 编解码器。
     */
    @Autowired
    public GateComments(GateWebhookProperties config, ObjectMapper json) {
        this(config, json, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER).build());
    }

    /**
     * 使用明确的 HTTP 传输入口。
     *
     * @param config 部署配置。
     * @param json JSON 编解码器。
     * @param http 有界 HTTP 客户端。
     */
    GateComments(GateWebhookProperties config, ObjectMapper json, HttpClient http) {
        this.config = config;
        this.json = json;
        this.http = http;
    }

    /**
     * 发布前校验固定地址、目标编号和必要凭证。
     *
     * @param binding 可信配置。
     * @param request 已认证命令。
     */
    public void validate(GateWebhookProperties.Binding binding, GateRunRequest request) {
        if (binding.getGitlabUrl() != null) {
            https(binding.getGitlabUrl());
            https(config.getReportBaseUrl());
            if (!positive(binding.getGitlabProjectId()) || !configured(binding.getGitlabToken())) {
                throw unavailable();
            }
            if (!positive(request.getMrId())) {
                throw new HubException(ErrorCode.INVALID_ARGUMENT, "GitLab 回写需要合并请求编号");
            }
        }
        if (binding.getJenkinsJobUrl() != null) {
            https(binding.getJenkinsJobUrl());
            https(config.getReportBaseUrl());
            if (!configured(binding.getJenkinsUser()) || binding.getJenkinsUser().contains(":")
                    || !configured(binding.getJenkinsToken())) {
                throw unavailable();
            }
            if (!positive(request.getBuildNumber())) {
                throw new HubException(ErrorCode.INVALID_ARGUMENT, "Jenkins 回写需要构建号");
            }
        }
    }

    /**
     * 生成无原始样本内容的 Markdown 评测摘要。
     *
     * @param project 已认证的项目。
     * @param audit 不可变审计。
     * @return Markdown。
     */
    public String markdown(String project, GateAuditVO audit) {
        String root = config.getReportBaseUrl() == null ? "" : base(https(config.getReportBaseUrl()));
        String evaluation = root + "/evaluations/" + audit.getTaskId();
        String scope = "?projectId=" + project + "&tab=";
        var output = new StringBuilder("### 质量门禁 ").append(audit.getStatus()).append("\n\n")
                .append("[候选评测报告](").append(evaluation).append(scope).append("report)");
        if (audit.getBaselineTaskId() != null) {
            output.append(" · [基线报告](").append(root).append("/evaluations/")
                    .append(audit.getBaselineTaskId()).append(scope).append("report)");
        }
        output.append(" · [难例明细](").append(evaluation).append(scope).append("badcases)\n\n")
                .append("| 指标 | 规则 | 当前值 | 基线 | 变化 | 判定 |\n")
                .append("| --- | --- | ---: | ---: | ---: | --- |\n");
        for (var result : audit.getRuleResults().stream().limit(20).toList()) {
            output.append("| ").append(result.getMetric()).append(" | ").append(result.getRuleId()).append(" | ")
                    .append(number(result.getCurrentValue())).append(" | ").append(number(result.getBaselineValue()))
                    .append(" | ").append(delta(result)).append(" | ").append(result.getStatus()).append(" / ")
                    .append(result.getReason()).append(" |\n");
        }
        if (audit.getRuleResults().size() > 20) {
            output.append("\n更多规则可在平台门禁审计中查看，执行 ID ").append(audit.getId()).append("。\n");
        }
        return output.append("\n记录了 ").append(audit.getBadcaseSampleIds().size())
                .append(" 个代表性红线样本。\n\n").append(marker(audit.getId())).toString();
    }

    /**
     * 将已生成的摘要发布到已验证目标。
     *
     * @param binding 固定授权。
     * @param request 经校验的编号。
     * @param id 门禁审计 ID。
     * @param markdown 受限摘要。
     */
    public void publish(GateWebhookProperties.Binding binding, GateRunRequest request, String id, String markdown) {
        if (binding.getGitlabUrl() != null) {
            gitlab(binding, request.getMrId(), marker(id), markdown);
        }
        if (binding.getJenkinsJobUrl() != null) {
            jenkins(binding, request.getBuildNumber(), marker(id), markdown);
        }
    }

    /**
     * 使用审计标记检查是否已经创建 GitLab 评论。
     *
     * @param binding 固定 GitLab 目标。
     * @param mergeRequest MR 编号。
     * @param marker 审计标记。
     * @param markdown 门禁摘要。
     */
    private void gitlab(GateWebhookProperties.Binding binding, String mergeRequest, String marker, String markdown) {
        String endpoint = base(binding.getGitlabUrl()) + "/api/v4/projects/" + binding.getGitlabProjectId()
                + "/merge_requests/" + mergeRequest + "/notes";
        String credential = binding.getGitlabToken();
        for (int page = 1; page <= 20; page++) {
            String address = endpoint + "?per_page=100&sort=desc&order_by=created_at&page=" + page;
            var request = call(address).header("PRIVATE-TOKEN", credential).GET().build();
            JsonNode notes = get(request);
            if (!notes.isArray()) {
                throw unavailable();
            }
            for (var note : notes) {
                if (note.path("body").asText().contains(marker)) {
                    return;
                }
            }
            if (notes.size() < 100) {
                try {
                    var body = json.createObjectNode().put("body", markdown);
                    var create = call(endpoint).header("PRIVATE-TOKEN", credential)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
                    if (post(create) != 201) {
                        throw unavailable();
                    }
                    return;
                } catch (IOException exception) {
                    throw unavailable();
                }
            }
        }
        throw unavailable();
    }

    /**
     * 在固定 Jenkins 作业的构建描述中附加一次摘要。
     *
     * @param binding 固定 Jenkins 目标。
     * @param number 构建号。
     * @param marker 审计标记。
     * @param markdown 门禁摘要。
     */
    private void jenkins(GateWebhookProperties.Binding binding, String number, String marker, String markdown) {
        String build = base(binding.getJenkinsJobUrl()) + "/" + number;
        String credential = "Basic " + Base64.getEncoder().encodeToString(
                (binding.getJenkinsUser() + ":" + binding.getJenkinsToken()).getBytes(StandardCharsets.UTF_8));
        var read = call(build + "/api/json?tree=description")
                .header("Authorization", credential).GET().build();
        String prior = get(read).path("description").asText("");
        if (prior.contains(marker)) {
            return;
        }
        String updated = prior.isEmpty() ? markdown : prior + "\n\n" + markdown;
        var write = call(build + "/submitDescription").header("Authorization", credential)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("description=" + URLEncoder.encode(updated, StandardCharsets.UTF_8)))
                .build();
        int status = post(write);
        if ((status < 200 || status >= 300) && status != 302 && status != 303) {
            throw unavailable();
        }
        if (!get(read).path("description").asText("").contains(marker)) {
            throw unavailable();
        }
    }

    /**
     * 发送受限读取请求，避免加载过大的远程正文。
     *
     * @param request 固定外部地址请求。
     * @return 解析结果。
     */
    private JsonNode get(HttpRequest request) {
        try {
            var result = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (var body = result.body()) {
                if (result.statusCode() != 200) {
                    throw unavailable();
                }
                byte[] bytes = body.readNBytes(1024 * 1024 + 1);
                if (bytes.length > 1024 * 1024) {
                    throw unavailable();
                }
                var data = json.readTree(bytes);
                if (data == null || data.isMissingNode()) {
                    throw unavailable();
                }
                return data;
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException exception) {
            throw unavailable();
        }
    }

    /**
     * 发送实际写入，使用后续受控查询确认 Jenkins 回写。
     *
     * @param request 固定外部地址请求。
     * @return 返回码。
     */
    private int post(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException exception) {
            throw unavailable();
        }
    }

    /**
     * 创建有界超时的请求。
     *
     * @param address 已验证目标衍生地址。
     * @return HTTP 请求生成器。
     */
    private HttpRequest.Builder call(String address) {
        return HttpRequest.newBuilder(URI.create(address)).timeout(Duration.ofSeconds(8))
                .header("Accept", "application/json");
    }

    /**
     * 格式化相对基线的原始单位变化。
     *
     * @param result 规则结论。
     * @return 带符号的变化。
     */
    private String delta(GateRuleResult result) {
        if (result.getCurrentValue() == null || result.getBaselineValue() == null) {
            return "—";
        }
        var value = BigDecimal.valueOf(result.getCurrentValue()).subtract(BigDecimal.valueOf(result.getBaselineValue()));
        return (value.signum() > 0 ? "+" : "") + value.stripTrailingZeros().toPlainString();
    }

    /**
     * 格式化报告数值。
     *
     * @param value 可选观测值。
     * @return 可阅读数值。
     */
    private String number(Double value) {
        return value == null ? "—" : BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    /**
     * 保留部署 URL 的固定路径并去除末尾斜杠。
     *
     * @param uri 已验证地址。
     * @return 不带末尾斜杠的地址。
     */
    private String base(URI uri) {
        return uri.toASCIIString().replaceFirst("/+$", "");
    }

    /**
     * 验证外部地址是受控 HTTPS 配置。
     *
     * @param uri 部署地址。
     * @return 无嵌入凭证或查询的地址。
     */
    private URI https(URI uri) {
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !uri.normalize().equals(uri)) {
            throw unavailable();
        }
        return uri;
    }

    /**
     * 校验 CI 的数字标识。
     *
     * @param value 请求或配置中的数字。
     * @return 是否为正整数。
     */
    private boolean positive(String value) {
        return value != null && value.matches("[1-9][0-9]{0,17}");
    }

    /**
     * 屏蔽不适合写入请求头的配置。
     *
     * @param value 认证信息。
     * @return 值是否可使用。
     */
    private boolean configured(String value) {
        return value != null && !value.isBlank() && value.codePoints().noneMatch(Character::isISOControl);
    }

    /**
     * 为网络不确定的重试生成稳定标记。
     *
     * @param id 不可变执行 ID。
     * @return 摘要中的标记。
     */
    private String marker(String id) {
        return "<!-- hub-gate:" + id + " -->";
    }

    /**
     * 保留通用失败语义，不回显地址、认证信息或远程正文。
     *
     * @return 可重试的回写错误。
     */
    private HubException unavailable() {
        return new HubException(ErrorCode.SERVICE_UNAVAILABLE, "CI 摘要目标暂不可用或配置不完整");
    }
}
