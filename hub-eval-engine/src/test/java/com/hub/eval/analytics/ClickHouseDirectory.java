package com.hub.eval.analytics;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.extension.AnnotatedElementContext;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.io.TempDirFactory;

/** 让真实 ClickHouse Local 在执行端的文件系统建表，目录隔离与清理由 JUnit 负责。 */
final class ClickHouseDirectory implements TempDirFactory {

    /**
     * 通过默认发行版共享目录写入 WSL 原生临时盘，避免数据分片反复读写 Windows 挂载盘。
     *
     * @param element 临时目录注入点。
     * @param context 当前测试上下文。
     * @return 当前用例独占的临时目录。
     * @throws IOException 找不到原生临时目录或不能安全识别发行版。
     * @throws InterruptedException 等待 WSL 时被中断。
     */
    @Override
    public Path createTempDirectory(AnnotatedElementContext element, ExtensionContext context)
            throws IOException, InterruptedException {
        if (!usesWsl()) {
            return Files.createTempDirectory("hub-clickhouse-");
        }
        var process = new ProcessBuilder("wsl.exe", "--", "printenv", "WSL_DISTRO_NAME")
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IOException("无法识别 WSL 默认发行版，请检查 wsl.exe 与默认发行版");
            }
            String distro = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            return Files.createTempDirectory(Path.of(wslRoot(distro)), "hub-clickhouse-");
        } finally {
            process.destroyForcibly();
        }
    }

    /**
     * 只允许本机发行版名，拒绝路径分隔符与父目录。
     *
     * @param distro 默认发行版名。
     * @return Windows 可访问的 WSL 临时目录。
     */
    static String wslRoot(String distro) {
        if (!distro.matches("[a-zA-Z0-9_][a-zA-Z0-9_.-]*")) {
            throw new IllegalArgumentException("WSL 发行版名称无效");
        }
        return "\\\\wsl.localhost\\" + distro + "\\tmp";
    }

    /**
     * 识别 Windows JVM 调用 Linux 可执行文件的组合。
     *
     * @return 是否经 WSL 启动。
     */
    static boolean usesWsl() {
        return File.separatorChar == '\\'
                && System.getenv().getOrDefault("HUB_IT_CLICKHOUSE_LOCAL", "").startsWith("/");
    }

    /**
     * 传给 Linux 进程的是发行版内部绝对路径，保留其他系统的原生路径。
     *
     * @param path 临时目录中的脚本或数据路径。
     * @return ClickHouse Local 可读取的绝对路径。
     */
    static String cliPath(Path path) {
        Path absolute = path.toAbsolutePath();
        if (!usesWsl()) {
            return absolute.toString();
        }
        return "/" + absolute.getRoot().relativize(absolute).toString().replace('\\', '/');
    }
}
