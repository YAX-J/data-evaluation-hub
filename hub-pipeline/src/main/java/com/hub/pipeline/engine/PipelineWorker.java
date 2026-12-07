package com.hub.pipeline.engine;

import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.dto.task.TaskClaimRequest;
import com.hub.core.enums.TaskType;
import com.hub.core.spi.pipeline.PipelineExecutionAdapter;
import com.hub.pipeline.config.AuthorizationProperties;
import com.hub.pipeline.config.PipelineExecutionProperties;
import com.hub.pipeline.mapper.pipeline.PipelineRunMapper;
import com.hub.pipeline.service.pipeline.PipelineRunTransactions;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 从统一队列领取本服务真实支持的流水线任务，并补偿跨服务终态回报丢失。 */
@Service
@Profile("middleware")
@ConditionalOnProperty(
        prefix = "hub.pipeline",
        name = "worker-enabled",
        havingValue = "true",
        matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
public class PipelineWorker {

    /** 统一租约与配额协议。 */
    private final ControlPlaneClient control;

    /** 受控服务身份。 */
    private final AuthorizationProperties authorization;

    /** 执行后端选择。 */
    private final PipelineExecutionProperties properties;

    /** 实际已部署的执行后端。 */
    private final List<PipelineExecutionAdapter> adapters;

    /** 受容器管理的虚拟线程。 */
    private final ExecutorService pipelineExecutor;

    /** 本服务拥有的运行目录。 */
    private final PipelineRunMapper runs;

    /** 本服务终态短事务。 */
    private final PipelineRunTransactions transactions;

    /** 每实例最大一个真实运行，避免无界后台领取。 */
    private final AtomicBoolean busy = new AtomicBoolean();

    /** 补偿调度也保持单实例有界。 */
    private final AtomicBoolean reconciling = new AtomicBoolean();

    /** 领取实例身份不包含机器秘密。 */
    private final String workerId = "pipeline-" + UUID.randomUUID();

    /** 定期领取真实流水线任务，没有任务时不创建模拟运行。 */
    @Scheduled(fixedDelayString = "${hub.pipeline.poll-delay-millis:1000}")
    public void poll() {
        if (!busy.compareAndSet(false, true)) {
            return;
        }
        pipelineExecutor.submit(
                () -> {
                    try {
                        var choices =
                                adapters.stream()
                                        .filter(
                                                value ->
                                                        value.id().equals(properties.getExecutor()))
                                        .toList();

                        if (choices.size() != 1) {
                            throw new IllegalStateException("执行后端未唯一部署");
                        }

                        var lease =
                                control.claimTask(
                                        authorization.getInternalToken(),
                                        new TaskClaimRequest(workerId, List.of(TaskType.PIPELINE)));

                        if (lease != null) {
                            choices.getFirst().execute(lease);
                        }
                    } catch (Exception exception) {
                        log.debug("流水线本次领取未完成，持久化任务等待下次调度");
                    } finally {
                        busy.set(false);
                    }
                });
    }

    /** 仅同步真实控制面终态，不修改冻结输入或伪造成功产物。 */
    @Scheduled(fixedDelayString = "${hub.pipeline.reconcile-delay-millis:5000}")
    public void reconcile() {
        if (!reconciling.compareAndSet(false, true)) {
            return;
        }
        pipelineExecutor.submit(
                () -> {
                    try {
                        for (var row : runs.pendingReconciliation()) {
                            try {
                                var task =
                                        control.pipelineState(
                                                authorization.getInternalToken(),
                                                row.getProjectId(),
                                                row.getTaskId(),
                                                row.getId());
                                transactions.reconcile(row.getProjectId(), row.getId(), task);
                            } catch (Exception exception) {
                                log.debug("流水线终态本次未能同步，保留持久化绑定等待重试");
                            }
                        }
                    } finally {
                        reconciling.set(false);
                    }
                });
    }
}
