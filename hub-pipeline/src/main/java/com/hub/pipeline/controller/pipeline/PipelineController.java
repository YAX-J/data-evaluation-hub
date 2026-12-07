package com.hub.pipeline.controller.pipeline;

import com.hub.core.dto.pipeline.PipelineRunRequest;
import com.hub.core.dto.pipeline.PipelineWriteRequest;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.pipeline.PipelineDryRunVO;
import com.hub.core.vo.pipeline.PipelineRunVO;
import com.hub.core.vo.pipeline.PipelineVO;
import com.hub.pipeline.service.pipeline.PipelineService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 项目流水线编辑、真实运行与有界预览入口，不返回模拟任务成功。 */
@RestController
@Profile("middleware")
@Validated
@RequiredArgsConstructor
@RequestMapping("/api/v1/projects/{projectId}/pipelines")
public class PipelineController {

    /** 本服务完整业务边界。 */
    private final PipelineService service;

    /**
     * 执行当前项目的list业务。
     *
     * @param projectId 项目隔离标识。
     * @param query 按字面量匹配的关键词。
     * @param page 从一开始的页码。
     * @param pageSize 至多一百条的页大小。
     * @return 真实业务结果。
     */
    @GetMapping("")
    public PageVO<PipelineVO> list(
            @PathVariable String projectId,
            @RequestParam(defaultValue = "") String query,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return service.list(projectId, query, page, pageSize);
    }

    /**
     * 执行当前项目的get业务。
     *
     * @param projectId 项目隔离标识。
     * @param id 当前项目资源标识。
     * @return 真实业务结果。
     */
    @GetMapping("/{id}")
    public PipelineVO get(@PathVariable String projectId, @PathVariable String id) {
        return service.get(projectId, id);
    }

    /**
     * 执行当前项目的create业务。
     *
     * @param projectId 项目隔离标识。
     * @param request 经过字段校验的请求。
     * @return 真实业务结果。
     */
    @PostMapping("")
    public PipelineVO create(
            @PathVariable String projectId,
            @Valid @RequestBody PipelineWriteRequest request) {
        return service.save(projectId, null, request);
    }

    /**
     * 执行当前项目的update业务。
     *
     * @param projectId 项目隔离标识。
     * @param id 当前项目资源标识。
     * @param request 经过字段校验的请求。
     * @return 真实业务结果。
     */
    @PutMapping("/{id}")
    public PipelineVO update(
            @PathVariable String projectId,
            @PathVariable String id,
            @Valid @RequestBody PipelineWriteRequest request) {
        return service.save(projectId, id, request);
    }

    /**
     * 执行当前项目的submit业务。
     *
     * @param projectId 项目隔离标识。
     * @param id 当前项目资源标识。
     * @param key 原主体稳定幂等键。
     * @param request 经过字段校验的请求。
     * @return 真实业务结果。
     */
    @PostMapping("/{id}/runs")
    public PipelineRunVO submit(
            @PathVariable String projectId,
            @PathVariable String id,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody PipelineRunRequest request) {
        return service.submit(projectId, id, key, request);
    }

    /**
     * 执行当前项目的runs业务。
     *
     * @param projectId 项目隔离标识。
     * @param id 当前项目资源标识。
     * @param page 从一开始的页码。
     * @param pageSize 至多一百条的页大小。
     * @return 真实业务结果。
     */
    @GetMapping("/{id}/runs")
    public PageVO<PipelineRunVO> runs(
            @PathVariable String projectId,
            @PathVariable String id,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return service.runs(projectId, id, page, pageSize);
    }

    /**
     * 执行当前项目的run业务。
     *
     * @param projectId 项目隔离标识。
     * @param id 当前项目资源标识。
     * @param runId 当前项目资源标识。
     * @return 真实业务结果。
     */
    @GetMapping("/{id}/runs/{runId}")
    public PipelineRunVO run(
            @PathVariable String projectId,
            @PathVariable String id,
            @PathVariable String runId) {
        return service.run(projectId, id, runId);
    }

    /**
     * 执行当前项目的preview业务。
     *
     * @param projectId 项目隔离标识。
     * @param id 当前项目资源标识。
     * @param request 经过字段校验的请求。
     * @return 真实业务结果。
     */
    @PostMapping("/{id}/dry-run")
    public PipelineDryRunVO preview(
            @PathVariable String projectId,
            @PathVariable String id,
            @Valid @RequestBody PipelineRunRequest request) {
        return service.preview(projectId, id, request);
    }
}
