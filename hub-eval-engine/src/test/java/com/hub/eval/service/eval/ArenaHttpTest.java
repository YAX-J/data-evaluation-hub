package com.hub.eval.service.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.enums.Permission;
import com.hub.eval.controller.sut.ArenaController;
import com.hub.eval.controller.sut.SutExceptionHandler;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.eval.mapper.sut.SutRegistryMapper;
import com.hub.eval.service.registry.RuntimePluginCatalog;
import java.sql.ResultSet;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 执行真实 MVC 匿名视图及服务投影，验证输出不含候选身份。 */
class ArenaHttpTest {

    /** 校准只统计可比较样本，空标签和双方皆差均不占样本数。 */
    @Test
    void calibratesOnlyComparableLabels() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var service = new ArenaService(jdbc, mock(EvaluationStore.class), mock(SutRegistryMapper.class),
                mock(RuntimePluginCatalog.class), new ObjectMapper());
        Map<String, Object> bothBad = Map.of("judge_outcome", "TIE", "consensus", "BOTH_BAD");
        Map<String, Object> missingConsensus = Map.of("judge_outcome", "LEFT_WIN");
        when(jdbc.queryForList(anyString(), anyMap())).thenReturn(List.of(
                Map.of("judge_outcome", "LEFT_WIN", "consensus", "FIRST"),
                Map.of("judge_outcome", "RIGHT_WIN", "consensus", "SECOND"),
                bothBad,
                missingConsensus)).thenReturn(List.of(bothBad, missingConsensus));
        var request = new MockHttpServletRequest();
        request.setAttribute("hub.authorizedProject", "project");
        request.setAttribute("hub.authorizedPermission", Permission.EVAL_WRITE);

        assertThat(service.calibrate("project", "evaluation", request))
                .containsEntry("count", 2).containsEntry("kappa", 1.0);
        assertThat(service.calibrate("project", "evaluation", request))
                .containsEntry("count", 0).containsEntry("kappa", null);
    }

    /** 匿名分发仅返回五种业务字段和固定随机工作项 ID。 */
    @Test
    @SuppressWarnings("unchecked")
    void onlyAnonymousProjectionReachesHttpBody() throws Exception {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var db = mock(ResultSet.class);
        var mapper = new ObjectMapper().findAndRegisterModules();
        var service = new ArenaService(jdbc, mock(EvaluationStore.class), mock(SutRegistryMapper.class),
                mock(RuntimePluginCatalog.class), mapper);
        String name = "registered-model-zeta";
        String version = "vendor-version-8";
        var identifiers = List.of(name, version);
        when(db.getString("pair_id")).thenReturn("f03d28c6-29c1-4219-b2a4-0aa8364b1025");
        when(db.getString("swap_seed")).thenReturn("test-secret-seed");
        when(db.getString("prompt")).thenReturn("评测问题");
        when(db.getString("first_answer")).thenReturn(ArenaService.anonymize("回答 by " + name, identifiers));
        when(db.getString("second_answer")).thenReturn(ArenaService.anonymize("回答 " + version, identifiers));
        when(db.getString("dimensions")).thenReturn("[\"相关性\"]");
        when(db.getObject("expires_at", OffsetDateTime.class)).thenReturn(OffsetDateTime.now().plusHours(1));
        when(jdbc.query(anyString(), anyMap(), isA(RowMapper.class))).thenAnswer(invocation -> {
            RowMapper<?> row = invocation.getArgument(2);
            return List.of(row.mapRow(db, 0));
        }).thenReturn(List.of());

        var http = MockMvcBuilders.standaloneSetup(new ArenaController(service, mapper))
                .setControllerAdvice(new SutExceptionHandler()).build();
        var response = http.perform(get("/api/v1/projects/project/arena/next")
                        .requestAttr("hub.authorizedProject", "project")
                        .requestAttr("hub.authorizedPermission", Permission.ARENA_REVIEW)
                        .requestAttr("hub.subject", "reviewer"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.dimensions[0]").value("相关性"))
                .andExpect(jsonPath("$.sutVersion").doesNotExist()).andReturn();
        String raw = response.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(raw).contains("[匿名]").doesNotContain(name, version, "first_target", "test-secret-seed");
        assertThat(mapper.readTree(raw).size()).isEqualTo(6);

        http.perform(get("/api/v1/projects/project/arena/next")
                        .requestAttr("hub.authorizedProject", "project")
                        .requestAttr("hub.authorizedPermission", Permission.ARENA_REVIEW)
                        .requestAttr("hub.subject", "reviewer"))
                .andExpect(status().isOk()).andExpect(content().string("null"));
    }

    /** 项目只读权限无法直接访问盲测分发。 */
    @Test
    void viewerCannotReadArena() throws Exception {
        var mapper = new ObjectMapper();
        var service = new ArenaService(mock(NamedParameterJdbcTemplate.class), mock(EvaluationStore.class),
                mock(SutRegistryMapper.class), mock(RuntimePluginCatalog.class), mapper);
        var http = MockMvcBuilders.standaloneSetup(new ArenaController(service, mapper))
                .setControllerAdvice(new SutExceptionHandler()).build();
        http.perform(get("/api/v1/projects/project/arena/next")
                        .requestAttr("hub.authorizedProject", "project")
                        .requestAttr("hub.authorizedPermission", Permission.PROJECT_READ)
                        .requestAttr("hub.subject", "viewer"))
                .andExpect(status().isForbidden());
    }
}
