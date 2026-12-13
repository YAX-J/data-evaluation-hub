package com.hub.eval.analytics;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;

/** 共享 ClickHouse Local 独立工作目录和跨文件系统清理逻辑。 */
abstract class ClickHouseLocalTest {

    /** 每个用例独立的表、脚本和诊断日志。 */
    @TempDir(factory = ClickHouseDirectory.class)
    Path directory;

    /**
     * Windows 无法经共享路径删除 Linux 符号链接。在 JUnit 回收目录前仅移除链接本身。
     *
     * @throws IOException 路径校验或清理失败。
     * @throws InterruptedException 清理进程被中断。
     */
    @AfterEach
    void unlinkWslMetadata() throws IOException, InterruptedException {
        if (!ClickHouseDirectory.usesWsl() || directory == null) {
            return;
        }
        String root = ClickHouseDirectory.cliPath(directory);
        if (!root.matches("/tmp/hub-clickhouse-[0-9]+")) {
            throw new IOException("拒绝清理非本次测试临时目录");
        }
        // 直接传递参数，不调用 shell。find 默认不跟随链接，也不会删除普通文件或目录。
        var process = new ProcessBuilder("wsl.exe", "--exec", "find", "-P", root, "-xdev", "-type", "l", "-delete")
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IOException("清理 ClickHouse 测试元数据链接失败");
            }
        } finally {
            process.destroyForcibly();
        }
    }
}
