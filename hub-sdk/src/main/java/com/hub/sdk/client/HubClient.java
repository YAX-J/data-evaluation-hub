package com.hub.sdk.client;

import com.hub.core.vo.report.TrendPointVO;
import com.fasterxml.jackson.core.type.TypeReference;
import com.hub.core.dto.dataset.DatasetImportRequest;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.dto.gate.GateRunRequest;
import com.hub.core.enums.TaskStatus;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.dataset.DatasetVersionVO;
import com.hub.core.vo.eval.EvalRunVO;
import com.hub.core.vo.gate.GateAuditVO;
import com.hub.core.vo.report.EvalReportVO;
import com.hub.core.vo.task.TaskRunVO;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/** 通过公开网关调用项目数据、评测和质量门禁；同一实例的会话可并发复用。 */
public final class HubClient implements AutoCloseable {

    /** 控制面支持的原始文件限制。 */
    private static final long MAX_FILE = 100L * 1024 * 1024;

    /** SDK 允许的轮询等待范围，避免单调时间溢出。 */
    private static final Duration MAX_WAIT = Duration.ofDays(7);

    /** 当前网关的连接和会话管理。 */
    private final HubHttp http;

    /** 每个普通 SDK 操作的总等待预算。 */
    private final Duration budget;

    /**
     * 创建已通过基础配置校验的客户端。
     *
     * @param options 本次调用的客户端配置。
     */
    private HubClient(Builder options) {
        http = new HubHttp(options);
        budget = options.timeout.multipliedBy(options.attempts + 4L).plusSeconds(10);
    }

    /**
     * 为明确的网关地址配置客户端。
     *
     * @param endpoint 网关根地址，允许部署路径前缀。
     * @return 客户端生成器。
     */
    public static Builder builder(URI endpoint) {
        return new Builder(endpoint);
    }

