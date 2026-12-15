package com.hub.eval.controller.sut;

import com.hub.core.dto.report.AnswerReviewRequest;
import com.hub.core.vo.report.AnswerEvidenceVO;
import com.hub.eval.report.AnswerEvidenceService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 评测详情中按需读取单题，浏览器和代理均不缓存证据。 */
@RestController
@Profile("middleware")
@RequiredArgsConstructor
@RequestMapping("/api/v1/projects/{projectId}/evaluations/{taskId}/evidence")
public class AnswerEvidenceController {

    /** 证据和复核服务。 */
    private final AnswerEvidenceService service;

    /**
     * 读取一题的完整证据。
     *
     * @param projectId 项目。
     * @param taskId 评测任务。
     * @param sutId 被测版本。
     * @param sampleId 样本。
     * @param request 登录会话。
     * @return 单题结果。
     */
    @GetMapping
    public ResponseEntity<AnswerEvidenceVO> evidence(@PathVariable String projectId, @PathVariable String taskId,
            @RequestParam @NotBlank @Size(max = 128) String sutId,
            @RequestParam @NotBlank @Size(max = 128) String sampleId, HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.evidence(projectId, taskId, sutId, sampleId, request));
    }

    /**
     * 追加一条人工语义复核意见。
     *
     * @param projectId 项目。
     * @param taskId 评测任务。
     * @param sutId 被测版本。
     * @param sampleId 样本。
     * @param key 请求幂等键。
     * @param review 复核意见。
     * @param request 登录会话。
     * @return 更新后的证据。
     */
    @PostMapping("/reviews")
    public ResponseEntity<AnswerEvidenceVO> review(@PathVariable String projectId, @PathVariable String taskId,
            @RequestParam @NotBlank @Size(max = 128) String sutId,
            @RequestParam @NotBlank @Size(max = 128) String sampleId,
            @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody AnswerReviewRequest review,
            HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.review(projectId, taskId, sutId, sampleId, request, key, review));
    }
}
