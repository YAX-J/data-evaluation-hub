package com.hub.controlplane.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 只在演练脚本新建的集群上构造服务库，按库执行迁移、逻辑备份与恢复。 */
final class RecoveryDatabases {

    /** 模块路径仅用来定位各自的真实迁移脚本，不引入服务实现依赖。 */
    static final Map<String, String> MODULES =
            Map.of("control", "hub-control-plane", "pipeline", "hub-pipeline", "evaluation", "hub-eval-engine");

    /** 演练专用目录，禁止从业务 JDBC URL 推断目标。 */
    private final Path work = Path.of(System.getenv("HUB_DR_WORK"));

    /** 本机临时实例的随机监听端口。 */
    private final int port = Integer.parseInt(System.getenv("PGPORT"));

    /**
     * 在任何建库动作前比对临时实例的物理目录。
     *
     * @throws Exception 连接或目录异常时终止。
     */
    void checkCluster() throws Exception {
        var admin = new JdbcTemplate(source("postgres"));
        var actual = admin.queryForObject("SHOW data_directory", String.class);
        assertTrue(Files.isSameFile(work.resolve("db"), Path.of(actual)));
    }

    /**
     * 按库执行全量备份，不使用跨服务 SQL。
     *
     * @param directory 本轮归档目录。
     * @throws Exception 任一库导出失败。
     */
    void backup(Path directory) throws Exception {
        for (var name : MODULES.keySet()) {
            run("pg_dump", "-Fc", "-f", directory.resolve(name + ".dump").toString(), "src_" + name);
        }
    }

    /**
     * 新建空库，源库执行迁移，恢复库只导入备份并验证 Flyway 历史。
     *
     * @param name 固定服务别名。
     * @param archive 归档目录，为空表示构造源库。
     * @return 当前服务的独立访问入口。
     * @throws Exception 还原或校验失败。
     */
    JdbcTemplate create(String name, Path archive) throws Exception {
        var database = (archive == null ? "src_" : "dst_") + name;
        run("createdb", database);
        var source = source(database);
        var migration = Path.of("..", MODULES.get(name), "src/main/resources/db/migration").toRealPath();
        var flyway = Flyway.configure()
                .dataSource(source)
                .locations("filesystem:" + migration)
                .load();
        if (archive == null) {
            assertTrue(flyway.migrate().migrationsExecuted > 0);
        } else {
            run("pg_restore", "--exit-on-error", "--single-transaction", "-d", database,
                    archive.resolve(name + ".dump").toString());
            flyway.validate();
            assertEquals(0, flyway.info().pending().length);
        }
        return new JdbcTemplate(source);
    }

    /**
     * 构造只允许回环连接的演练数据源。
     *
     * @param name 临时库名。
     * @return 无连接池的独立数据源。
     */
    private DriverManagerDataSource source(String name) {
        return new DriverManagerDataSource(
                "jdbc:postgresql://127.0.0.1:" + port + "/" + name,
                "dr_admin",
                System.getenv("PGPASSWORD"));
    }

    /**
     * 继承进程内一次性密码，不将凭据传入命令行。
     *
     * @param tool PostgreSQL 工具名。
     * @param arguments 工具参数。
     * @throws Exception 超时或子进程异常。
     */
    private void run(String tool, String... arguments) throws Exception {
        var binary = Path.of(System.getenv("HUB_DR_PG_BIN"), tool + ".exe");
        var command = new ArrayList<>(List.of(binary.toString(), "-w", "-h", "127.0.0.1",
                "-p", String.valueOf(port), "-U", "dr_admin"));
        command.addAll(List.of(arguments));
        var process = new ProcessBuilder(command).inheritIO().start();
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor();
            throw new IllegalStateException(tool + " 超时");
        }
        assertEquals(0, process.exitValue(), tool);
    }
}