    /**
     * 上传有界文件并取得真实导入任务。
     *
     * @param projectId 项目。
     * @param datasetId 目标数据集。
     * @param input 文件。
     * @param options 版本与默认分区。
     * @param idempotencyKey 同一次上传持续使用的请求键。
     * @return 已入队任务。
     */
    public TaskRunVO uploadDataset(
            String projectId, String datasetId, Path input, DatasetImportRequest options, String idempotencyKey) {
        String path = dataset(projectId, datasetId) + "/imports";
        validateKey(idempotencyKey);
        Objects.requireNonNull(options, "导入选项不能为空");
        String name = input.getFileName().toString().toLowerCase(Locale.ROOT);
        String suffix = name.substring(name.lastIndexOf('.') + 1);
        if (name.indexOf('.') < 0 || !Set.of("jsonl", "csv", "parquet").contains(suffix) || !Files.isRegularFile(input)) {
            throw HubHttp.local("INVALID_FILE", "需要可读的 JSONL、CSV 或 Parquet 文件");
        }

        Path snapshot = null;
        try {
            // 暂存有界字节，确保重试不会读取调用方随后修改的文件。
            if (Files.size(input) == 0 || Files.size(input) > MAX_FILE) {
                throw HubHttp.local("INVALID_FILE", "数据文件必须非空且不超过 100 MiB");
            }
            snapshot = Files.createTempFile("hub-sdk-upload-", "." + suffix);
            try (var source = Files.newInputStream(input); var target = Files.newOutputStream(snapshot)) {
                byte[] buffer = new byte[64 * 1024];
                long size = 0;
                int read;
                while ((read = source.read(buffer)) != -1) {
                    size += read;
                    if (size > MAX_FILE) {
                        throw HubHttp.local("INVALID_FILE", "数据文件超过 100 MiB");
                    }
                    target.write(buffer, 0, read);
                }
            }
            if (Files.size(snapshot) == 0) {
                throw HubHttp.local("INVALID_FILE", "数据文件不能为空");
            }
            String boundary = "hub-" + UUID.randomUUID();
            var prefix = new StringBuilder();
            field(prefix, boundary, "version", options.getVersion());
            field(prefix, boundary, "split", options.getSplit() == null ? null : options.getSplit().name());
            field(prefix, boundary, "parentVersionId", options.getParentVersionId());
            if (options.getContract() != null) {
                field(prefix, boundary, "contract", new String(http.encode(options.getContract()), StandardCharsets.UTF_8));
            }
            prefix.append("--").append(boundary)
                    .append("\r\nContent-Disposition: form-data; name=\"file\"; filename=\"upload.")
                    .append(suffix).append("\"\r\nContent-Type: application/octet-stream\r\n\r\n");
            var body = HttpRequest.BodyPublishers.concat(
                    HttpRequest.BodyPublishers.ofString(prefix.toString()),
                    HttpRequest.BodyPublishers.ofFile(snapshot),
                    HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
            var response = http.call("POST", path, body, "multipart/form-data; boundary=" + boundary,
                    idempotencyKey, deadline(budget));
            return decode(response, new TypeReference<TaskRunVO>() {});
        } catch (IOException exception) {
            throw HubHttp.local("FILE_ERROR", "无法读取或暂存数据文件");
        } finally {
            if (snapshot != null) {
                try {
                    Files.deleteIfExists(snapshot);
                } catch (IOException exception) {
                    // 保留原始结果；临时路径不进入日志或异常。
                }
            }
        }
    }

    /**
     * 获取固定项目数据集的版本元数据。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 版本标识。
     * @return 版本元数据。
     */
    public DatasetVersionVO getDatasetVersion(String projectId, String datasetId, String versionId) {
        return get(dataset(projectId, datasetId) + "/versions/" + id(versionId),
                new TypeReference<>() {}, deadline(budget));
    }

    /**
     * 读取实际私有样本分页。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 版本标识。
     * @param page 页码，从一开始。
     * @param size 页大小。
     * @return 样本页。
     */
    public PageVO<DatasetSampleVO> getDatasetSamples(
            String projectId, String datasetId, String versionId, int page, int size) {
        if (page < 1 || size < 1 || size > 100) {
            throw new IllegalArgumentException("页码或页大小不合法");
        }
        return get(dataset(projectId, datasetId) + "/versions/" + id(versionId) + "/samples?page=" + page + "&pageSize=" + size,
                new TypeReference<>() {}, deadline(budget));
    }

    /**
     * 分页拉取已发布版本并写成可重新导入的 JSONL，调用方拥有输出流。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 已发布版本标识。
     * @param output 输出流，发生异常时已经写出的部分由调用方处理。
     * @return 实际写出的行数。
     * @throws IOException 写入输出流失败。
     */
    public long downloadDatasetVersion(String projectId, String datasetId, String versionId, OutputStream output)
            throws IOException {
        Objects.requireNonNull(output, "输出不能为空");
        var version = getDatasetVersion(projectId, datasetId, versionId);
        if (!version.getId().equals(versionId) || !"PUBLISHED".equals(version.getStatus())) {
            throw HubHttp.local("VERSION_NOT_PUBLISHED", "只能完整拉取同一已发布版本");
        }
        long expected = version.getSampleCount();
        long written = 0;
        int size = 20;
        while (written < expected) {
            int page = Math.toIntExact(written / size + 1);
            PageVO<DatasetSampleVO> samples;
            try {
                samples = getDatasetSamples(projectId, datasetId, versionId, page, size);
            } catch (HubClientException exception) {
                if (!"RESPONSE_TOO_LARGE".equals(exception.getCode()) || size == 1) {
                    throw exception;
                }
                // 新页大小始终整除旧页大小，缩页后可从已输出偏移继续读取。
                size = size % 2 == 0 ? size / 2 : 1;
                continue;
            }
            int rows = (int) Math.min(expected - written, size);
            if (samples.getItems() == null || samples.getItems().size() != rows || samples.getTotal() != expected
                    || samples.getPage() != page || samples.getPageSize() != size) {
                throw HubHttp.local("INCOMPLETE_VERSION", "分页样本数与固定版本不一致");
            }
            for (var sample : samples.getItems()) {
                var item = new LinkedHashMap<String, Object>();
                item.put("sampleId", sample.getId());
                item.put("split", sample.getSplit());
                item.put("tags", sample.getTags() == null ? List.of() : sample.getTags());
                item.put("payload", sample.getPayload());
                output.write(http.encode(item));
                output.write('\n');
                written++;
            }
        }
        return written;
    }

    /** 释放当前客户端占用的 HTTP 连接。 */
    @Override
    public void close() {
        http.close();
    }

    /**
     * 查询实际导入状态。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param taskId 任务标识。
     * @return 导入状态。
     */
    public TaskRunVO getImport(String projectId, String datasetId, String taskId) {
        return importStatus(projectId, datasetId, taskId, deadline(budget));
    }

    /**
     * 等待导入终态，超时后保留服务端任务。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param taskId 任务标识。
     * @param timeout 总等待时间。
     * @param interval 状态轮询间隔。
     * @return 真实终态。
     */
    public TaskRunVO awaitImport(
            String projectId, String datasetId, String taskId, Duration timeout, Duration interval) {
        return await(time -> importStatus(projectId, datasetId, taskId, time), TaskRunVO::getStatus, timeout, interval);
    }

    /**
     * 提交绑定已有套件和真实 SUT 的评测。
     *
     * @param projectId 项目。
     * @param request 评测参数。
     * @param idempotencyKey 同一提交请求键。
     * @return 评测任务。
     */
    public EvalRunVO startEvaluation(String projectId, EvalRunRequest request, String idempotencyKey) {
        return post(project(projectId) + "/evaluations", request, idempotencyKey, new TypeReference<>() {});
    }

    /**
     * 获取实际评测聚合状态。
     *
     * @param projectId 项目。
     * @param taskId 评测任务标识。
     * @return 当前公开状态。
     */
    public EvalRunVO getEvaluation(String projectId, String taskId) {
        return evaluation(projectId, taskId, deadline(budget));
    }

    /**
     * 轮询评测任务直到终态或整体超时。
     *
     * @param projectId 项目。
     * @param taskId 任务标识。
     * @param timeout 总等待时间。
     * @param interval 轮询间隔。
     * @return 真实终态。
     */
    public EvalRunVO awaitEvaluation(String projectId, String taskId, Duration timeout, Duration interval) {
        return await(time -> evaluation(projectId, taskId, time), EvalRunVO::getStatus, timeout, interval);
    }

    /**
     * 获取真实评测报告。
     *
     * @param projectId 项目。
     * @param taskId 评测标识。
     * @return 多指标报告。
     */
    public EvalReportVO getReport(String projectId, String taskId) {
        return get(project(projectId) + "/evaluations/" + id(taskId) + "/report",
                new TypeReference<>() {}, deadline(budget));
    }

    /**
     * 执行项目质量门禁并取得不可变判定。
     *
     * @param projectId 项目。
     * @param policyId 门禁策略。
     * @param request 待评估任务与来源。
     * @param idempotencyKey 门禁请求键。
     * @return 已保存的判定。
     */
    public GateAuditVO checkGate(
            String projectId, String policyId, GateRunRequest request, String idempotencyKey) {
        return post(project(projectId) + "/gates/" + id(policyId) + "/evaluate", request,
                idempotencyKey, new TypeReference<>() {});
    }

    /**
     * 读取既有门禁审计。
     *
     * @param projectId 项目。
     * @param executionId 判定标识。
     * @return 不可变判定。
     */
    public GateAuditVO getGateResult(String projectId, String executionId) {
        return get(project(projectId) + "/gate-results/" + id(executionId), new TypeReference<>() {}, deadline(budget));
    }

    /**
     * 读取导入状态，以调用方指定的截止时间为上限。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param taskId 导入任务。
     * @param end 单调截止时间。
     * @return 当前状态。
     */
    private TaskRunVO importStatus(String projectId, String datasetId, String taskId, long end) {
        return get(dataset(projectId, datasetId) + "/imports/" + id(taskId), new TypeReference<>() {}, end);
    }

    /**
     * 读取评测状态，以调用方指定的截止时间为上限。
     *
     * @param projectId 项目。
     * @param taskId 聚合评测任务。
     * @param end 单调截止时间。
     * @return 当前状态。
     */
    private EvalRunVO evaluation(String projectId, String taskId, long end) {
        return get(project(projectId) + "/evaluations/" + id(taskId), new TypeReference<>() {}, end);
    }

    /**
     * 轮询共享状态模型，整个过程有统一等待上限。
     *
     * @param load 受截止时间限制的状态读取。
     * @param status 状态提取函数。
     * @param timeout 总时间。
     * @param interval 轮询间隔。
     * @param <T> 任务视图。
     * @return 终态视图。
     */
    private <T> T await(Function<Long, T> load, Function<T, TaskStatus> status, Duration timeout, Duration interval) {
        long end = deadline(timeout);
        if (interval == null || interval.isNegative() || interval.isZero() || interval.compareTo(MAX_WAIT) > 0) {
            throw new IllegalArgumentException("轮询间隔需为正且不超过七天");
        }
        while (true) {
            var value = load.apply(end);
            var current = status.apply(value);
            if (current == null) {
                throw HubHttp.local("INVALID_RESPONSE", "平台返回缺失的任务状态");
            }
            switch (current) {
                case SUCCEEDED, FAILED, CANCELLED -> {
                    return value;
                }
                default -> HubHttp.pause(interval, end);
            }
        }
    }

    /**
     * 读取一个项目的公开资源。
     *
     * @param path 固定 API 路径。
     * @param type 结果契约。
     * @param end 截止时间。
     * @param <T> 结果类型。
     * @return 平台资源。
     */
    private <T> T get(String path, TypeReference<T> type, long end) {
        return decode(http.call("GET", path, HttpRequest.BodyPublishers.noBody(), null, null, end), type);
    }

    /**
     * 提交由请求键保护的 JSON 命令。
     *
     * @param path 固定 API 路径。
     * @param body 输入。
     * @param key 幂等标识。
     * @param type 结果契约。
     * @param <T> 结果类型。
     * @return 平台操作结果。
     */
    private <T> T post(String path, Object body, String key, TypeReference<T> type) {
        validateKey(key);
        Objects.requireNonNull(body, "请求不能为空");
        return decode(http.call("POST", path, HttpRequest.BodyPublishers.ofByteArray(http.encode(body)),
                "application/json", key, deadline(budget)), type);
    }

    /**
     * 恢复 core 的共享 DTO，失败时只保留安全错误。
     *
     * @param bytes 返回正文。
     * @param type 结果类型。
     * @param <T> 结果载体。
     * @return 解码结果。
     */
    private <T> T decode(byte[] bytes, TypeReference<T> type) {
        try {
            T value = http.json.readValue(bytes, type);
            if (value != null) {
                return value;
            }
        } catch (IOException exception) {
            // 服务器原始响应可能含有私有内容。
        }
        throw HubHttp.local("INVALID_RESPONSE", "平台响应格式不合法");
    }

    /**
     * 写一个 multipart 文本字段。
     *
     * @param out 头部和文本累积器。
     * @param boundary 本次上传的边界。
     * @param name 内部固定字段名。
     * @param value 字段正文。
     */
    private static void field(StringBuilder out, String boundary, String name, String value) {
        if (value != null) {
            out.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"")
                    .append(name).append("\"\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\n")
                    .append(value).append("\r\n");
        }
    }

