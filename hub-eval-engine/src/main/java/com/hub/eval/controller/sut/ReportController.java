package com.hub.eval.controller.sut;

import com.hub.core.vo.report.TrendPointVO;
import com.hub.core.vo.report.SliceMetricVO;
import com.hub.core.dto.report.FeedbackSelectionRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.dataset.DatasetVersionVO;
import com.hub.core.vo.report.BadcaseClusterVO;
import com.hub.core.vo.report.BadcaseVO;
import com.hub.core.vo.report.EvalReportVO;
import com.hub.core.vo.report.LeaderboardEntryVO;
import com.hub.core.vo.report.RegressionDiffVO;
import com.hub.eval.report.ReportExportService;
import com.hub.eval.report.ReportService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/** 项目评测报告、难例与单套件榜单 API。 */
@RestController
@Profile("middleware")
@RequiredArgsConstructor
@RequestMapping("/api/v1/projects/{projectId}")
public class ReportController {

    /** 项目报告及难例回流服务。 */
    private final ReportService service;

    /** 标准文件导出。 */
    private final ReportExportService exports;

    /**
     * 查询真实评测报告。
     *
     * @param projectId 项目。
     * @param taskId 聚合任务。
     * @param request 用户请求。
     * @return 报告。
     */
    @GetMapping("/evaluations/{taskId}/report")
    public EvalReportVO report(@PathVariable String projectId, @PathVariable String taskId, HttpServletRequest request) {
        return service.report(projectId, taskId, request);
    }

