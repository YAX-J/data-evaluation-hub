package com.hub.eval.evaluator.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.enums.EvalMode;
import com.hub.core.enums.PluginCapability;
import com.hub.core.enums.PluginKind;
import com.hub.core.model.DataSample;
import com.hub.core.spi.eval.PointwiseEvaluator;
import com.hub.core.spi.registry.PluginDescriptorProvider;
import com.hub.core.vo.eval.MetricScore;
import com.hub.core.vo.sut.PredictionResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 注册代码与 SQL 的隔离评测插件。 */
@Configuration(proxyBeanMethods = false)
@RequiredArgsConstructor
public class SandboxEvaluators {

    /** Python 单元测试入口，候选只接收函数输入，官方参考断言保留在父解释器。 */
    private static final String PYTHON = """
            import ctypes, json, subprocess, sys
            data = json.load(sys.stdin)
            # Linux 上禁止候选通过同 UID 的进程内存和文件描述符读取父进程评测数据。
            if ctypes.CDLL(None).prctl(4, 0, 0, 0, 0) != 0:
                raise RuntimeError("cannot isolate judge process")
            runner = '''
            import contextlib, json, sys
            request = json.load(sys.stdin)
            output = sys.stdout
            with contextlib.redirect_stdout(sys.stderr):
                scope = {}
                exec(request["source"], scope)
                function = scope[request["entry"]]
                result = [function(*arguments) for arguments in request["args"]]
            json.dump(result, output, allow_nan=False)
            '''
            def run(arguments):
                request = json.dumps({"source": data["source"], "entry": data["entry"], "args": arguments})
                process = subprocess.Popen([sys.executable, "-I", "-B", "-c", runner],
                                           stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
                with process:
                    try:
                        process.stdin.write(request.encode("utf-8"))
                        process.stdin.close()
                        answer = process.stdout.read(262145)
                        if len(answer) > 262144 or process.wait(timeout=2) != 0:
                            raise ValueError("invalid candidate output")
                    finally:
                        if process.poll() is None:
                            process.kill()
                    result = json.loads(answer)
                    if not isinstance(result, list) or len(result) != len(arguments):
                        raise ValueError("invalid candidate result")
                    return result
            if "test" in data:
                tests = {}
                exec(data["test"], tests)
                tests["check"](lambda *args: run([args])[0])
                result = True
            else:
                result = run(data["args"])
            json.dump(result, sys.stdout, allow_nan=False)
            """;

    /** SQL 仅在无外部连接的内存 SQLite 中运行，候选只能读取冻结夹具。 */
    private static final String SQL = """
            import sqlite3, json, sys
            data = json.load(sys.stdin)
            database = sqlite3.connect(':memory:')
            def isolated(action, first, second, name, source):
                if action in (sqlite3.SQLITE_ATTACH, sqlite3.SQLITE_DETACH, sqlite3.SQLITE_PRAGMA):
                    return sqlite3.SQLITE_DENY
                if action == sqlite3.SQLITE_FUNCTION and second in ('load_extension', 'writefile', 'readfile'):
                    return sqlite3.SQLITE_DENY
                return sqlite3.SQLITE_OK
            database.set_authorizer(isolated)
            database.executescript(data['fixture'])
            database.set_authorizer(None)
            database.execute('PRAGMA query_only = ON')
            def read_only(action, first, second, name, source):
                if action not in (sqlite3.SQLITE_SELECT, sqlite3.SQLITE_READ, sqlite3.SQLITE_FUNCTION,
                                   sqlite3.SQLITE_RECURSIVE):
                    return sqlite3.SQLITE_DENY
                return isolated(action, first, second, name, source)
            database.set_authorizer(read_only)
            def rows(query):
                result = database.execute(query).fetchmany(1001)
                if len(result) > 1000:
                    raise ValueError('too many rows')
                return result
            json.dump({'expected': rows(data['reference']), 'actual': rows(data['statement'])},
                      sys.stdout, allow_nan=False)
            """;

    /** 容器进程边界。 */
    private final DockerSandbox sandbox;

    /** 比对结构化值。 */
    private final ObjectMapper json;

    /** @return 代码单次正确率。 */
    @Bean
    public PointwiseEvaluator passAtOne() {
        return new CodeMetric("pass-at-1", true);
    }