    /**
     * 校验能够安全发送和重放的请求标识。
     *
     * @param key 幂等请求键。
     */
    private static void validateKey(String key) {
        if (key == null || !key.matches("[\\x21-\\x7e]{1,128}")) {
            throw new IllegalArgumentException("需要有效的 Idempotency-Key");
        }
    }

    /**
     * 生成项目路径，所有业务入口均要求项目标识。
     *
     * @param projectId 项目。
     * @return API 项目前缀。
     */
    private static String project(String projectId) {
        return "/projects/" + id(projectId);
    }

    /**
     * 生成项目的数据集路径。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @return API 数据集前缀。
     */
    private static String dataset(String projectId, String datasetId) {
        return project(projectId) + "/datasets/" + id(datasetId);
    }

    /**
     * 只接受平台生成的标识类型，防止路径越界。
     *
     * @param value 声明的资源标识。
     * @return 合法标识。
     */
    private static String id(String value) {
        if (value == null || !value.matches("[A-Za-z0-9_-]{1,128}")) {
            throw new IllegalArgumentException("必须提供有效的项目或资源标识");
        }
        return value;
    }

    /**
     * 把调用方的等待时间转换为单调截止时间。
     *
     * @param timeout 有界等待时间。
     * @return 单调截止时间。
     */
    private static long deadline(Duration timeout) {
        if (timeout == null || timeout.isNegative() || timeout.isZero() || timeout.compareTo(MAX_WAIT) > 0) {
            throw new IllegalArgumentException("等待时间需为正且不超过七天");
        }
        return System.nanoTime() + timeout.toNanos();
    }

