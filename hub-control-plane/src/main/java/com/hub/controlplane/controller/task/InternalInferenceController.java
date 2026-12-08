package com.hub.controlplane.controller.task;

import com.hub.clients.eval.InferenceServiceSignature;
import com.hub.controlplane.service.auth.InternalCaller;
import com.hub.controlplane.service.auth.InternalScope;
import com.hub.controlplane.service.auth.InternalServiceGuard;
import com.hub.controlplane.service.auth.SessionCsrfService;
import com.hub.controlplane.service.task.InferenceTasks;
import com.hub.core.dto.sut.InferenceSubmission;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.task.TaskRunVO;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 推理服务内部接口，临时取密不复用常规项目凭证 API。 */
@Hidden
@Profile("middleware")
@Validated
@RestController
public class InternalInferenceController {

    /** 常规内部服务验证，用于任务提交和样本读取。 */
    private final InternalServiceGuard service;

    /** 控制面推理执行边界。 */
    private final InferenceTasks tasks;

    /** 验证转发写请求的真实会话和 CSRF。 */
    private final SessionCsrfService csrf;

    /** 保证签名请求在任何实例仅接受一次。 */
    private final StringRedisTemplate redis;

    /** 单独配置的评测服务签名密钥。 */
    private final String signingKey;

    /**
     * 初始化内部推理接口。
     *
     * @param service 常规内部身份守卫。
     * @param tasks 推理执行服务。
     * @param csrf 真实会话的 CSRF 验证。
     * @param redis 共享 Redis。
     * @param signingKey 专用签名密钥。
     */
    public InternalInferenceController(
            InternalServiceGuard service,
            InferenceTasks tasks,
            SessionCsrfService csrf,
            StringRedisTemplate redis,
            @Value("${hub.inference.signing-key:}") String signingKey) {
        this.service = service;
        this.tasks = tasks;
        this.csrf = csrf;
        this.redis = redis;
        this.signingKey = signingKey;
    }

    /**
     * 按真实用户会话发起受控任务。
     *
     * @param caller 调用方服务标识。
     * @param token 内部服务身份。
     * @param projectId 项目。
     * @param key 幂等键。
     * @param submission 执行配置。
     * @param request 转发的真实用户会话。
     * @return 真实任务状态。
     */
    @PostMapping("/internal/v1/projects/{projectId}/inference-submissions")
    public TaskRunVO submit(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @PathVariable String projectId,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody InferenceSubmission submission,
            HttpServletRequest request) {
        service.require(InternalScope.INFERENCE, caller, token);
        csrf.verify(request);
        return tasks.submit(projectId, key, submission);
    }

    /**
     * 读取当前租约绑定的评测样本页。
     *
     * @param caller 调用方服务标识。
     * @param token 内部服务令牌。
     * @param projectId 项目。
     * @param taskId 任务。
     * @param lease 当前租约。
     * @param offset 起始位置。
     * @param size 分页大小。
     * @return 一页真实样本。
     */
    @GetMapping("/internal/v1/projects/{projectId}/inference-tasks/{taskId}/samples")
    public List<DatasetSampleVO> samples(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @PathVariable String projectId,
            @PathVariable String taskId,
            @RequestHeader("X-Hub-Lease") String lease,
            @RequestParam @Min(0) long offset,
            @RequestParam @Min(1) @Max(512) int size) {
        service.require(InternalScope.INFERENCE, caller, token);
        return tasks.samples(projectId, taskId, lease, offset, size);
    }

    /**
     * 经 HTTPS、独立签名和租约返回单次内存凭证。
     *
     * @param projectId 项目。
     * @param taskId 任务。
     * @param caller 调用方服务标识，只允许评测引擎。
     * @param lease 当前租约。
     * @param time 请求时间。
     * @param nonce 一次性请求标识。
     * @param signature 专用服务签名。
     * @param request 用于校验真实传输状态。
     * @param response 禁止缓存的响应。
     * @throws IOException 无法写入或连接已关闭。
     */
    @PostMapping(InferenceServiceSignature.PATH)
    public void consume(
            @PathVariable String projectId,
            @PathVariable String taskId,
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader("X-Hub-Lease") String lease,
            @RequestHeader("X-Hub-Signature-Time") long time,
            @RequestHeader("X-Hub-Signature-Nonce") String nonce,
            @RequestHeader("X-Hub-Signature") String signature,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        if (!InternalCaller.EVAL_ENGINE.matches(caller) || !request.isSecure() || signingKey.length() < 32
                || !projectId.matches("[A-Za-z0-9_-]{1,128}") || !taskId.matches("[A-Za-z0-9_-]{1,128}")
                || !lease.matches("[A-Za-z0-9_-]{24,128}")
                || !nonce.matches("[0-9a-f]{32}") || !signature.matches("[0-9a-f]{64}")
                || !InferenceServiceSignature.current(time, Instant.now())) {
            throw new HubException(ErrorCode.FORBIDDEN, "内部取密授权无效");
        }
        String expected = InferenceServiceSignature.sign(signingKey, projectId, taskId, lease, time, nonce);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                signature.getBytes(StandardCharsets.US_ASCII))
                || !Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(
                        "hub:control:inference:nonce:" + nonce, "1", Duration.ofSeconds(61)))) {
            throw new HubException(ErrorCode.FORBIDDEN, "内部取密授权无效");
        }

        byte[] secret = tasks.consume(projectId, taskId, lease);
        try {
            response.setContentType("application/octet-stream");
            response.setHeader("Cache-Control", "no-store");
            response.setContentLength(secret.length);
            response.getOutputStream().write(secret);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
    }
}
