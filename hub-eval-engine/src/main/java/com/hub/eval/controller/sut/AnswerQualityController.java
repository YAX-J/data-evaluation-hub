package com.hub.eval.controller.sut;

import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.report.AnswerQualityItemVO;
import com.hub.eval.report.AnswerQualityService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 问答质量分析的项目内只读接口。 */
@RestController
@Profile("middleware")
@RequiredArgsConstructor
public class AnswerQualityController {

    /** 批量质量查询。 */
    private final AnswerQualityService service;

    /**
     * 读取一页统计字段。复核可能追加，不允许代理缓存。
     *
     * @param projectId 项目。
     * @param taskId 评测任务。
     * @param sutId 被测版本。
     * @param page 页码。
     * @param pageSize 每页题数。
     * @param request 登录会话。
     * @return 当前页及总题数。
     */
    @GetMapping("/api/v1/projects/{projectId}/evaluations/{taskId}/answer-quality")
    public ResponseEntity<PageVO<AnswerQualityItemVO>> quality(@PathVariable String projectId,
            @PathVariable String taskId, @RequestParam @NotBlank @Size(max = 128) String sutId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "50") @Min(1) @Max(50) int pageSize, HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.quality(projectId, taskId, sutId, page, pageSize, request));
    }
}