    /** 配置唯一凭证来源及有界 HTTP 行为；不要把凭证放进命令行参数。 */
    public static final class Builder {

        /** 已校验网关地址。 */
        final URI endpoint;

        /** 每次 HTTP 请求的最大时间。 */
        Duration timeout = Duration.ofSeconds(15);

        /** 普通请求的最大尝试次数。 */
        int attempts = 3;

        /** 通过受控配置注入的 API 令牌。 */
        String token;

        /** 可选普通账号登录名。 */
        String username;

        /** 可选普通账号密码。 */
        String password;

        /** 调用方提供的当前会话 ID。 */
        String cookie;

        /** 手工会话的当前 CSRF 值。 */
        String csrf;

        /**
         * 验证网关地址，不允许嵌入凭证、查询或重定向地址。
         *
         * @param endpoint 根地址。
         */
        private Builder(URI endpoint) {
            Objects.requireNonNull(endpoint, "需要配置网关地址");
            String host = endpoint.getHost();
            boolean loopback = host != null && Set.of("localhost", "127.0.0.1", "[::1]", "::1")
                    .contains(host.toLowerCase(Locale.ROOT));
            if (host == null || endpoint.getUserInfo() != null || endpoint.getRawQuery() != null
                    || endpoint.getRawFragment() != null || !endpoint.normalize().equals(endpoint)
                    || (!"https".equalsIgnoreCase(endpoint.getScheme())
                        && !(loopback && "http".equalsIgnoreCase(endpoint.getScheme())))) {
                throw new IllegalArgumentException("网关需要 HTTPS 根地址，本机回环可使用 HTTP");
            }
            this.endpoint = endpoint;
        }

