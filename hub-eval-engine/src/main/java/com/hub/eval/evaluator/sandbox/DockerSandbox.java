package com.hub.eval.evaluator.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/** 用一次性断网容器执行固定解释器，真实候选代码仅作为容器标准输入。 */
@Component
@EnableConfigurationProperties(SandboxProperties.class)
@RequiredArgsConstructor
public class DockerSandbox {

    /** 限制单实例同时存在的临时容器。 */
    private final Semaphore slots = new Semaphore(4);

    /** 部署层信任的可执行文件和镜像。 */
    private final SandboxProperties settings;

    /** 沙箱输入输出 JSON。 */
    private final ObjectMapper json;

    /**
     * 执行一个有限大小请求并取得受限 JSON 结果。
     *
     * @param harness 服务发布的可信解释器入口。
     * @param payload 数据和候选代码。
     * @return 沙箱结果；超时或候选退出时返回缺失节点。
     */
    JsonNode run(String harness, Map<String, Object> payload) {
        String image = settings.getImage();
        if (image == null || !image.matches("[A-Za-z0-9./_:-]+@sha256:[0-9a-f]{64}")) {
            throw unavailable("沙箱镜像尚未配置");
        }
        String name = "hub-eval-" + UUID.randomUUID();
        boolean acquired = false;
        Process process = null;
        try {
            acquired = slots.tryAcquire(5, TimeUnit.SECONDS);
            if (!acquired) {
                throw unavailable("沙箱执行容量已满");
            }
            byte[] input = json.writeValueAsBytes(payload);
            if (input.length > 1024 * 1024) {
                throw new IllegalArgumentException("沙箱输入超过上界");
            }
            process = new ProcessBuilder(command(name, image, harness))
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            Process running = process;
            try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
                var send = threads.submit(() -> {
                    try (var stream = running.getOutputStream()) {
                        stream.write(input);
                    }
                    return null;
                });
                var receive = threads.submit(() -> running.getInputStream().readNBytes(256 * 1024 + 1));
                try {
                    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
                    if (!running.waitFor(5, TimeUnit.SECONDS)) {
                        return json.missingNode();
                    }
                    if (running.exitValue() == 125 || running.exitValue() == 126 || running.exitValue() == 127) {
                        throw unavailable("沙箱运行环境不可用");
                    }
                    if (running.exitValue() != 0) {
                        return json.missingNode();
                    }
                    send.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                    byte[] output = receive.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                    return output.length > 256 * 1024 ? json.missingNode() : json.readTree(output);
                } catch (TimeoutException | ExecutionException exception) {
                    return json.missingNode();
                } finally {
                    if (running.isAlive()) {
                        running.destroyForcibly();
                    }
                    running.getInputStream().close();
                    running.getOutputStream().close();
                }
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw unavailable("沙箱调用被中断");
        } catch (IOException exception) {
            if (process != null) {
                return json.missingNode();
            }
            throw unavailable("无法启动 Docker 沙箱");
        } finally {
            try {
                if (process != null) {
                    remove(name);
                }
            } finally {
                if (acquired) {
                    slots.release();
                }
            }
        }
    }

    /**
     * 构造固定安全容器参数，不挂载宿主目录、套接字或凭证。
     *
     * @param name 唯一容器名。
     * @param image 已审核镜像摘要。
     * @param harness 固定 Python 入口。
     * @return Docker 参数列表。
     */
    List<String> command(String name, String image, String harness) {
        return List.of(settings.getExecutable(), "run", "--rm", "--pull=never", "--name", name,
                "--network=none", "--read-only", "--user=65534:65534", "--cap-drop=ALL",
                "--security-opt=no-new-privileges", "--cpus=0.5", "--memory=256m", "--memory-swap=256m",
                "--pids-limit=24", "--ulimit", "nofile=64:64", "--ipc=none", "--tmpfs",
                "/tmp:rw,noexec,nosuid,nodev,size=16m", "--log-driver=none", "--entrypoint=python3",
                "-i", image, "-I", "-B", "-u", "-c", harness);
    }

    /**
     * 超时后通过 Docker API 销毁已知容器，避免只停止前端 CLI。
     *
     * @param name 本次唯一名称。
     */
    private void remove(String name) {
        // 恢复线程中断标记前执行有限时的清理。
        boolean interrupted = Thread.interrupted();
        Process cleanup = null;
        try {
            cleanup = new ProcessBuilder(settings.getExecutable(), "rm", "-f", name)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
            if (!cleanup.waitFor(4, TimeUnit.SECONDS)) {
                cleanup.destroyForcibly();
                throw unavailable("沙箱清理未得到确认");
            }
        } catch (IOException exception) {
            throw unavailable("沙箱清理不可用");
        } catch (InterruptedException exception) {
            interrupted = true;
            if (cleanup != null) {
                cleanup.destroyForcibly();
            }
            throw unavailable("沙箱清理被中断");
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * 生成与容器内容无关的运行环境错误。
     *
     * @param message 稳定文案。
     * @return 安全异常。
     */
    private HubException unavailable(String message) {
        return new HubException(ErrorCode.SERVICE_UNAVAILABLE, message);
    }
}
