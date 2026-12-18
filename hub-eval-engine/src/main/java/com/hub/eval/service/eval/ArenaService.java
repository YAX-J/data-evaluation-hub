package com.hub.eval.service.eval;

import com.hub.core.vo.eval.ArenaRatingVO;
import com.hub.core.bo.eval.InferenceSampleOutcome;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.dto.eval.ArenaCreateRequest;
import com.hub.core.dto.eval.ArenaVoteRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Modality;
import com.hub.core.enums.PairwiseOutcome;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import com.hub.core.spi.eval.PairwiseEvaluator;
import com.hub.core.vo.eval.ArenaPairVO;
import com.hub.core.vo.eval.ArenaQueueItemVO;
import com.hub.core.vo.eval.ArenaResultVO;
import com.hub.core.vo.sut.PredictionResult;
import com.hub.core.vo.sut.SutRegistrationVO;
import com.hub.eval.evaluator.judge.JudgeEvaluators;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.eval.mapper.sut.SutRegistryMapper;
import com.hub.eval.service.registry.RuntimePluginCatalog;
import com.hub.eval.sut.SutFingerprint;
import com.hub.infra.security.ProjectAuthorizationFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.text.Normalizer;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 管理项目盲测的匿名分发、独立投票与封箱结果。 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
public class ArenaService {

    /** 项目评测数据库。 */
    private final NamedParameterJdbcTemplate jdbc;

    /** 持久化评测套件和来源任务。 */
    private final EvaluationStore evaluations;

    /** 仅用于识别和移除项目模型标识。 */
    private final SutRegistryMapper targets;

    /** 已部署成对裁判。 */
    private final RuntimePluginCatalog plugins;

    /** 安全 JSON 解析。 */
    private final ObjectMapper json;