        /**
         * 使用部署签发的 API 令牌登录。
         *
         * @param value 受控配置中的令牌值。
         * @return 当前生成器。
         */
        public Builder apiToken(String value) {
            if (value == null || !value.matches("[A-Za-z0-9_-]{1,48}\\.[A-Za-z0-9_-]{32,160}")) {
                throw new IllegalArgumentException("API 令牌格式不合法");
            }
            token = value;
            return this;
        }

        /**
         * 使用账号密码获取并按需更新会话。
         *
         * @param user 账号名。
         * @param value 密码。
         * @return 当前生成器。
         */
        public Builder login(String user, String value) {
            if (user == null || user.isBlank() || value == null || value.isEmpty()) {
                throw new IllegalArgumentException("需要完整的账号登录凭据");
            }
            username = user;
            password = value;
            return this;
        }

        /**
         * 使用调用方提供的当前有效会话。
         *
         * @param sessionId HUB_SESSION 的值。
         * @param csrfToken 写请求需要的当前 CSRF 值，纯读可为空。
         * @return 当前生成器。
         */
        public Builder session(String sessionId, String csrfToken) {
            if (sessionId == null || sessionId.isBlank()) {
                throw new IllegalArgumentException("需要有效的会话凭据");
            }
            cookie = sessionId;
            csrf = csrfToken;
            return this;
        }

        /**
         * 设置每次 HTTP 请求的时间上限。
         *
         * @param value 正时长，最多两分钟。
         * @return 当前生成器。
         */
        public Builder requestTimeout(Duration value) {
            if (value == null || value.isNegative() || value.isZero() || value.compareTo(Duration.ofMinutes(2)) > 0) {
                throw new IllegalArgumentException("请求超时需为正且不超过两分钟");
            }
            timeout = value;
            return this;
        }

        /**
         * 设置可重试普通业务请求的最大总尝试次数。
         *
         * @param value 介于一至五之间。
         * @return 当前生成器。
         */
        public Builder maxAttempts(int value) {
            if (value < 1 || value > 5) {
                throw new IllegalArgumentException("尝试次数须在一至五之间");
            }
            attempts = value;
            return this;
        }

        /**
         * 验证凭证互斥并创建客户端。
         *
         * @return 可用客户端。
         */
        public HubClient build() {
            int methods = (token == null ? 0 : 1) + (username == null ? 0 : 1) + (cookie == null ? 0 : 1);
            if (methods != 1) {
                throw new IllegalArgumentException("请选择一种 SDK 认证方式");
            }
            return new HubClient(this);
        }

        /**
         * 捕获配置快照，创建后修改生成器不影响客户连接。
         *
         * @return 客户端独占的配置副本。
         */
        Builder copy() {
            var copy = new Builder(endpoint);
            copy.timeout = timeout;
            copy.attempts = attempts;
            copy.token = token;
            copy.username = username;
            copy.password = password;
            copy.cookie = cookie;
            copy.csrf = csrf;
            return copy;
        }
    }

    /**
     * 查询指定套件的历史趋势。
     *
     * @param projectId 项目。
     * @param suiteId 套件。
     * @param sutId 可选目标。
     * @param days 窗口天数。
     * @param performanceOnly 仅性能模式。
     * @param sampling 可选采样百分比。
     * @return 趋势点。
     */
    public List<TrendPointVO> trends(String projectId, String suiteId, String sutId,
            int days, boolean performanceOnly, Integer sampling) {
        String path = project(projectId) + "/suites/" + id(suiteId) + "/trends?windowDays=" + days
                + "&performanceOnly=" + performanceOnly + (sutId == null ? "" : "&sutId=" + id(sutId))
                + (sampling == null ? "" : "&samplingPercent=" + sampling);
        return get(path, new TypeReference<>() {}, deadline(budget));
    }
}
