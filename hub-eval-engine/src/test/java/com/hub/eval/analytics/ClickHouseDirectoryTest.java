package com.hub.eval.analytics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 校验 WSL 共享目录的边界，不要求本机安装 WSL。 */
class ClickHouseDirectoryTest {

    /** 发行版名称可包含版本号，但不能指定远程共享或跳出临时目录。 */
    @Test
    void limitsTemporaryFilesToTheLocalDistro() {
        assertEquals("\\\\wsl.localhost\\Ubuntu-24.04\\tmp", ClickHouseDirectory.wslRoot("Ubuntu-24.04"));
        for (String invalid : List.of("", "..", "linux/other", "linux\\tmp", "\\\\host", "a\nb")) {
            assertThrows(IllegalArgumentException.class, () -> ClickHouseDirectory.wslRoot(invalid));
        }
    }
}