    /**
     * 从同一套件评测的两组预测中生成匿名工作项。
     *
     * @param project 项目。
     * @param input 候选来源及评审参数。
     * @param http 当前用户请求。
     * @return 实际新增数量。
     */
    public int create(String project, ArenaCreateRequest input, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.EVAL_WRITE);
        var run = evaluations.run(project, input.getEvaluationId());
        var ordering = List.of(input.getFirstSutId(), input.getSecondSutId()).stream().sorted().toList();
        String first = ordering.getFirst();
        String second = ordering.getLast();
        String left = run.getChildren().get(first);
        String right = run.getChildren().get(second);
        if (left == null || right == null || first.equals(second)
                || (input.isAutoJudge() && input.getCount() > 5)) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "请选择同一评测中的两个不同候选");
        }

        var identifiers = new ArrayList<String>();
        for (String id : ordering) {
            var target = targets.find(project, id).orElseThrow(this::missing);
            identifiers.addAll(identifiers(target));
        }
        var dimensions = input.getDimensions() == null ? List.<String>of() : input.getDimensions().stream()
                .map(value -> anonymize(value, identifiers)).distinct().toList();
        var candidates = jdbc.queryForList("""
                SELECT a.sample_id, a.sample_prompt, a.result_json->>'prediction_json' AS first_answer,
                    b.result_json->>'prediction_json' AS second_answer
                FROM inference_sample_checkpoints a JOIN inference_sample_checkpoints b
                    ON b.project_id = a.project_id AND b.sample_id = a.sample_id
                WHERE a.project_id = :project AND a.task_id = :left AND b.task_id = :right
                  AND a.succeeded AND b.succeeded AND a.sample_prompt IS NOT NULL
                  AND NOT EXISTS (SELECT 1 FROM evaluation_arena_pairs p
                    WHERE p.project_id = a.project_id AND p.eval_task_id = :eval
                      AND p.first_target = :first AND p.second_target = :second AND p.sample_id = a.sample_id)
                ORDER BY a.sample_id LIMIT :limit
                """, Map.of("project", project, "left", left, "right", right, "eval", run.getId(),
                "first", first, "second", second, "limit", input.getCount() * 4));

        int created = 0;
        for (var candidate : candidates) {
            String leftText = content((String) candidate.get("first_answer"));
            String rightText = content((String) candidate.get("second_answer"));
            if (leftText == null || rightText == null) {
                continue;
            }
            String sampleId = (String) candidate.get("sample_id");
            String prompt = anonymize((String) candidate.get("sample_prompt"), identifiers);
            String firstText = anonymize(leftText, identifiers);
            String secondText = anonymize(rightText, identifiers);
            var billing = new InferenceSampleOutcome(null, null, null, null, 0);
            String judgment = input.isAutoJudge()
                    ? judge(project, run.getRequest().getSuiteId(), run.getId(), sampleId, prompt, firstText, secondText, billing) : null;
            var values = new MapSqlParameterSource("project", project).addValue("pair", UUID.randomUUID())
                    .addValue("seed", UUID.randomUUID()).addValue("task", run.getId()).addValue("sample", sampleId)
                    .addValue("first", first).addValue("second", second).addValue("prompt", prompt)
                    .addValue("left", firstText).addValue("right", secondText).addValue("dimensions", evaluations.encode(dimensions))
                    .addValue("required", input.getVotesRequired()).addValue("expires", OffsetDateTime.now().plusMinutes(input.getTtlMinutes()))
                    .addValue("judge", judgment).addValue("tokens", billing.getJudgeTokens())
                    .addValue("unmetered", billing.getUnmeteredJudgments());
            created += jdbc.update("""
                    INSERT INTO evaluation_arena_pairs (project_id, pair_id, swap_seed, eval_task_id, sample_id,
                        first_target, second_target, prompt, first_answer, second_answer, dimensions,
                        votes_required, expires_at, judge_outcome, judge_tokens, unmetered_judgments)
                    VALUES (:project, :pair, :seed, :task, :sample, :first, :second, :prompt, :left, :right,
                        CAST(:dimensions AS jsonb), :required, :expires, :judge, :tokens, :unmetered)
                    ON CONFLICT (project_id, eval_task_id, first_target, second_target, sample_id) DO NOTHING
                    """, values);
            if (created >= input.getCount()) {
                break;
            }
        }
        return created;
    }

    /**
     * 按评审员分发尚未投票、未到期的匿名对比。
     *
     * @param project 项目。
     * @param http 已授权评审请求。
     * @return 匿名对比或空。
     */
    public ArenaPairVO next(String project, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.ARENA_REVIEW);
        String subject = (String) http.getAttribute("hub.subject");
        return jdbc.query("""
                SELECT pair.pair_id, pair.swap_seed, pair.prompt, pair.first_answer, pair.second_answer,
                    pair.dimensions, pair.expires_at
                FROM evaluation_arena_pairs pair WHERE pair.project_id = :project AND pair.state = 'OPEN'
                  AND pair.expires_at > now()
                  AND NOT EXISTS (SELECT 1 FROM evaluation_arena_votes vote WHERE vote.project_id = pair.project_id
                    AND vote.pair_id = pair.pair_id AND vote.voter_id = :subject)
                ORDER BY pair.expires_at, pair.pair_id LIMIT 1
                """, Map.of("project", project, "subject", subject), (row, index) -> {
                    boolean swap = swapped(row.getString("swap_seed"), subject);
                    String first = row.getString("first_answer");
                    String second = row.getString("second_answer");
                    return new ArenaPairVO(row.getString("pair_id"), row.getString("prompt"),
                            swap ? second : first, swap ? first : second, dimensions(row.getString("dimensions")),
                            row.getObject("expires_at", OffsetDateTime.class));
                }).stream().findFirst().orElse(null);
    }

    /**
     * 列出近期工作项的匿名仲裁状态。
     *
     * @param project 项目。
     * @param evaluation 来源任务。
     * @param http 已鉴权请求。
     * @return 无候选身份的队列元数据。
     */
    public List<ArenaQueueItemVO> queue(String project, String evaluation, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.EVAL_WRITE);
        return jdbc.query("""
                SELECT pair_id, state, expires_at, (SELECT count(*) FROM evaluation_arena_votes vote
                  WHERE vote.project_id = pair.project_id AND vote.pair_id = pair.pair_id) AS votes
                FROM evaluation_arena_pairs pair WHERE project_id = :project AND eval_task_id = :evaluation
                ORDER BY expires_at DESC, pair_id LIMIT 100
                """, Map.of("project", project, "evaluation", evaluation),
                (row, index) -> new ArenaQueueItemVO(row.getString("pair_id"), row.getString("state"),
                        row.getLong("votes"), row.getObject("expires_at", OffsetDateTime.class)));
    }

    /**
     * 在同一项目锁定工作项并提交一张独立投票。
     *
     * @param project 项目。
     * @param id 匿名对比。
     * @param vote 评审选择。
     * @param http 已授权评审请求。
     */
    @Transactional
    public void vote(String project, UUID id, ArenaVoteRequest vote, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.ARENA_REVIEW);
        String subject = (String) http.getAttribute("hub.subject");
        var values = Map.<String, Object>of("project", project, "id", id);
        var pair = locked(values);
        if (!vote.getScores().keySet().equals(Set.copyOf(dimensions(String.valueOf(pair.get("dimensions")))))) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "评分维度与任务不一致");
        }
        boolean swap = swapped(String.valueOf(pair.get("swap_seed")), subject);
        String preference = switch (vote.getPreference()) {
            case "LEFT" -> swap ? "SECOND" : "FIRST";
            case "RIGHT" -> swap ? "FIRST" : "SECOND";
            default -> vote.getPreference();
        };
        var ballot = Map.of("project", project, "id", id, "subject", subject, "value", preference,
                "reason", vote.getReason() == null ? "" : vote.getReason(), "scores", evaluations.encode(vote.getScores()));
        if (!jdbc.queryForList("""
                SELECT 1 FROM evaluation_arena_votes WHERE project_id = :project AND pair_id = :id
                  AND voter_id = :subject AND preference = :value AND reason = :reason AND scores = CAST(:scores AS jsonb)
                """, ballot).isEmpty()) {
            return;
        }
        if (!"OPEN".equals(pair.get("state")) || Boolean.TRUE.equals(pair.get("expired"))) {
            throw new HubException(ErrorCode.CONFLICT, "盲测已关闭或过期");
        }
        int inserted = jdbc.update("""
                INSERT INTO evaluation_arena_votes (project_id, pair_id, voter_id, preference, reason, scores)
                VALUES (:project, :id, :subject, :value, :reason, CAST(:scores AS jsonb))
                ON CONFLICT (project_id, pair_id, voter_id) DO NOTHING
                """, ballot);
        if (inserted != 1) {
            throw new HubException(ErrorCode.CONFLICT, "此评审员已投票");
        }

        var counts = votes(values);
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        if (total >= ((Number) pair.get("votes_required")).intValue()) {
            var best = counts.entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow();
            double agreement = best.getValue() / (double) total;
            finish(project, id, agreement >= 2.0 / 3 ? "CLOSED" : "REVIEW", best.getKey(), agreement);
        }
    }

    /**
     * 对有足够独立票的仲裁项或已到期任务封箱。
     *
     * @param project 项目。
     * @param id 对比标识。
     * @param outcome 仲裁结论。
     * @param http 已授权请求。
     * @return 封箱投影。
     */
    @Transactional
    public ArenaResultVO close(String project, UUID id, String outcome, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.EVAL_WRITE);
        var values = Map.<String, Object>of("project", project, "id", id);
        var pair = locked(values);
        if ("CLOSED".equals(pair.get("state"))) {
            return result(project, id, pair, values);
        }
        if (!"REVIEW".equals(pair.get("state")) && !Boolean.TRUE.equals(pair.get("expired"))) {
            throw new HubException(ErrorCode.CONFLICT, "只能封箱有争议或已到期的对比");
        }
        if (!Set.of("FIRST", "SECOND", "TIE", "BOTH_BAD").contains(outcome)) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "仲裁结论无效");
        }
        var counts = votes(values);
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        if (total == 0) {
            throw new HubException(ErrorCode.CONFLICT, "没有实际评审票可供结项");
        }
        finish(project, id, "CLOSED", outcome, counts.getOrDefault(outcome, 0L) / (double) total);
        return result(project, id, locked(values), values);
    }

    /**
     * 仅在已封箱后返回可识别的结论。
     *
     * @param project 项目。
     * @param id 对比。
     * @param http 当前请求。
     * @return 最终结论。
     */
    @Transactional(readOnly = true)
    public ArenaResultVO result(String project, UUID id, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.EVAL_WRITE);
        var values = Map.<String, Object>of("project", project, "id", id);
        var pair = jdbc.queryForList("""
                SELECT * FROM evaluation_arena_pairs WHERE project_id = :project AND pair_id = :id AND state = 'CLOSED'
                """, values).stream().findFirst().orElseThrow(this::missing);
        return result(project, id, pair, values);
    }

    /**
     * 使用已封箱且有自动裁判结果的样本计算 Cohen's Kappa。
     *
     * @param project 项目。
     * @param evaluation 聚合任务。
     * @param http 当前请求。
     * @return 可用样本量和一致性统计。
     */
    public Map<String, Object> calibrate(String project, String evaluation, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.EVAL_WRITE);
        var records = jdbc.queryForList("""
                SELECT consensus, judge_outcome FROM evaluation_arena_pairs
                WHERE project_id = :project AND eval_task_id = :evaluation AND state = 'CLOSED'
                  AND judge_outcome IN ('LEFT_WIN', 'RIGHT_WIN', 'TIE')
                  AND consensus IN ('FIRST', 'SECOND', 'TIE')
                ORDER BY pair_id LIMIT 10000
                """, Map.of("project", project, "evaluation", evaluation));
        var automated = new ArrayList<PairwiseOutcome>();
        var humans = new ArrayList<PairwiseOutcome>();
        for (var row : records) {
            var machine = switch ((String) row.get("judge_outcome")) {
                case "LEFT_WIN" -> PairwiseOutcome.LEFT_WIN;
                case "RIGHT_WIN" -> PairwiseOutcome.RIGHT_WIN;
                case "TIE" -> PairwiseOutcome.TIE;
                case null, default -> null;
            };
            // BOTH_BAD 只来自人工闭环，当前自动裁判使用胜负与平局的标签集合。
            var human = switch ((String) row.get("consensus")) {
                case "FIRST" -> PairwiseOutcome.LEFT_WIN;
                case "SECOND" -> PairwiseOutcome.RIGHT_WIN;
                case "TIE" -> PairwiseOutcome.TIE;
                case null, default -> null;
            };
            if (machine != null && human != null) {
                automated.add(machine);
                humans.add(human);
            }
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("count", automated.size());
        result.put("kappa", JudgeEvaluators.kappa(automated, humans));
        return result;
    }

    /**
     * 执行绑定的成对评分，候选顺序由插件内部交换。
     *
     * @param project 项目。
     * @param suite 固定套件。
     * @param task 评测任务。
     * @param sample 样本。
     * @param prompt 匿名题面。
     * @param first 匿名第一候选。
     * @param second 匿名第二候选。
     * @param billing 双向用量。
     * @return 固定候选坐标下的裁判结果。
     */
    private String judge(String project, String suite, String task, String sample, String prompt, String first,
            String second, InferenceSampleOutcome billing) {
        for (var binding : evaluations.bindings(project, suite)) {
            if (plugins.evaluator(binding.getId(), binding.getVersion()) instanceof PairwiseEvaluator evaluator) {
                var input = new DataSample(sample, Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), Map.of("prompt", prompt));
                var left = new PredictionResult(sample, "anonymous", Map.of("text", first), null, null, null, null, List.of());
                var right = new PredictionResult(sample, "anonymous", Map.of("text", second), null, null, null, null, List.of());
                var context = new EvaluationContext(project, task, suite, binding.getParameters());
                var result = evaluator instanceof JudgeEvaluators.MeteredPairwise metered
                        ? metered.evaluateMetered(input, left, right, context, billing)
                        : evaluator.evaluate(input, left, right, context);
                return result.getOutcome().name();
            }
        }
        throw new HubException(ErrorCode.INVALID_ARGUMENT, "套件没有绑定成对裁判");
    }

    /**
     * 读取用于去除身份的模型标识。
     *
     * @param target 项目资源。
     * @return 标识集合。
     */
    private List<String> identifiers(SutRegistrationVO target) {
        var result = new ArrayList<>(List.of(target.getId(), target.getVersion(), target.getName(), target.getAdapterId()));
        if (target.getEndpoint() != null) {
            result.add(target.getEndpoint().toString());
            result.add(target.getEndpoint().getHost());
        }
        if (target.getCredentialRef() != null) {
            result.add(target.getCredentialRef());
        }
        if (target.getConfig().get("model") instanceof String model) {
            result.add(model);
        }
        return result;
    }

    /**
     * 仅允许明确的回答文本，剥离完整预测容器和轨迹。
     *
     * @param raw 固定预测 JSON。
     * @return 可展示回答或空。
     */
    private String content(String raw) {
        try {
            var output = json.readTree(raw).path("output");
            for (String key : List.of("text", "value", "answer")) {
                var value = output.path(key);
                if (value.isTextual() && !value.asText().isBlank() && value.asText().length() <= 8192) {
                    return value.asText();
                }
            }
            return null;
        } catch (JsonProcessingException | RuntimeException exception) {
            return null;
        }
    }

    /**
     * 去除可直接识别模型的文本标识及隐藏控制字符。
     *
     * @param text 待显示文本。
     * @param identifiers 已知受保护标识。
     * @return 匿名文本。
     */
    static String anonymize(String text, List<String> identifiers) {
        String value = Normalizer.normalize(text, Normalizer.Form.NFKC).replaceAll("\\p{Cf}", "");
        var longestFirst = identifiers.stream().filter(id -> id != null && !id.isBlank()).distinct()
                .sorted(Comparator.comparingInt(String::length).reversed()).toList();
        for (String identifier : longestFirst) {
            value = Pattern.compile(Pattern.quote(Normalizer.normalize(identifier, Normalizer.Form.NFKC)),
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(value).replaceAll("[匿名]");
        }
        return value;
    }

    /**
     * 使用存储的随机盐与评审员身份生成可重放左右顺序。
     *
     * @param seed 服务私有盐。
     * @param subject 已认证评审员。
     * @return 是否交换。
     */
    static boolean swapped(String seed, String subject) {
        return (Character.digit(SutFingerprint.hash(List.of(seed, subject)).charAt(0), 16) & 1) == 1;
    }

    /**
     * 获取并锁定本项目对比。
     *
     * @param values 项目与标识。
     * @return 已锁定行。
     */
    private Map<String, Object> locked(Map<String, Object> values) {
        return jdbc.queryForList("""
                SELECT *, expires_at <= now() AS expired FROM evaluation_arena_pairs
                WHERE project_id = :project AND pair_id = :id FOR UPDATE
                """, values).stream().findFirst().orElseThrow(this::missing);
    }

    /**
     * 统计同一坐标中的有效独立票。
     *
     * @param values 项目与对比。
     * @return 偏好与票数。
     */
    private Map<String, Long> votes(Map<String, Object> values) {
        var counts = new LinkedHashMap<String, Long>();
        jdbc.query("""
                SELECT preference, count(*) AS votes FROM evaluation_arena_votes
                WHERE project_id = :project AND pair_id = :id GROUP BY preference ORDER BY preference
                """, values, row -> {
                    counts.put(row.getString("preference"), row.getLong("votes"));
                });
        return counts;
    }

    /**
     * 保存共享的评审状态和一致率。
     *
     * @param project 项目。
     * @param id 对比标识。
     * @param state 评审状态。
     * @param outcome 固定候选顺序的结论。
     * @param agreement 一致率。
     */
    private void finish(String project, UUID id, String state, String outcome, double agreement) {
        jdbc.update("""
                UPDATE evaluation_arena_pairs SET state = :state, consensus = :outcome, agreement = :agreement
                WHERE project_id = :project AND pair_id = :id
                """, Map.of("project", project, "id", id, "state", state, "outcome", outcome, "agreement", agreement));
    }

    /**
     * 将已封箱行投影为最终视图。
     *
     * @param project 项目。
     * @param id 匿名对比。
     * @param pair 固定评审结论。
     * @param values 项目与标识参数。
     * @return 评审结论。
     */
    private ArenaResultVO result(String project, UUID id, Map<String, Object> pair, Map<String, Object> values) {
        long count = votes(values).values().stream().mapToLong(Long::longValue).sum();
        return new ArenaResultVO(id.toString(), (String) pair.get("first_target"), (String) pair.get("second_target"),
                (String) pair.get("consensus"), count, ((Number) pair.get("agreement")).doubleValue(),
                (String) pair.get("judge_outcome"));
    }

    /**
     * 读取经过发布的评审维度。
     *
     * @param raw JSON 维度。
     * @return 维度名称。
     */
    private List<String> dimensions(String raw) {
        try {
            return json.readValue(raw, new TypeReference<List<String>>() {});
        } catch (JsonProcessingException exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "无法读取盲测维度");
        }
    }

    /**
     * 统一项目对象不存在时的响应。
     *
     * @return 没有身份细节的错误。
     */
    private HubException missing() {
        return new HubException(ErrorCode.NOT_FOUND, "未找到可访问的评测对象");
    }

    /**
     * 仅授权评测管理者查看已封箱的配对排名。
     *
     * @param projectId 项目。
     * @param evaluationId 评测。
     * @param request 当前会话。
     * @return 实力排名。
     */
    public List<ArenaRatingVO> ratings(String projectId, String evaluationId, HttpServletRequest request) {
        ProjectAuthorizationFilter.require(request, projectId, Permission.EVAL_WRITE);
        evaluations.run(projectId, evaluationId);
        var votes = jdbc.queryForList("""
                SELECT p.first_target, p.second_target, v.preference
                FROM evaluation_arena_pairs p JOIN evaluation_arena_votes v USING (project_id, pair_id)
                WHERE p.project_id = :project AND p.eval_task_id = :task AND p.state = 'CLOSED'
                  AND v.preference IN ('FIRST', 'SECOND', 'TIE')
                ORDER BY p.pair_id, v.voter_id
                """, Map.of("project", projectId, "task", evaluationId));
        return BradleyTerry.rank(votes, evaluationId);
    }
}
