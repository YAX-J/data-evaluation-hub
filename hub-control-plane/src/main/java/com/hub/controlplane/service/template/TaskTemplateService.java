package com.hub.controlplane.service.template;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.re2j.Pattern;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.mapper.template.TaskTemplateMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.controlplane.service.task.TaskRules;
import com.hub.core.bo.eval.TaskTemplateSnapshot;
import com.hub.core.dto.eval.TaskTemplateRequest;
import com.hub.core.enums.AnswerExtractor;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.core.vo.eval.TaskTemplateVO;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/** 项目内登记并发布版本，禁止覆盖内置项或修改已发布快照。 */
@Service
@Profile("middleware")
@Validated
@RequiredArgsConstructor
public class TaskTemplateService {

    /** 版本固定的内置适配规则。 */
    private static final List<String> BUILTINS = List.of("native", "mmlu", "ceval", "gsm8k", "humaneval", "retrieval");

    /** 评判私有字段。 */
    private static final Set<String> PRIVATE = Set.of("reference", "label", "answer", "canonical_solution",
            "test", "tests", "entry_point", "sqliteSetup", "referenceSql", "expectedRows", "schema", "gold", "ground_truth");

    /** 仅匹配顶层变量名。 */
    private static final Pattern SLOT = Pattern.compile("[{][{]([A-Za-z_][A-Za-z0-9_]{0,63})[}][}]");

    /** 模板版本库。 */
    private final TaskTemplateMapper mapper;

    /** 项目授权。 */
    private final ProjectAccessService access;

    /** 会话主体。 */
    private final AccountService accounts;

    /** 项目审计。 */
    private final ProjectMapper projects;

    /** 固定快照编解码。 */
    private final ObjectMapper json;

    /**
     * 枚举用户可见版本。
     *
     * @param project 项目。
     * @return 模板列表。
     */
    public List<TaskTemplateVO> list(String project) {
        access.require(project, Permission.PROJECT_READ);
        var result = new ArrayList<TaskTemplateVO>();
        BUILTINS.forEach(id -> result.add(builtin(id)));
        mapper.read(project, null, null).forEach(row -> result.add(decode(row)));
        return result;
    }

    /**
     * 内置规则由名称与版本固定。
     *
     * @param id 内置名。
     * @return 只读版本。
     */
    private TaskTemplateVO builtin(String id) {
        var snapshot = TaskTemplateSnapshot.builder().templateId(id).version("1.0.0")
                .prompt("{{prompt}}").variables(Set.of("prompt")).privateFields(PRIVATE)
                .extractor(id.equals("retrieval") ? AnswerExtractor.LIST_ID : AnswerExtractor.PASSTHROUGH)
                .source("builtin/" + id).license("built-in").checksum(TaskRules.digest(id + "@1.0.0"))
                .requiredCapabilities(Set.of()).build();
        return new TaskTemplateVO(snapshot, true, true);
    }

    /**
     * 按完整键读取。
     *
     * @param project 项目。
     * @param id 名称。
     * @param version 版本。
     * @param binding 绑定套件时仅允许已发布版本。
     * @return 模板。
     */
    public TaskTemplateVO get(String project, String id, String version, boolean binding) {
        access.require(project, binding ? Permission.EVAL_WRITE : Permission.PROJECT_READ);
        if (BUILTINS.contains(id) && "1.0.0".equals(version)) {
            return builtin(id);
        }
        return mapper.read(project, id, version).stream().map(this::decode)
                .filter(row -> !binding || row.isPublished()).findFirst()
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "模板版本不存在或未发布"));
    }

    /**
     * 限制表达式、正则和变量白名单。
     *
     * @param input 模板草稿。
     */
    static void validate(TaskTemplateRequest input) {
        try {
            if (BUILTINS.contains(input.getTemplateId()) || input.getSource().startsWith("builtin/")
                    || input.getVariables().stream().anyMatch(name -> PRIVATE.contains(name)
                        || input.getPrivateFields().contains(name) || !name.matches("[A-Za-z_][A-Za-z0-9_]{0,63}"))
                    || input.getPrivateFields().stream().anyMatch(name -> !name.matches("[A-Za-z_][A-Za-z0-9_]{0,63}"))) {
                throw new IllegalArgumentException();
            }
            var slots = SLOT.matcher(input.getPrompt());
            while (slots.find()) {
                if (!input.getVariables().contains(slots.group(1))) {
                    throw new IllegalArgumentException();
                }
            }
            String literal = SLOT.matcher(input.getPrompt()).replaceAll("");
            if (literal.contains("{") || literal.contains("}") || input.getPrompt().contains("$" + "{")
                    || input.getPrompt().contains("#{")) {
                throw new IllegalArgumentException();
            }
            String expression = input.getExpression();
            if (input.getExtractor() == AnswerExtractor.REGEX) {
                if (expression == null || expression.isBlank() || expression.length() > 512) {
                    throw new IllegalArgumentException();
                }
                Pattern.compile(expression);
            } else if (input.getExtractor() == AnswerExtractor.JSON_PATH) {
                if (!Pattern.matches("[$]([.][A-Za-z_][A-Za-z0-9_-]*|\\[[0-9]{1,6}\\])+", expression)) {
                    throw new IllegalArgumentException();
                }
            } else if (expression != null && !expression.isBlank()) {
                throw new IllegalArgumentException();
            }
        } catch (RuntimeException bad) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "模板变量、私有字段、保留标识或提取器不合法");
        }
    }

    /**
     * 写入草稿。
     *
     * @param project 项目。
     * @param request 草稿。
     * @return 新版本。
     */
    @Transactional
    public TaskTemplateVO create(String project, TaskTemplateRequest request) {
        access.require(project, Permission.EVAL_WRITE, true);
        validate(request);
        String id = request.getTemplateId();
        String version = request.getVersion();
        var snapshot = json.convertValue(request, TaskTemplateSnapshot.class);
        if (mapper.insert(project, id, version, TaskRules.json(snapshot)) != 1) {
            throw new HubException(ErrorCode.CONFLICT, "模板版本已经存在");
        }
        projects.audit(project, UUID.randomUUID().toString(), accounts.current().getId(),
                "TASK_TEMPLATE_CREATED", id + "@" + version);
        return new TaskTemplateVO(snapshot, false, false);
    }

    /**
     * 幂等发布，只有首次转换记录审计。
     *
     * @param project 项目。
     * @param id 名称。
     * @param version 版本。
     * @return 已发布模板。
     */
    @Transactional
    public TaskTemplateVO publish(String project, String id, String version) {
        access.require(project, Permission.EVAL_WRITE, true);
        if (BUILTINS.contains(id)) {
            throw new HubException(ErrorCode.CONFLICT, "内置模板只读");
        }
        if (mapper.publish(project, id, version) == 1) {
            projects.audit(project, UUID.randomUUID().toString(), accounts.current().getId(),
                    "TASK_TEMPLATE_PUBLISHED", id + "@" + version);
        }
        return get(project, id, version, true);
    }

    /**
     * 解码受控存储版本。
     *
     * @param row 数据库快照。
     * @return 模板。
     */
    private TaskTemplateVO decode(String row) {
        try {
            return json.readValue(row, TaskTemplateVO.class);
        } catch (JsonProcessingException invalid) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "模板快照不可用");
        }
    }
}
