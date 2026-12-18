package com.hub.eval.controller.sut;

import com.hub.core.vo.eval.ArenaRatingVO;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.dto.eval.ArenaCreateRequest;
import com.hub.core.dto.eval.ArenaVoteRequest;
import com.hub.core.vo.eval.ArenaQueueItemVO;
import com.hub.core.vo.eval.ArenaResultVO;
import com.hub.eval.service.eval.ArenaService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 项目盲测匿名分发、投票与封箱。 */
@RestController
@Profile("middleware")
@RequiredArgsConstructor
@RequestMapping("/api/v1/projects/{projectId}/arena")
public class ArenaController {

    /** 评审与仲裁业务。 */
    private final ArenaService service;

    /** 生成显式 JSON null 并保留匿名视图字段。 */
    private final ObjectMapper json;

    /**
     * 从同一套件评测创建匿名对比。
     *
     * @param projectId 项目。
     * @param body 评测来源。
     * @param request 用户请求。
     * @return 新增数量。
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Integer> create(
            @PathVariable String projectId, @Valid @RequestBody ArenaCreateRequest body, HttpServletRequest request) {
        return Map.of("created", service.create(projectId, body, request));
    }

    /**
     * 读取来源评测对应的匿名仲裁队列。
     *
     * @param projectId 项目。
     * @param evaluationId 评测任务。
     * @param request 用户会话。
     * @return 匿名工作项。
     */
    @GetMapping
    public List<ArenaQueueItemVO> queue(
            @PathVariable String projectId, @RequestParam String evaluationId, HttpServletRequest request) {
        return service.queue(projectId, evaluationId, request);
    }

    /**
     * 取得当前评审员的匿名题目或 JSON null。
     *
     * @param projectId 项目。
     * @param request 用户会话。
     * @return 禁止缓存的匿名分发。
     */
    @GetMapping("/next")
    public ResponseEntity<JsonNode> next(@PathVariable String projectId, HttpServletRequest request) {
        var view = service.next(projectId, request);
        JsonNode body = view == null ? json.nullNode() : json.valueToTree(view);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    /**
     * 提交一张独立评审票。
     *
     * @param projectId 项目。
     * @param id 盲测标识。
     * @param body 匿名坐标偏好。
     * @param request 已授权评审员。
     */
    @PostMapping("/{id}/votes")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void vote(
            @PathVariable String projectId, @PathVariable UUID id,
            @Valid @RequestBody ArenaVoteRequest body, HttpServletRequest request) {
        service.vote(projectId, id, body, request);
    }

    /**
     * 仲裁或结项，结果仅在持久化封箱后返回。
     *
     * @param projectId 项目。
     * @param id 匿名对比。
     * @param outcome 仲裁结论。
     * @param request 用户会话。
     * @return 封箱结论。
     */
    @PostMapping("/{id}/close")
    public ArenaResultVO close(
            @PathVariable String projectId, @PathVariable UUID id,
            @RequestParam String outcome, HttpServletRequest request) {
        return service.close(projectId, id, outcome, request);
    }

    /**
     * 查询已封箱的对比。
     *
     * @param projectId 项目。
     * @param id 对比标识。
     * @param request 用户会话。
     * @return 封箱结果。
     */
    @GetMapping("/{id}/result")
    public ArenaResultVO result(
            @PathVariable String projectId, @PathVariable UUID id, HttpServletRequest request) {
        return service.result(projectId, id, request);
    }

    /**
     * 查询一个评测中人机可比较样本的一致性。
     *
     * @param projectId 项目。
     * @param evaluationId 来源评测任务。
     * @param request 用户会话。
     * @return 样本数与 Kappa。
     */
    @GetMapping("/calibration")
    public Map<String, Object> calibration(
            @PathVariable String projectId, @RequestParam String evaluationId, HttpServletRequest request) {
        return service.calibrate(projectId, evaluationId, request);
    }

    /**
     * 仅授权评测管理者查看已封箱的配对排名。
     *
     * @param projectId 项目。
     * @param evaluationId 评测。
     * @param request 当前会话。
     * @return 实力排名。
     */
    @GetMapping("/ratings")
    public List<ArenaRatingVO> ratings(@PathVariable String projectId, @RequestParam String evaluationId,
            HttpServletRequest request) {
        return service.ratings(projectId, evaluationId, request);
    }
}
