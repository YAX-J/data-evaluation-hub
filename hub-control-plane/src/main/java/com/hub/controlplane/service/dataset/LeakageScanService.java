package com.hub.controlplane.service.dataset;

import com.hub.core.bo.dataset.DatasetVersionRow;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.dataset.LeakageMatchVO;
import com.hub.core.vo.dataset.LeakageReportVO;
import com.hub.core.vo.task.TaskRunVO;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

/** 本服务的异步防泄漏与版本发布检查能力。 */
public interface LeakageScanService {

    /**
     * 按真实版本与固定服务端策略幂等提交扫描。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param version 版本。
     * @param key 幂等键。
     * @return 持久化异步任务。
     */
    TaskRunVO submit(
            @NotBlank String project,
            @NotBlank String dataset,
            @NotBlank String version,
            @NotBlank String key);

    /**
     * 获取版本最近扫描，没有扫描时返回 null。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param version 版本。
     * @return 实际报告或 null。
     */
    LeakageReportVO latest(
            @NotBlank String project,
            @NotBlank String dataset,
            @NotBlank String version);

    /**
     * 获取明确扫描的疑似项完整分页。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param version 版本。
     * @param task 扫描任务。
     * @param page 页码。
     * @param size 页大小。
     * @return 安全标识分页。
     */
    PageVO<LeakageMatchVO> matches(
            @NotBlank String project,
            @NotBlank String dataset,
            @NotBlank String version,
            @NotBlank String task,
            @Min(1) int page,
            @Min(1) @Max(100) int size);

    /**
     * 发布事务内检查分区隔离及与当前训练基线一致的完整扫描。
     *
     * @param project 项目。
     * @param snapshot 已由调用方授权并锁定的版本。
     */
    void requirePublishable(String project, DatasetVersionRow snapshot);
}
