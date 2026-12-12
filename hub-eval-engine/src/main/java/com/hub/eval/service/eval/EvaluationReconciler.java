package com.hub.eval.service.eval;

import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.bo.eval.EvalReconcileCandidate;
import com.hub.core.bo.eval.EvalRunSnapshot;
import com.hub.core.dto.report.ReportTaskScopeRequest;
import com.hub.core.enums.TaskStatus;
import com.hub.core.vo.eval.EvalChildObservation;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.eval.service.sut.SutRegistryService;
import com.hub.infra.security.AuthorizationProperties;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 用控制面已接受的真实任务恢复父子关联并维护报告状态索引。 */
@Component
@Profile("middleware")
@RequiredArgsConstructor
@Slf4j
public class EvaluationReconciler {

    /** 单轮领取有界数量的父运行。 */
    private static final int BATCH_SIZE = 32;

    /** 这些子任务状态在控制面不可再转换。 */
    private static final Set<TaskStatus> TERMINAL = Set.of(TaskStatus.SUCCEEDED, TaskStatus.FAILED, TaskStatus.CANCELLED);

    /** 评测库租约与关联。 */
    private final EvaluationStore store;

    /** 控制面的权威状态与任务回执。 */
    private final ControlPlaneClient control;

    /** 评测服务内部身份。 */
    private final AuthorizationProperties authorization;

    /** 周期核对分发已到期的父运行，为每个项目批量读取控制面收据。 */
    @Scheduled(fixedDelayString = "${hub.evaluation.reconcile-delay-ms:3000}")
    public void reconcile() {
        var projects = store.claimReconciliation(BATCH_SIZE).stream()
                .collect(Collectors.groupingBy(EvalReconcileCandidate::getProjectId));
        projects.forEach((project, candidates) -> {
            try {
                var request = new ReportTaskScopeRequest(candidates.stream().map(EvalReconcileCandidate::getId).toList());
                var observed = control.evaluationChildren(authorization.getInternalToken(), project, request).stream()
                        .collect(Collectors.groupingBy(EvalChildObservation::getParentId));
                for (var run : candidates) {
                    reconcile(run, observed.getOrDefault(run.getId(), List.of()));
                }
            } catch (RuntimeException exception) {
                // 控制面不可用不等同于子任务缺失，领取的记录会在下次到期后重试。
                log.warn("评测任务核对暂不可用，稍后重试，异常类型={}", exception.getClass().getSimpleName());
            }
        });
    }

    /**
     * 验证原项目身份和幂等键后关联已接收的任务，并更新父任务状态索引。
     *
     * @param candidate 已领取的父运行标识及身份。
     * @param children 控制面实际接收的候选任务。
     */
    private void reconcile(EvalReconcileCandidate candidate, List<EvalChildObservation> children) {
        String project = candidate.getProjectId();
        String parent = candidate.getId();
        var run = store.run(project, parent);
        var targets = run.getRequest().getSutIds();
        var accepted = matchingChildren(candidate.getSubject(), run, children);

        var linked = run.getChildren();
        for (var child : accepted.values()) {
            if (!linked.containsKey(child.getTargetId())) {
                store.link(project, parent, child.getTargetId(), child.getId());
            }
        }
        boolean incomplete = targets.stream().anyMatch(target -> !linked.containsKey(target) && !accepted.containsKey(target));
        var states = accepted.values().stream()
                .filter(child -> !linked.containsKey(child.getTargetId())
                        || Objects.equals(linked.get(child.getTargetId()), child.getId()))
                .map(EvalChildObservation::getStatus)
                .toList();
        boolean complete = states.size() == targets.size();
        boolean cancelled = EvaluationStore.CANCELLED_SUBMISSION.equals(run.getSubmissionError());
        var status = EvaluationService.aggregateStatus(Set.copyOf(states), complete, incomplete, cancelled);
        boolean settled = cancelled ? status == TaskStatus.CANCELLED
                : incomplete || (complete && states.stream().allMatch(TERMINAL::contains));
        store.reconcile(candidate, incomplete, status, settled);
    }

    /**
     * 核对控制面的真实回执归属与固定幂等键，取消与后台恢复使用相同规则。
     *
     * @param subject 原提交者。
     * @param run 固定评测快照。
     * @param children 候选回执。
     * @return 按被测版本索引的已接收任务。
     */
    static Map<String, EvalChildObservation> matchingChildren(
            String subject, EvalRunSnapshot run, List<EvalChildObservation> children) {
        return children.stream()
                .filter(child -> Objects.equals(subject, child.getSubject())
                        && run.getId().equals(child.getParentId())
                        && run.getRequest().getSutIds().contains(child.getTargetId()))
                .filter(child -> SutRegistryService.inferenceKey(EvaluationService.childKey(run.getId(), child.getTargetId()))
                        .equals(child.getRequestKey()))
                .collect(Collectors.toMap(EvalChildObservation::getTargetId, child -> child));
    }
}
