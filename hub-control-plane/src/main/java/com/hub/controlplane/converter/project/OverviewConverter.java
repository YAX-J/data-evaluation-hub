package com.hub.controlplane.converter.project;

import com.hub.controlplane.entity.project.ProjectAuditEntity;
import com.hub.core.enums.TaskType;
import com.hub.core.vo.eval.EvalRunVO;
import com.hub.core.vo.project.OverviewActivityVO;
import com.hub.core.vo.project.OverviewTaskVO;
import com.hub.core.vo.project.OverviewTrendPointVO;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** 概览只读投影到公共视图的转换；只映射已有字段，不补充或推测缺失数据。 */
public final class OverviewConverter {

    /** 项目审计在概览中的固定来源类型。 */
    private static final String AUDIT_ACTIVITY_TYPE = "AUDIT";

    /** 无状态转换器不允许实例化。 */
    private OverviewConverter() {}

    /**
     * 转换最近评测任务。
     *
     * @param runs 评测引擎返回的父级运行。
     * @return 最近任务视图，保持查询返回顺序。
     */
    public static List<OverviewTaskVO> tasks(List<EvalRunVO> runs) {
        return runs.stream()
                .map(
                                run ->
                                OverviewTaskVO.builder()
                                        .id(run.getId())
                                        .name(run.getName())
                                        .type(TaskType.EVALUATION.name())
                                        .status(run.getStatus().name())
                                        .progress(run.getProgress())
                                        .createdAt(run.getCreatedAt())
                                        .build())
                .toList();
    }

    /**
     * 转换最近项目审计活动。
     *
     * @param entities 当前项目最近的审计事件。
     * @return 活动视图，标题直接使用审计 action。
     */
    public static List<OverviewActivityVO> activities(List<ProjectAuditEntity> entities) {
        return entities.stream()
                .map(
                        entity ->
                                OverviewActivityVO.builder()
                                        .id(entity.getId())
                                        .title(entity.getAction())
                                        .type(AUDIT_ACTIVITY_TYPE)
                                        .createdAt(entity.getCreatedAt())
                                        .build())
                .toList();
    }

    /**
     * 构造单个 UTC 日的趋势点。
     *
     * @param day UTC 自然日。
     * @param completed 当日提交且当前已成功的任务数。
     * @param failed 当日提交且当前已失败的任务数。
     * @return 趋势点，日期格式固定为 yyyy-MM-dd。
     */
    public static OverviewTrendPointVO trendPoint(LocalDate day, long completed, long failed) {
        return OverviewTrendPointVO.builder()
                .date(day.format(DateTimeFormatter.ISO_LOCAL_DATE))
                .completed(completed)
                .failed(failed)
                .build();
    }
}
