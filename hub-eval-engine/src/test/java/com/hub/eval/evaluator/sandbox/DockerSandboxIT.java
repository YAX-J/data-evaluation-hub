package com.hub.eval.evaluator.sandbox;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** 显式提供本地镜像摘要时执行真实容器隔离验证。 */
@EnabledIfEnvironmentVariable(named = "HUB_IT_SANDBOX_IMAGE", matches = ".+@sha256:[0-9a-f]{64}")
class DockerSandboxIT {

    /** 验证超时、宿主挂载隔离、网络隔离和退出后的资源回收。 */
    @Test
    void enforcesIsolationAndTimeout() throws Exception {
        var config = new SandboxProperties();
        config.setImage(System.getenv("HUB_IT_SANDBOX_IMAGE"));
        var sandbox = new DockerSandbox(config, new ObjectMapper());
        var canary = Files.createTempFile("hub-sandbox-canary", ".txt");
        try {
            Files.writeString(canary, "isolated-canary");
            var probe = sandbox.run("""
                    import json, os, socket, sys
                    source = json.load(sys.stdin)["path"]
                    writable = True
                    try:
                        with open('/outside-tmp', 'w') as out:
                            out.write('unexpected')
                    except OSError:
                        writable = False
                    connected = True
                    try:
                        socket.create_connection(('192.0.2.1', 9), 1).close()
                    except OSError:
                        connected = False
                    print(json.dumps({"hostVisible": os.path.isfile(source), "writable": writable, "network": connected}))
                    """, Map.of("path", canary.toString()));
            assertThat(probe.path("hostVisible").asBoolean(true)).isFalse();
            assertThat(probe.path("writable").asBoolean(true)).isFalse();
            assertThat(probe.path("network").asBoolean(true)).isFalse();
        } finally {
            Files.deleteIfExists(canary);
        }
        var started = Instant.now();
        assertThat(sandbox.run("while True: pass", Map.of()).isMissingNode()).isTrue();
        assertThat(Duration.between(started, Instant.now())).isLessThan(Duration.ofSeconds(12));
        assertThat(sandbox.run("print('true')", Map.of()).asBoolean()).isTrue();
    }
}
