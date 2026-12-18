package com.hub.sdk.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.hub.core.contract.DataContract;
import com.hub.core.dto.dataset.DatasetImportRequest;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.dto.gate.GateRunRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.GateStatus;
import com.hub.core.enums.TaskStatus;
import com.hub.core.vo.gate.GateAuditVO;
import com.hub.sdk.client.HubClient;
import com.hub.sdk.client.HubClientException;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Function;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.ScopeType;
import picocli.CommandLine.Spec;

/** 数据评测中心命令行入口，业务失败与调用异常使用不同退出码。 */
@Command(name = "hub", mixinStandardHelpOptions = true, description = "数据评测中心客户端",
        subcommands = {HubCli.Dataset.class, HubCli.Eval.class, HubCli.Gate.class})
public final class HubCli implements Callable<Integer> {

    /** 业务通过。 */
    static final int PASS = 0;

    /** 门禁明确阻断。 */
    static final int FAIL = 1;

    /** 请求、评测或配置出错，需要 CI 人工判断。 */
    static final int ERROR = 2;

    /** 受控读取调用进程环境，凭证不接受命令行参数。 */
    private final Function<String, String> environment;

    /** 写入结构化输出和读取可选导入契约。 */
    private final ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    /** 配置在根或子命令上的网关地址。 */
    @Option(names = "--endpoint", scope = ScopeType.INHERIT, description = "Hub 网关地址，默认 HUB_ENDPOINT")
    private URI endpoint;

    /** 所有业务操作都要求项目。 */
    @Option(names = "--project", scope = ScopeType.INHERIT, description = "项目 ID，默认 HUB_PROJECT_ID")
    private String projectId;

    /** 每次 HTTP 的时间上限。 */
    @Option(names = "--request-timeout-seconds", scope = ScopeType.INHERIT, defaultValue = "15",
            description = "单次 HTTP 请求超时秒数")
    private long requestTimeout;

    /** 根命令的输出通道。 */
    @Spec
    private CommandSpec spec;

    /**
     * 使用供定制启动或测试提供的环境读取方式。
     *
     * @param environment 环境项读取器。
     */
    private HubCli(Function<String, String> environment) {
        this.environment = environment;
    }

    /**
     * 独立 JAR 进程入口。
     *
     * @param args CLI 参数。
     */
    public static void main(String[] args) {
        System.exit(commandLine(System::getenv).execute(args));
    }

    /**
     * 构造与进程入口使用相同错误和退出码约定的 Picocli 实例。
     *
     * @param environment 环境项读取器。
     * @return CLI 命令树。
     */
    public static CommandLine commandLine(Function<String, String> environment) {
        return new CommandLine(new HubCli(environment))
                .setParameterExceptionHandler((exception, args) -> {
                    exception.getCommandLine().getErr().println("参数不合法，请用 --help 查看命令格式");
                    return ERROR;
                })
                .setExecutionExceptionHandler((exception, cli, args) -> {
                    if (exception instanceof HubClientException failure) {
                        cli.getErr().println("平台操作失败 [" + failure.getCode() + "]"
                                + (failure.getRequestId() == null ? "" : " 请求 " + failure.getRequestId()));
                    } else {
                        cli.getErr().println("命令执行失败，请检查项目、凭证、参数和文件");
                    }
                    return ERROR;
                });
    }

    /** {@inheritDoc} */
    @Override
    public Integer call() {
        spec.commandLine().usage(spec.commandLine().getOut());
        return ERROR;
    }

    /**
     * 根据明确的网关地址和唯一的环境认证来源创建客户端。
     *
     * @return SDK 客户端实例。
     */
    private HubClient client() {
        URI uri = endpoint == null ? URI.create(required(environment.apply("HUB_ENDPOINT"))) : endpoint;
        var builder = HubClient.builder(uri).requestTimeout(Duration.ofSeconds(requestTimeout));
        String token = environment.apply("HUB_API_TOKEN");
        String account = environment.apply("HUB_USERNAME");
        String password = environment.apply("HUB_PASSWORD");
        String session = environment.apply("HUB_SESSION");
        String csrf = environment.apply("HUB_CSRF_TOKEN");
        if (token != null) {
            builder.apiToken(token);
        }
        if (account != null || password != null) {
            builder.login(account, password);
        }
        if (session != null || csrf != null) {
            builder.session(session, csrf);
        }
        return builder.build();
    }

    /**
     * 取得显式的项目边界。
     *
     * @return 项目 ID。
     */
    private String project() {
        return required(projectId == null ? environment.apply("HUB_PROJECT_ID") : projectId);
    }

