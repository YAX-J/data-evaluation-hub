package com.hub.controlplane.service.template;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.mapper.template.TaskTemplateMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.core.bo.auth.UserAccount;
import com.hub.core.bo.eval.TaskTemplateSnapshot;
import com.hub.core.dto.eval.TaskTemplateRequest;
import com.hub.core.enums.AnswerExtractor;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.core.vo.eval.TaskTemplateVO;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 自定义模板的白名单、RE2J 边界及发布生命周期。 */
class TaskTemplateServiceTest {

    /** 白名单不可覆盖私有字段或启用表达式引擎。 */
    @Test
    void validatesBeforePublication() {
        var request = new TaskTemplateRequest();
        request.setTemplateId("fixture");
        request.setSource("test");
        request.setVariables(Set.of("q"));
        request.setPrivateFields(Set.of("answerKey"));
        request.setPrompt("{{q}}");
        request.setExtractor(AnswerExtractor.REGEX);
        request.setExpression("([A-D])");
        assertDoesNotThrow(() -> TaskTemplateService.validate(request));
        request.setExpression("[");
        assertThrows(HubException.class, () -> TaskTemplateService.validate(request));
        request.setExpression("a".repeat(513));
        assertThrows(HubException.class, () -> TaskTemplateService.validate(request));
        request.setExpression("ok");
        request.setPrompt("#{q}");
        assertThrows(HubException.class, () -> TaskTemplateService.validate(request));
        request.setPrompt("{{answerKey}}");
        request.setVariables(Set.of("answerKey"));
        assertThrows(HubException.class, () -> TaskTemplateService.validate(request));
        request.setVariables(Set.of("gold"));
        request.setPrompt("{{gold}}");
        assertThrows(HubException.class, () -> TaskTemplateService.validate(request));
    }

    /** 创建与发布遵循项目 RBAC、幂等审计，未发布草稿不可绑定且内置模板只读。 */
    @Test
    void enforcesLifecyclePublishAndBuiltinProtection() throws Exception {
        var mapper = mock(TaskTemplateMapper.class);
        var access = mock(ProjectAccessService.class);
        var accounts = mock(AccountService.class);
        var projects = mock(ProjectMapper.class);
        var json = new ObjectMapper();
        var service = new TaskTemplateService(mapper, access, accounts, projects, json);

        var actor = UserAccount.builder().id("u1").username("alice").name("Alice")
                .email("alice@example.test").enabled(true).build();
        when(accounts.current()).thenReturn(actor);
        var request = new TaskTemplateRequest();
        request.setTemplateId("choice");
        request.setVersion("1.0.0");
        request.setPrompt("问题 {{q}}");
        request.setVariables(Set.of("q"));
        request.setPrivateFields(Set.of("reference"));
        request.setExtractor(AnswerExtractor.REGEX);
        request.setExpression("([A-D])");
        request.setSource("internal/choice");
        request.setLicense("internal");
        request.setChecksum("a".repeat(64));
        request.setRequiredCapabilities(Set.of());

        when(mapper.insert(eq("p"), eq("choice"), eq("1.0.0"), anyString())).thenReturn(1, 0);
        var draft = service.create("p", request);
        assertThat(draft.isPublished()).isFalse();
        assertThat(draft.isBuiltin()).isFalse();
        verify(access).require("p", Permission.EVAL_WRITE, true);
        verify(projects).audit(eq("p"), anyString(), eq("u1"), eq("TASK_TEMPLATE_CREATED"), eq("choice@1.0.0"));

        var duplicate = assertThrows(HubException.class, () -> service.create("p", request));
        assertThat(duplicate.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);

        var draftRow = json.writeValueAsString(new TaskTemplateVO(
                json.convertValue(request, TaskTemplateSnapshot.class), false, false));
        when(mapper.read("p", "choice", "1.0.0")).thenReturn(List.of(draftRow));
        var unbound = assertThrows(HubException.class, () -> service.get("p", "choice", "1.0.0", true));
        assertThat(unbound.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);

        var publishedRow = json.writeValueAsString(new TaskTemplateVO(
                json.convertValue(request, TaskTemplateSnapshot.class), true, false));
        when(mapper.publish("p", "choice", "1.0.0")).thenReturn(1, 0);
        when(mapper.read("p", "choice", "1.0.0")).thenReturn(List.of(publishedRow));
        assertThat(service.publish("p", "choice", "1.0.0").isPublished()).isTrue();
        assertThat(service.publish("p", "choice", "1.0.0").isPublished()).isTrue();
        verify(projects, times(1)).audit(eq("p"), anyString(), eq("u1"), eq("TASK_TEMPLATE_PUBLISHED"), eq("choice@1.0.0"));

        var builtinConflict = assertThrows(HubException.class, () -> service.publish("p", "native", "1.0.0"));
        assertThat(builtinConflict.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
        verify(mapper, never()).publish("p", "native", "1.0.0");
    }
}