    /** @return 代码 pass@k 无偏估计。 */
    @Bean
    public PointwiseEvaluator passAtK() {
        return new CodeMetric("pass-at-k", false);
    }

    /** @return 隔离 SQL 结果集比对。 */
    @Bean
    public PointwiseEvaluator sqlExecution() {
        return new SqlMetric();
    }

    /**
     * 计算 pass@k 等价乘积，避免阶乘溢出。
     *
     * @param size 候选数量。
     * @param passed 通过数量。
     * @param k 抽取数量。
     * @return 无偏通过概率。
     */
    static double passProbability(int size, int passed, int k) {
        if (k <= 0 || k > size || passed < 0 || passed > size) {
            throw new IllegalArgumentException("pass@k 候选数量或 k 无效");
        }
        if (size - passed < k) {
            return 1;
        }
        double failure = 1;
        for (int index = 0; index < k; index++) {
            failure *= (double) (size - passed - index) / (size - index);
        }
        return 1 - failure;
    }

    /**
     * 从模型答案提取原始代码或单一 Markdown 代码围栏。
     *
     * @param value 候选文本。
     * @param language 允许的语言围栏标识。
     * @return 隔离执行输入。
     */
    private String extract(Object value, String language) {
        if (!(value instanceof String text) || text.isBlank() || text.length() > 65536) {
            throw new IllegalArgumentException("缺少有界候选代码");
        }
        String stripped = text.strip();
        if (!stripped.contains("```")) {
            return stripped;
        }
        var pattern = java.util.regex.Pattern.compile("(?s)```(?:"
                + language + ")?[ \\t]*\\R(.*?)\\R?```");
        var matches = pattern.matcher(stripped);
        if (!matches.find()) {
            throw new IllegalArgumentException("未找到支持的代码围栏");
        }
        String result = matches.group(1);
        if (matches.find()) {
            throw new IllegalArgumentException("候选包含多个代码围栏");
        }
        return result;
    }

    /**
     * 比较无序行多重集合，保留重复行。
     *
     * @param expected 参考行。
     * @param actual 候选行。
     * @param ordered 是否要求相同顺序。
     * @return 是否等价。
     */
    private boolean sameRows(JsonNode expected, JsonNode actual, boolean ordered) {
        if (!expected.isArray() || !actual.isArray() || expected.size() != actual.size()) {
            return false;
        }
        if (ordered) {
            return expected.equals(actual);
        }
        var remaining = new java.util.HashMap<JsonNode, Integer>();
        expected.forEach(row -> remaining.merge(row, 1, Integer::sum));
        actual.forEach(row -> remaining.merge(row, -1, Integer::sum));
        return remaining.values().stream().allMatch(count -> count == 0);
    }

    /** 共用固定沙箱指标元数据。 */
    private abstract static class Metric implements PointwiseEvaluator, PluginDescriptorProvider {

        /** 指标标识。 */
        private final String id;

        /**
         * 建立一个稳定的沙箱指标。
         *
         * @param name 指标短名。
         */
        private Metric(String name) {
            id = "hub.sandbox." + name;
        }

        /** {@inheritDoc} */
        @Override
        public String id() {
            return id;
        }

        /** {@inheritDoc} */
        @Override
        public String version() {
            return "1.0.0";
        }

        /** {@inheritDoc} */
        @Override
        public EvalMode evalMode() {
            return EvalMode.POINTWISE;
        }

        /** {@inheritDoc} */
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor(id(), version(), id(), "隔离容器评测", PluginKind.EVALUATOR,
                    PluginCapability.POINTWISE, Map.of("type", "object"));
        }

