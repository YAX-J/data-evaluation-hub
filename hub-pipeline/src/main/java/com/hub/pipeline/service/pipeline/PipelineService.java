package com.hub.pipeline.service.pipeline;

import com.hub.core.dto.pipeline.PipelineRunRequest;
import com.hub.core.dto.pipeline.PipelineWriteRequest;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.pipeline.PipelineDryRunVO;
import com.hub.core.vo.pipeline.PipelineRunVO;
import com.hub.core.vo.pipeline.PipelineVO;

/** 加工服务公开流水线定义、持久化运行及有界预览业务。 */
public interface PipelineService {

    /**
     * 分页检索当前项目定义。
     *
     * @param projectId 项目。
     * @param query 字面名称关键词。
     * @param page 页码。
     * @param pageSize 有界页大小。
     * @return 定义页。
     */
    PageVO<PipelineVO> list(
            String projectId,
            String query,
            int page,
            int pageSize);

    /**
     * 查询当前项目定义。
     *
     * @param projectId 项目。
     * @param id 定义。
     * @return 定义及修订号。
     */
    PipelineVO get(String projectId, String id);

    /**
     * 创建或按修订编辑定义。
     *
     * @param projectId 项目。
     * @param id 编辑目标，创建时为空。
     * @param request 图及期望修订。
     * @return 新定义视图。
     */
    PipelineVO save(
            String projectId,
            String id,
            PipelineWriteRequest request);

    /**
     * 幂等提交已冻结图的真实预算运行。
     *
     * @param projectId 项目。
     * @param id 定义。
     * @param key 幂等键。
     * @param request 固定输入与预算。
     * @return 已持久化运行。
     */
    PipelineRunVO submit(
            String projectId,
            String id,
            String key,
            PipelineRunRequest request);

    /**
     * 分页读取本项目运行。
     *
     * @param projectId 项目。
     * @param id 定义。
     * @param page 页码。
     * @param pageSize 有界页大小。
     * @return 运行页。
     */
    PageVO<PipelineRunVO> runs(
            String projectId,
            String id,
            int page,
            int pageSize);

    /**
     * 查询真实运行与节点统计。
     *
     * @param projectId 项目。
     * @param id 定义。
     * @param runId 运行。
     * @return 运行视图。
     */
    PipelineRunVO run(
            String projectId,
            String id,
            String runId);

    /**
     * 对最多一百条真实输入执行预览，不创建任务或新版本。
     *
     * @param projectId 项目。
     * @param id 已保存定义。
     * @param request 固定输入。
     * @return 有界预览与节点统计。
     */
    PipelineDryRunVO preview(
            String projectId,
            String id,
            PipelineRunRequest request);
}