    /**
     * 快速拒绝缺失的必填设置。
     *
     * @param value 配置值。
     * @return 非空值。
     */
    private static String required(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("必填配置缺失");
        }
        return value;
    }

    /**
     * 从当前子命令找到共享配置。
     *
     * @param spec 子命令模型。
     * @return 根命令。
     */
    private static HubCli root(CommandSpec spec) {
        return (HubCli) spec.root().userObject();
    }

    /**
     * 保留用户提供的跨进程幂等键，缺省时为当前调用生成一枚键。
     *
     * @param value 显式请求键。
     * @return 可用于请求的键。
     */
    private static String key(String value) {
        return value == null ? UUID.randomUUID().toString() : value;
    }

    /**
     * 使用命令的配置输出通道写 JSON，不混入运行日志。
     *
     * @param spec 当前子命令。
     * @param value 平台结果。
     * @throws Exception JSON 序列化失败。
     */
    private void print(CommandSpec spec, Object value) throws Exception {
        spec.commandLine().getOut().println(json.writeValueAsString(value));
    }

    /** 数据集命令分组。 */
    @Command(name = "dataset", mixinStandardHelpOptions = true, subcommands = DatasetPush.class)
    static final class Dataset implements Callable<Integer> {

        /** 分组帮助输出。 */
        @Spec
        private CommandSpec spec;

        /** {@inheritDoc} */
        @Override
        public Integer call() {
            spec.commandLine().usage(spec.commandLine().getOut());
            return ERROR;
        }
    }

    /** 评测命令分组。 */
    @Command(name = "eval", mixinStandardHelpOptions = true, subcommands = {EvalRun.class, EvalWatch.class, EvalTrends.class})
    static final class Eval implements Callable<Integer> {

        /** 分组帮助输出。 */
        @Spec
        private CommandSpec spec;

        /** {@inheritDoc} */
        @Override
        public Integer call() {
            spec.commandLine().usage(spec.commandLine().getOut());
            return ERROR;
        }
    }

    /** 门禁命令分组。 */
    @Command(name = "gate", mixinStandardHelpOptions = true, subcommands = GateCheck.class)
    static final class Gate implements Callable<Integer> {

        /** 分组帮助输出。 */
        @Spec
        private CommandSpec spec;

        /** {@inheritDoc} */
        @Override
        public Integer call() {
            spec.commandLine().usage(spec.commandLine().getOut());
            return ERROR;
        }
    }

    /** 导入或评测的共享轮询选项。 */
    static final class WaitOptions {

        /** 提交后等待真实终态。 */
        @Option(names = "--wait", description = "等待任务执行到终态")
        private boolean wait;

        /** 服务端执行与轮询的等待上限。 */
        @Option(names = "--wait-seconds", defaultValue = "300", description = "任务完成等待秒数")
        private long seconds;

        /** 任务状态读取间隔。 */
        @Option(names = "--poll-millis", defaultValue = "1000", description = "状态轮询间隔毫秒")
        private long millis;

        /**
         * 获取总等待时长。
         *
         * @return 等待时间。
         */
        private Duration timeout() {
            return Duration.ofSeconds(seconds);
        }

        /**
         * 获取状态轮询间隔。
         *
         * @return 轮询间隔。
         */
        private Duration interval() {
            return Duration.ofMillis(millis);
        }
    }

    /** dataset push 创建真实导入任务，可等待处理完成。 */
    @Command(name = "push", mixinStandardHelpOptions = true, description = "上传文件并创建数据导入任务")
    static final class DatasetPush implements Callable<Integer> {

        /** 目标数据集。 */
        @Option(names = "--dataset", required = true)
        private String dataset;

        /** 新版本名称。 */
        @Option(names = "--version", required = true)
        private String version;

        /** 输入文件。 */
        @Option(names = "--file", required = true)
        private Path file;

        /** 默认数据分区。 */
        @Option(names = "--split", required = true)
        private DataSplit split;

        /** 可选的已发布父版本。 */
        @Option(names = "--parent-version")
        private String parent;

        /** 可选的字段契约 JSON 文件。 */
        @Option(names = "--contract")
        private Path contract;

        /** CI 跨进程重做操作时可复用。 */
        @Option(names = "--idempotency-key")
        private String idempotencyKey;

        /** 常用轮询配置。 */
        @Mixin
        private WaitOptions wait;

        /** 输出关联。 */
        @Spec
        private CommandSpec spec;

        /** {@inheritDoc} */
        @Override
        public Integer call() throws Exception {
            var cli = root(spec);
            DataContract mapping = null;
            if (contract != null) {
                try (var input = Files.newInputStream(contract)) {
                    mapping = cli.json.readValue(input, DataContract.class);
                }
            }
            var options = new DatasetImportRequest(version, split, parent, mapping);
            try (var client = cli.client()) {
                var task = client.uploadDataset(cli.project(), dataset, file, options, key(idempotencyKey));
                if (wait.wait) {
                    task = client.awaitImport(cli.project(), dataset, task.getId(), wait.timeout(), wait.interval());
                }
                cli.print(spec, task);
                return !wait.wait || task.getStatus() == TaskStatus.SUCCEEDED ? PASS : ERROR;
            }
        }
    }

    /** eval run 提交基于固定套件的评测。 */
    @Command(name = "run", mixinStandardHelpOptions = true, description = "提交评测任务，可等待真实结果")
    static final class EvalRun implements Callable<Integer> {

        /** 固定评测套件。 */
        @Option(names = "--suite", required = true)
        private String suite;

        /** 一个或多个固定被测版本，可用逗号分隔。 */
        @Option(names = "--sut", required = true, split = ",")
        private List<String> targets;

        /** 当前评测的显示名称。 */
        @Option(names = "--name", defaultValue = "SDK evaluation")
        private String name;

        /** 传递真实请求的并发参数。 */
        @Option(names = "--concurrency", defaultValue = "8")
        private int concurrency;

        /** 固定套件的取样比例。 */
        @Option(names = "--sampling-rate", defaultValue = "1")
        private BigDecimal samplingRate;

        /** 预占的 Token 数量。 */
        @Option(names = "--token-budget", required = true)
        private long tokenBudget;

        /** 发布候选的完整提交摘要。 */
        @Option(names = "--commit-sha")
        private String commitSha;

        /** 性能验收禁止复用预测缓存。 */
        @Option(names = "--performance")
        private boolean performanceMode;

        /** 成功后直接输出评测报告。 */
        @Option(names = "--report", description = "等待成功后输出评测报告 JSON")
        private boolean report;

        /** 可跨进程复用的请求键。 */
        @Option(names = "--idempotency-key")
        private String idempotencyKey;

        /** 常用轮询配置。 */
        @Mixin
        private WaitOptions wait;

        /** 输出关联。 */
        @Spec
        private CommandSpec spec;

        /** {@inheritDoc} */
        @Override
        public Integer call() throws Exception {
            var cli = root(spec);
            var req = new EvalRunRequest();
            req.setName(name);
            req.setSuiteId(suite);
            req.setSutIds(targets);
            req.setConcurrency(concurrency);
            req.setSamplingRate(samplingRate);
            req.setTokenBudget(tokenBudget);
            req.setCommitSha(commitSha);
            req.setPerformanceMode(performanceMode);
            if (tokenBudget <= 0) {
                return ERROR;
            }
            try (var client = cli.client()) {
                var task = client.startEvaluation(cli.project(), req, key(idempotencyKey));
                if (wait.wait || report) {
                    task = client.awaitEvaluation(cli.project(), task.getId(), wait.timeout(), wait.interval());
                    if (task.getStatus() != TaskStatus.SUCCEEDED) {
                        cli.print(spec, task);
                        return ERROR;
                    }
                }
                if (report) {
                    cli.print(spec, client.getReport(cli.project(), task.getId()));
                } else {
                    cli.print(spec, task);
                }
                return PASS;
            }
        }
    }

    /** gate check 使用远程不可变审计作为流水线退出依据。 */
    @Command(name = "check", mixinStandardHelpOptions = true, description = "执行门禁并输出判定摘要")
    static final class GateCheck implements Callable<Integer> {

        /** 现有门禁策略。 */
        @Option(names = "--policy", required = true)
        private String policy;

        /** 候选评测任务。 */
        @Option(names = "--task", required = true)
        private String task;

        /** 多被测版本任务中选中的固定版本。 */
        @Option(names = "--sut")
        private String sut;

        /** 当前 CI 发布提交。 */
        @Option(names = "--commit-sha", required = true)
        private String commitSha;

        /** 可选的合并请求编号。 */
        @Option(names = "--mr-id")
        private String mrId;

        /** 可选的流水线归档链接。 */
        @Option(names = "--pipeline-url")
        private String pipelineUrl;

        /** 请求幂等键。 */
        @Option(names = "--idempotency-key")
        private String idempotencyKey;

        /** 对外工具消费完整 JSON。 */
        @Option(names = "--json", description = "输出完整审计 JSON")
        private boolean outputJson;

        /** 输出关联。 */
        @Spec
        private CommandSpec spec;

        /** {@inheritDoc} */
        @Override
        public Integer call() throws Exception {
            var cli = root(spec);
            var request = new GateRunRequest();
            request.setTaskId(task);
            request.setSutId(sut);
            request.setCommitSha(commitSha);
            request.setMrId(mrId);
            request.setPipelineUrl(pipelineUrl);
            GateAuditVO audit;
            try (var client = cli.client()) {
                audit = client.checkGate(cli.project(), policy, request, key(idempotencyKey));
            }
            if (audit.getStatus() == null || !commitSha.equals(audit.getCommitSha())
                    || !task.equals(audit.getTaskId()) || !policy.equals(audit.getPolicyId())
                    || (sut != null && !sut.equals(audit.getSutId()))) {
                return ERROR;
            }
            if (outputJson) {
                cli.print(spec, audit);
            } else {
                markdown(audit);
            }
            return switch (audit.getStatus()) {
                case PASS -> PASS;
                case FAIL -> FAIL;
                case WARN -> ERROR;
            };
        }

        /**
         * 输出可供流水线使用的合法规则 Markdown 摘要。
         *
         * @param audit 已保存的审计。
         */
        private void markdown(GateAuditVO audit) {
            var output = spec.commandLine().getOut();
            output.println("## 质量门禁 " + audit.getStatus());
            output.println();
            if (audit.getStatus() == GateStatus.WARN) {
                output.println("存在无法确认的规则，CI 需要按发布策略处理。");
                output.println();
            }
            output.println("| 指标 | 状态 | 当前值 | 基线值 | 原因 |");
            output.println("| --- | --- | ---: | ---: | --- |");
            if (audit.getRuleResults() != null) {
                for (var rule : audit.getRuleResults()) {
                    output.println("| " + escaped(rule.getMetric()) + " | " + rule.getStatus()
                            + " | " + escaped(rule.getCurrentValue()) + " | " + escaped(rule.getBaselineValue())
                            + " | " + escaped(rule.getReason()) + " |");
                }
            }
        }

        /**
         * 将外部规则文案限制在单个 Markdown 单元格内。
         *
         * @param value 平台规则值。
         * @return 安全文本。
         */
        private String escaped(Object value) {
            return value == null ? "—" : value.toString().replace("&", "&amp;").replace("<", "&lt;")
                    .replace(">", "&gt;").replace("\\", "\\\\").replace("|", "\\|")
                    .replaceAll("[\\r\\n\\p{Cntrl}]", " ");
        }
    }

    /** 等待既有评测终态。 */
    @Command(name = "watch", mixinStandardHelpOptions = true)
    static final class EvalWatch implements Callable<Integer> {

        /** 任务标识。 */
        @Option(names = "--task", required = true)
        private String task;

        /** 轮询参数。 */
        @Mixin
        private WaitOptions wait;

        /** 当前命令。 */
        @Spec
        private CommandSpec spec;

        /** {@inheritDoc} */
        @Override
        public Integer call() throws Exception {
            var cli = root(spec);
            try (var client = cli.client()) {
                var result = client.awaitEvaluation(cli.project(), task, wait.timeout(), wait.interval());
                cli.print(spec, result);
                return result.getStatus() == TaskStatus.SUCCEEDED ? PASS : ERROR;
            }
        }
    }

    /** 输出套件指标趋势。 */
    @Command(name = "trends", mixinStandardHelpOptions = true)
    static final class EvalTrends implements Callable<Integer> {

        /** 套件。 */
        @Option(names = "--suite", required = true)
        private String suite;

        /** 可选被测对象。 */
        @Option(names = "--sut")
        private String sut;

        /** 窗口天数。 */
        @Option(names = "--window-days", defaultValue = "30")
        private int days;

        /** 仅限性能模式。 */
        @Option(names = "--performance-only")
        private boolean performance;

        /** 可选采样百分比。 */
        @Option(names = "--sampling-percent")
        private Integer sampling;

        /** 当前命令。 */
        @Spec
        private CommandSpec spec;

        /** {@inheritDoc} */
        @Override
        public Integer call() throws Exception {
            var cli = root(spec);
            try (var client = cli.client()) {
                cli.print(spec, client.trends(cli.project(), suite, sut, days, performance, sampling));
                return PASS;
            }
        }
    }
}