        /**
         * 创建统一分值。
         *
         * @param value 归一化通过概率。
         * @return 安全指标结果。
         */
        protected MetricScore result(double value) {
            return new MetricScore(id(), value, value, value == 1,
                    value == 1 ? "隔离测试全部通过" : "隔离测试未全部通过");
        }
    }

    /** 以固定函数入口执行测试，结构化金标由容器外比较。 */
    private final class CodeMetric extends Metric {

        /** 是否只检查首个候选。 */
        private final boolean firstOnly;

        /**
         * 初始化代码评测模式。
         *
         * @param name 指标名。
         * @param firstOnly 是否只检查首候选。
         */
        private CodeMetric(String name, boolean firstOnly) {
            super(name);
            this.firstOnly = firstOnly;
        }

        /** {@inheritDoc} */
        @Override
        public MetricScore evaluate(DataSample sample, PredictionResult prediction, EvaluationContext context) {
            var payload = sample.getPayload();
            if (!(payload.get("entry_point") instanceof String entry) || !entry.matches("[A-Za-z_][A-Za-z0-9_]{0,63}")) {
                throw new IllegalArgumentException("缺少固定 Python 函数入口");
            }
            var output = prediction.getOutput();
            Object candidate = output.getOrDefault("text", output.get("value"));
            List<?> candidates = output.get("candidates") instanceof List<?> values ? values
                    : java.util.Collections.singletonList(candidate);
            if (candidates.isEmpty() || candidates.size() > 16) {
                throw new IllegalArgumentException("候选数量不合法");
            }
            if (firstOnly) {
                return result(passes(payload, entry, candidates.getFirst()) ? 1 : 0);
            }
            Object configured = context.getParameters().getOrDefault("k", 1);
            if (!(configured instanceof Number number) || number.intValue() < 1 || number.intValue() > candidates.size()
                    || number.doubleValue() != number.intValue()) {
                throw new IllegalArgumentException("pass@k 的 k 无效");
            }

            int passed = 0;
            for (var value : candidates) {
                if (passes(payload, entry, value)) {
                    passed++;
                }
            }
            return result(passProbability(candidates.size(), passed, number.intValue()));
        }

        /**
         * 真实运行指定结构化用例或 HumanEval 官方 check。
         *
         * @param payload 发布样本。
         * @param entry 目标函数。
         * @param candidate 生成候选。
         * @return 是否通过。
         */
        private boolean passes(Map<String, Object> payload, String entry, Object candidate) {
            String source = extract(candidate, "python|py");
            if (payload.get("test") instanceof String test && !test.isBlank()) {
                if (!java.util.regex.Pattern.compile("(?m)^\\s*def\\s+" + entry + "\\s*\\(").matcher(source).find()
                        && payload.get("prompt") instanceof String prefix) {
                    source = prefix + (source.startsWith("    ") ? "" : "    ") + source;
                }
                var checked = sandbox.run(PYTHON, Map.of("source", source, "entry", entry, "test", test));
                return checked != null && checked.isBoolean() && checked.booleanValue();
            }
            if (!(payload.get("tests") instanceof List<?> tests) || tests.isEmpty() || tests.size() > 100) {
                throw new IllegalArgumentException("缺少结构化 Python 单元测试");
            }
            var args = new ArrayList<>();
            var expected = new ArrayList<>();
            for (Object item : tests) {
                if (!(item instanceof Map<?, ?> test) || !(test.get("args") instanceof List<?> arguments)
                        || !test.containsKey("expected")) {
                    throw new IllegalArgumentException("Python 单元测试格式错误");
                }
                args.add(arguments);
                expected.add(test.get("expected"));
            }
            var answer = sandbox.run(PYTHON, Map.of("source", source, "entry", entry, "args", args));
            return json.valueToTree(expected).equals(answer);
        }
    }

    /** 从同一只读数据库执行候选和基准查询。 */
    private final class SqlMetric extends Metric {

        /** 创建 SQL 指标。 */
        private SqlMetric() {
            super("sql-execution");
        }

        /** {@inheritDoc} */
        @Override
        public MetricScore evaluate(DataSample sample, PredictionResult prediction, EvaluationContext context) {
            var payload = sample.getPayload();
            if (!(payload.get("sqliteSetup") instanceof String fixture)
                    || !(payload.get("referenceSql") instanceof String reference)) {
                throw new IllegalArgumentException("缺少 SQL 隔离夹具或参考查询");
            }
            var output = prediction.getOutput();
            String statement = extract(output.getOrDefault("text", output.get("value")), "sql");
            var results = sandbox.run(SQL, Map.of("fixture", fixture, "reference", reference, "statement", statement));
            boolean passed = results != null && sameRows(results.path("expected"), results.path("actual"),
                    Boolean.TRUE.equals(context.getParameters().get("ordered")));
            return result(passed ? 1 : 0);
        }
    }
}
