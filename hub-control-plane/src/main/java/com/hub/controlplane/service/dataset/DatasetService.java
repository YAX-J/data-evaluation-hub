package com.hub.controlplane.service.dataset;

import com.hub.core.dto.dataset.DatasetRefRequest;
import com.hub.core.dto.dataset.DatasetReviewRequest;
import com.hub.core.dto.dataset.DatasetWriteRequest;
import com.hub.core.dto.dataset.HistoricalPrivacyAttestationRequest;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.dataset.DatasetDiffVO;
import com.hub.core.vo.dataset.DatasetRefVO;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.dataset.DatasetVO;
import com.hub.core.vo.dataset.DatasetVersionVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/** 本服务拥有的数据集资产、版本与引用能力。 */
public interface DatasetService {

    /**
     * 给历史已发布版本追加独立人工确认。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param version 历史发布版本。
     * @param request 无敏感字段确认及依据。
     * @return 带补充证据的原版本视图。
     */
    DatasetVersionVO attestHistoricalPrivacy(
            @NotBlank String project,
            @NotBlank String dataset,
            @NotBlank String version,
            @NotNull @Valid HistoricalPrivacyAttestationRequest request);

    /**
     * 创建私有资产。
     *
     * @param project 项目。
     * @param request 元数据。
     * @return 数据集。
     */
    DatasetVO create(@NotBlank String project, @NotNull @Valid DatasetWriteRequest request);

    /**
     * 获取项目内资产。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @return 元数据。
     */
    DatasetVO get(@NotBlank String project, @NotBlank String dataset);

    /**
     * 分页查询资产。
     *
     * @param project 项目。
     * @param query 关键词。
     * @param page 页码。
     * @param size 页大小。
     * @return 资产分页。
     */
    PageVO<DatasetVO> list(
            @NotBlank String project,
            String query,
            @Min(1) int page,
            @Min(1) @Max(100) int size);

    /**
     * 查询真实版本列表。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param page 页码。
     * @param size 页大小。
     * @return 版本分页。
     */
    PageVO<DatasetVersionVO> versions(
            @NotBlank String project,
            @NotBlank String dataset,
            @Min(1) int page,
            @Min(1) @Max(100) int size);

    /**
     * 读取指定数据集版本元数据。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param version 数据版本。
     * @return 版本视图。
     */
    DatasetVersionVO version(@NotBlank String project, @NotBlank String dataset, @NotBlank String version);

    /**
     * 读取实际私有分片中的样本页。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param version 版本。
     * @param page 页码。
     * @param size 页大小。
     * @return 真实样本分页。
     */
    PageVO<DatasetSampleVO> samples(
            @NotBlank String project,
            @NotBlank String dataset,
            @NotBlank String version,
            @Min(1) int page,
            @Min(1) @Max(100) int size);

    /**
     * 管理员记录人工审核并绑定可核验的隐私证据，不能自动当作机器检测。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param version 版本。
     * @param request 审核结论与证据种类。
     * @return 审核后草稿。
     */
    DatasetVersionVO review(
            @NotBlank String project,
            @NotBlank String dataset,
            @NotBlank String version,
            @NotNull @Valid DatasetReviewRequest request);

    /**
     * 发布审核通过且导入完成的不可变快照。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param version 版本。
     * @return 冻结快照。
     */
    DatasetVersionVO publish(
            @NotBlank String project,
            @NotBlank String dataset,
            @NotBlank String version);

    /**
     * 比较两个完整版本。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param from 旧版本。
     * @param to 新版本。
     * @return 完整计数。
     */
    DatasetDiffVO diff(
            @NotBlank String project,
            @NotBlank String dataset,
            @NotBlank String from,
            @NotBlank String to);

    /**
     * 获取分支和标签。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @return 引用列表。
     */
    List<DatasetRefVO> refs(@NotBlank String project, @NotBlank String dataset);

    /**
     * 绑定或移动版本引用。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param kind BRANCH 或 TAG。
     * @param request 目标及预期旧引用。
     * @return 实际引用。
     */
    DatasetRefVO ref(
            @NotBlank String project,
            @NotBlank String dataset,
            @NotBlank String kind,
            @NotNull @Valid DatasetRefRequest request);

    /**
     * 拒绝绕过新版本导入直接修改或删除样本快照。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param version 版本。
     */
    void rejectMutation(
            @NotBlank String project,
            @NotBlank String dataset,
            @NotBlank String version);
}