    /**
     * 下载报告标准文件。
     *
     * @param projectId 项目。
     * @param taskId 聚合任务。
     * @param format 目标文件格式。
     * @param request 用户请求。
     * @return 附件下载。
     */
    @GetMapping("/evaluations/{taskId}/report/export")
    public ResponseEntity<byte[]> export(@PathVariable String projectId, @PathVariable String taskId,
            @RequestParam String format, HttpServletRequest request) {
        var type = switch (format) {
            case "md" -> "text/markdown; charset=utf-8";
            case "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "pdf" -> "application/pdf";
            default -> throw new HubException(ErrorCode.INVALID_ARGUMENT, "导出格式必须是 md、xlsx 或 pdf");
        };
        var attachment = ContentDisposition.attachment().filename("evaluation-" + taskId + "." + format).build();
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(type)).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, attachment.toString())
                .body(exports.export(service.report(projectId, taskId, request), format));
    }

    /**
     * 下载完整逐样本预测、评分和引用结构。
     *
     * @param projectId 项目。
     * @param taskId 父评测任务。
     * @param sutId 可选被测版本标识。
     * @param request 当前用户请求。
     * @return 不落地的 JSONL 附件。
     */
    @GetMapping("/evaluations/{taskId}/report/samples/export")
    public ResponseEntity<StreamingResponseBody> exportDetails(@PathVariable String projectId,
            @PathVariable String taskId, @RequestParam(required = false) @Size(min = 1, max = 128) String sutId,
            HttpServletRequest request) {
        var attachment = ContentDisposition.attachment().filename("evaluation-" + taskId + "-samples.jsonl").build();
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/x-ndjson"))
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, attachment.toString())
                .body(service.exportDetails(projectId, taskId, sutId, request));
    }

    /**
     * 分页返回同一套件的样本变化。
     *
     * @param projectId 项目。
     * @param taskId 候选任务。
     * @param baselineTaskId 基线任务。
     * @param baselineSutId 基线版本。
     * @param candidateSutId 候选版本。
     * @param metric 同一评分键。
     * @param page 页码。
     * @param pageSize 每页大小。
     * @param request 用户请求。
     * @return 摘要与当前明细页。
     */
    @GetMapping("/evaluations/{taskId}/comparison")
    public RegressionDiffVO compare(@PathVariable String projectId, @PathVariable String taskId,
            @RequestParam String baselineTaskId, @RequestParam(required = false) String baselineSutId,
            @RequestParam(required = false) String candidateSutId, @RequestParam(required = false) String metric,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(50) int pageSize, HttpServletRequest request) {
        return service.compare(projectId, taskId, baselineTaskId, baselineSutId, candidateSutId, metric,
                page, pageSize, request);
    }

    /**
     * 查询最新评测难例。
     *
     * @param projectId 项目。
     * @param taskId 聚合任务。
     * @param category 可选错误标签。
     * @param threshold 低分阈值。
     * @param page 页码。
     * @param pageSize 页大小。
     * @param request 用户请求。
     * @return 明细分页。
     */
    @GetMapping("/evaluations/{taskId}/badcases")
    public PageVO<BadcaseVO> badcases(@PathVariable String projectId, @PathVariable String taskId,
            @RequestParam(defaultValue = "0.6") double threshold,
            @RequestParam(defaultValue = "") String category, @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(50) int pageSize, HttpServletRequest request) {
        return service.badcases(projectId, taskId, category, page, pageSize, threshold, request);
    }

    /**
     * 查询报告错误模式分布。
     *
     * @param projectId 项目。
     * @param taskId 评测任务。
     * @param request 用户请求。
     * @param threshold 低分阈值。
     * @return 归因标签和行数。
     */
    @GetMapping("/evaluations/{taskId}/badcases/clusters")
    public List<BadcaseClusterVO> clusters(
            @PathVariable String projectId, @PathVariable String taskId,
            @RequestParam(defaultValue = "0.6") double threshold, HttpServletRequest request) {
        return service.clusters(projectId, taskId, threshold, request);
    }

    /**
     * 幂等提交真实难例回流。
     *
     * @param projectId 项目。
     * @param taskId 聚合任务。
     * @param key 请求幂等键。
     * @param body 目标与样本选择。
     * @param request 用户请求。
     * @return 导入草稿版本。
     */
    @PostMapping("/evaluations/{taskId}/feedback")
    public DatasetVersionVO feedback(@PathVariable String projectId, @PathVariable String taskId,
            @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody FeedbackSelectionRequest body,
            HttpServletRequest request) {
        return service.feedback(projectId, taskId, key, body, request);
    }

    /**
     * 查询同一套件的真实效果排行榜。
     *
     * @param projectId 项目。
     * @param suiteId 固定套件。
     * @param order 排行排序。
     * @param samplingPercent 抽样百分比，默认全量。
     * @param query 名称或版本搜索。
     * @param page 页码。
     * @param pageSize 每页大小。
     * @param request 用户请求。
     * @return 同套件排行页。
     */
    @GetMapping("/leaderboard")
    public PageVO<LeaderboardEntryVO> leaderboard(@PathVariable String projectId,
            @RequestParam(required = false) String suiteId, @RequestParam(defaultValue = "score") String order,
            @RequestParam(defaultValue = "100") @Min(1) @Max(100) int samplingPercent,
            @RequestParam(defaultValue = "") @Size(max = 200) String query,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize, HttpServletRequest request) {
        return service.leaderboard(projectId, suiteId, order, samplingPercent, query, page, pageSize, request);
    }

    /**
     * 查询标签分片。
     *
     * @param projectId 项目。
     * @param taskId 评测。
     * @param request 会话。
     * @return 分片统计。
     */
    @GetMapping("/evaluations/{taskId}/report/slices")
    public List<SliceMetricVO> slices(@PathVariable String projectId, @PathVariable String taskId,
            HttpServletRequest request) {
        return service.slices(projectId, taskId, request);
    }

    /**
     * 查询套件历次完成评测。
     *
     * @param projectId 项目。
     * @param suiteId 套件。
     * @param sutId 可选目标。
     * @param windowDays 时间窗口。
     * @param performanceOnly 仅性能模式。
     * @param samplingPercent 可选采样比例。
     * @param request 认证请求。
     * @return 时间升序趋势点。
     */
    @GetMapping("/suites/{suiteId}/trends")
    public List<TrendPointVO> trends(@PathVariable String projectId, @PathVariable String suiteId,
            @RequestParam(defaultValue = "") @Size(max = 128) String sutId,
            @RequestParam(defaultValue = "30") @Min(1) @Max(365) int windowDays,
            @RequestParam(defaultValue = "false") boolean performanceOnly,
            @RequestParam(required = false) @Min(1) @Max(100) Integer samplingPercent, HttpServletRequest request) {
        return service.trends(projectId, suiteId, sutId, windowDays, performanceOnly, samplingPercent, request);
    }
}
