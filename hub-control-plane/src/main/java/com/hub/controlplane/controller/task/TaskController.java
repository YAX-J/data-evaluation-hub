package com.hub.controlplane.controller.task;

import com.hub.controlplane.service.task.TaskService;
import com.hub.core.dto.task.TaskSubmitRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.TaskType;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.task.TaskRunVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 项目内任务的真实读写接口，身份与权限由服务入口独立检查。 */
@RestController
@Profile("middleware")
@Validated
@RequiredArgsConstructor
@RequestMapping("/api/v1/projects/{projectId}/tasks")
public class TaskController {

    /** 当前控制面任务服务。 */
    private final TaskService tasks;

    /**
     * 提交真实持久化任务；导入必须通过文件入口建立受控源对象。
     *
     * @param projectId 项目。
     * @param key 幂等键。
     * @param body 提交请求。
     * @return 已入队任务。
     */
    @PostMapping
    public TaskRunVO submit(
            @PathVariable String projectId,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody TaskSubmitRequest body) {
        if (Set.of(TaskType.DATASET_IMPORT, TaskType.LEAKAGE_SCAN, TaskType.PIPELINE)
                .contains(body.getType()) || "sut-inference-v1".equals(body.getPayload().get("kind"))) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "导入、泄漏扫描与流水线须通过对应资源入口提交");
        }
        return tasks.submit(projectId, key, body);
    }

    /**
     * 分页查询真实任务。
     *
     * @param projectId 项目。
     * @param page 页码。
     * @param pageSize 页大小。
     * @return 任务分页。
     */
    @GetMapping
    public PageVO<TaskRunVO> list(
            @PathVariable String projectId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return tasks.list(projectId, page, pageSize);
    }

    /**
     * 查询状态、累计成本及断点。
     *
     * @param projectId 项目。
     * @param id 任务。
     * @return 安全状态。
     */
    @GetMapping("/{id}")
    public TaskRunVO get(@PathVariable String projectId, @PathVariable String id) {
        return tasks.get(projectId, id);
    }

    /**
     * 请求取消、暂停或恢复任务。
     *
     * @param projectId 项目。
     * @param id 任务。
     * @param action 操作名。
     * @return 实际状态，运行中取消不会伪造已停止。
     */
    @PostMapping("/{id}/{action:cancel|pause|resume}")
    public TaskRunVO command(
            @PathVariable String projectId,
            @PathVariable String id,
            @PathVariable String action) {
        return tasks.command(projectId, id, action);
    }
}
