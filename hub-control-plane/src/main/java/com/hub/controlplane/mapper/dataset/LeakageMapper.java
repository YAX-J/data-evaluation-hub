package com.hub.controlplane.mapper.dataset;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hub.controlplane.entity.dataset.LeakageMatchEntity;
import com.hub.controlplane.entity.dataset.LeakageScanEntity;
import com.hub.controlplane.entity.dataset.LeakageTrainingProjection;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Param;

/** LeakageMapper 的纯数据库访问契约；项目业务 SQL 均由 XML 明确限定归属。 */
public interface LeakageMapper extends BaseMapper<LeakageScanEntity> {

    /**
     * 查询当前项目全部已发布训练版本。
     *
     * @param projectId 项目隔离标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<LeakageTrainingProjection> training(@Param("projectId") String projectId);

    /**
     * 读取指定扫描任务冻结的完整训练基线。
     *
     * @param projectId 项目隔离标识。
     * @param taskId 当前项目真实任务标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<LeakageTrainingProjection> trainingForTask(
            @Param("projectId") String projectId,
            @Param("taskId") String taskId);

    /**
     * 幂等写入固定候选输入的扫描报告。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int create(@Param("projectId") String projectId, @Param("entity") LeakageScanEntity entity);

    /**
     * 按有界批次保存扫描任务的训练版本清单。
     *
     * @param projectId 项目隔离标识。
     * @param taskId 当前项目真实任务标识。
     * @param versions 当前有界批次的固定训练版本清单。
     * @return 受影响行数。
     */
    int insertTraining(
            @Param("projectId") String projectId,
            @Param("taskId") String taskId,
            @Param("versions") List<String> versions);

    /**
     * 将草稿绑定到当前扫描任务并重置待审状态。
     *
     * @param projectId 项目隔离标识。
     * @param taskId 当前项目真实任务标识。
     * @param versionId 本项目版本标识。
     * @return 受影响行数。
     */
    int bindVersion(
            @Param("projectId") String projectId,
            @Param("taskId") String taskId,
            @Param("versionId") String versionId);

    /**
     * 读取指定项目、版本及扫描任务的实际报告。
     *
     * @param projectId 项目隔离标识。
     * @param versionId 本项目版本标识。
     * @param taskId 当前项目真实任务标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<LeakageScanEntity> report(
            @Param("projectId") String projectId,
            @Param("versionId") String versionId,
            @Param("taskId") String taskId);

    /**
     * 读取本项目版本当前绑定的扫描任务标识。
     *
     * @param projectId 项目隔离标识。
     * @param versionId 本项目版本标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<String> latest(
            @Param("projectId") String projectId,
            @Param("versionId") String versionId);

    /**
     * 验证当前扫描任务冻结的候选指纹。
     *
     * @param projectId 项目隔离标识。
     * @param taskId 当前项目真实任务标识。
     * @param hash 已冻结输入或提交键的摘要。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    boolean matchesContent(
            @Param("projectId") String projectId,
            @Param("taskId") String taskId,
            @Param("hash") String hash);

    /**
     * 幂等写入已完整比较的候选最佳匹配。
     *
     * @param projectId 项目隔离标识。
     * @param taskId 当前项目真实任务标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int match(
            @Param("projectId") String projectId,
            @Param("taskId") String taskId,
            @Param("entity") LeakageMatchEntity entity);

    /**
     * 保存当前待完成扫描报告的真实检查点。
     *
     * @param projectId 项目隔离标识。
     * @param taskId 当前项目真实任务标识。
     * @param count 本次已经确认的样本数。
     * @return 受影响行数。
     */
    int progress(
            @Param("projectId") String projectId,
            @Param("taskId") String taskId,
            @Param("count") long count);

    /**
     * 冻结已经扫描完全部候选的报告结论。
     *
     * @param projectId 项目隔离标识。
     * @param taskId 当前项目真实任务标识。
     * @param status 目标状态。
     * @return 受影响行数。
     */
    int complete(
            @Param("projectId") String projectId,
            @Param("taskId") String taskId,
            @Param("status") String status);

    /**
     * 只更新仍绑定当前扫描任务的草稿结论。
     *
     * @param projectId 项目隔离标识。
     * @param taskId 当前项目真实任务标识。
     * @param status 目标状态。
     * @return 受影响行数。
     */
    int completeVersion(
            @Param("projectId") String projectId,
            @Param("taskId") String taskId,
            @Param("status") String status);

    /**
     * 分页读取疑似匹配的元数据并排除训练正文。
     *
     * @param projectId 项目隔离标识。
     * @param taskId 当前项目真实任务标识。
     * @param limit 有界页大小。
     * @param offset 稳定排序偏移。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<LeakageMatchEntity> matches(
            @Param("projectId") String projectId,
            @Param("taskId") String taskId,
            @Param("limit") int limit,
            @Param("offset") long offset);
}
