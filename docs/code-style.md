# data-evaluation-hub 代码风格与可读性规范

本规范适用于 `data-evaluation-hub` 仓库中的所有后端 Java（Java 21 + Spring Boot 3.x）与前端 TypeScript / React（`hub-web`）代码。无论是编写新代码，还是对存量代码进行可读性重构，均须配合 [AGENTS.md](../AGENTS.md) 共同遵守。

> 仓库内标杆参考实现：[EvaluationContext.java](../hub-core/src/main/java/com/hub/core/bo/eval/EvaluationContext.java)、[ClickHouseClient.java](../hub-eval-engine/src/main/java/com/hub/eval/analytics/ClickHouseClient.java)、[RequestTraceFilter.java](../hub-gateway/src/main/java/com/hub/gateway/filter/RequestTraceFilter.java)。

---

## 一、核心原则：严禁单行压缩

### 1. 注解独占一行

- 类、接口、枚举、字段、方法上的每一个注解必须**单独占一行**，禁止将多个注解横向拼接在同一行。
- 禁止将注解与类、字段、方法声明写在同一行（例如禁止 `@PostMapping public Foo create(...)`）。
- 仅方法参数上的简短修饰注解（如 `@PathVariable String id`、`@Valid @RequestBody FooRequest request`）允许随参数同行。

### 2. 注释必须与代码换行

- 禁止 `/** 注释内容 */ private String name;` 这类注释与字段/代码写在同一行的写法。
- 字段简短 Javadoc 独占一行并置于字段注解上方；多行 Javadoc 采用标准 `/** ... */` 块格式，描述正文与 `@param` / `@return` / `@throws` 之间保留一个 `*` 空行。
- 方法体内的 `//` 说明注释置于被解释语句上方独立一行，不追加在语句末尾或代码同一行。

### 3. 方法签名与方法体强制换行

- 禁止将方法签名与 `{ return ...; }` 或实现语句写在同一行。
- 左大括号 `{` 置于声明行末尾（K&R 风格），方法体从下一行缩进开始，右大括号 `}` 独占一行。
- 唯一例外：工具类私有的无参空构造器（如 `private CanonicalJson() {}`）或空标记类。

### 4. 一行一条语句，控制流强制花括号

- 禁止在同一行用 `;` 拼接多条语句（如 `var a = 1; var b = 2;`）。
- `if`、`else`、`for`、`while`、`try`、`catch` 必须使用 `{}` 包裹并换行；禁止无花括号单行 `if (...) return;`，禁止压缩单行 `if (...) { doSomething(); return; }`。

---

## 二、空格、缩进、空行与断行

### 1. 缩进与行宽

- **Java**：统一 4 空格缩进（禁止 Tab），建议单行不超过 120 字符。
- **TypeScript / TSX**：遵循 [hub-web/.prettierrc.json](../hub-web/.prettierrc.json)（2 空格缩进、单引号、行宽 100、尾随逗号）。

### 2. 强制空格规则

- 逗号 `,` 后必须保留 1 个空格；禁止 `foo(a,b)`、`@RequestParam(defaultValue="1")` 这类紧凑写法。
- 赋值号 `=`、二元运算符（`+`、`-`、`==`、`!=`、`&&`、`||` 等）以及三元运算符 `? :` 两侧必须各保留 1 个空格。
- 关键字 `if`、`else`、`for`、`while`、`switch`、`try`、`catch` 与 `(` 或 `{` 之间必须保留 1 个空格。

### 3. 空行呼吸感

- **Java 文件区块之间**各保留 1 个空行：`package` 声明 → `import` 区块 → 类 Javadoc 与类声明 → 静态常量 → 成员变量 → 构造器 → 方法。
- **类成员之间**：带注解或 Javadoc 的字段之间保留 1 个空行；方法与方法之间**必须**保留 1 个空行。
- **方法内部**：按“参数校验 → 数据准备 → 核心处理 → 返回/清理”使用 1 个空行分段，避免无空行的大段代码堆叠。
- **TypeScript / TSX 文件**：顶层常量、`type` / `interface`、React 组件及导出函数之间必须保留 1 个空行。

### 4. 超长参数与表达式断行

- 方法参数较多或带有多个注解导致单行过长时，每个参数占一行，统一按 8 空格（双倍缩进）对齐，避免半折行半同行。
- 长链式调用（Stream、`HttpRequest`、`JdbcTemplate`）按 `.` 合理换行；复杂条件或嵌套三元运算符改写为 `if / else`、`switch` 表达式或具名局部变量/私有方法。

---

## 三、Java 21 与工程编码细节

1. **禁止通配符导包与无用导包**
   - 禁止使用 `import xxx.*;`，全部显式导入并清理未使用的 `import`。
   - 除存在同名类冲突外，禁止在正文或注解中使用全限定类名（如 `@io.swagger.v3.oas.annotations.Hidden` 应导入 `Hidden`）。
2. **多行 SQL 与长文本使用 Text Block**
   - JDBC / SQL 语句或 JSON 模板超过一行时，优先使用 Java 21 Text Block（`""" ... """`）按关键字换行缩进，避免用 `+` 拼接超长单行 SQL。
3. **局部命名语义清晰**
   - 禁止无意义单字母局部变量（如 `m`、`e` 等），应使用清晰命名（如 `metadata`、`encrypted`、`exception`）。
4. **注释语言统一**
   - Java 类、接口、枚举、字段、显式方法与构造器遵循 [AGENTS.md](../AGENTS.md) 使用中文 Javadoc；前端关键模块与非显而易见的状态流转亦使用简洁中文注释。

---

## 四、正反示例对照

### 示例 1：Controller 与注解排版

**不规范（压缩、缺空格、缺空行、通配符导包）**：

```java
package com.hub.controlplane.controller.registry;
import com.hub.core.vo.registry.*;
/** 项目插件登记及配置校验入口。 */
@RestController @Profile("middleware") @RequiredArgsConstructor
@RequestMapping("/api/v1/projects/{projectId}")
public class PluginController {
    /** 项目业务。 */ private final PluginService service;
    /**
     * 登记页。
     * @param projectId 项目。
     * @return 项目快照页。
     */
    @GetMapping("/plugins") public PageVO<PluginVO> list(@PathVariable String projectId,@RequestParam(defaultValue="1") int page) { return service.list(projectId,page); }
}
```

**规范（清晰分层、呼吸感强）**：

```java
package com.hub.controlplane.controller.registry;

import com.hub.controlplane.service.registry.PluginService;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.registry.PluginVO;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 项目插件登记及配置校验入口。
 */
@RestController
@Profile("middleware")
@RequiredArgsConstructor
@RequestMapping("/api/v1/projects/{projectId}")
public class PluginController {

    /** 项目插件业务服务。 */
    private final PluginService service;

    /**
     * 分页查询当前项目已登记的插件快照。
     *
     * @param projectId 项目标识。
     * @param page 页码，从 1 开始。
     * @return 项目插件分页结果。
     */
    @GetMapping("/plugins")
    public PageVO<PluginVO> list(
            @PathVariable String projectId,
            @RequestParam(defaultValue = "1") int page) {
        return service.list(projectId, page);
    }
}
```

### 示例 2：Mapper SQL 与控制流排版

**不规范**：

```java
public void update(String project,CredentialRow row) {
    var m=row.getMetadata(); var e=row.getEncrypted();
    int changed=jdbc.update("UPDATE project_credentials SET name=?,description=? WHERE project_id=? AND id=? AND revision=?",
        m.getName(),m.getDescription(),project,m.getId(),m.getRevision());
    if(changed!=1) throw new HubException(ErrorCode.CONFLICT,"凭证已被修改，请刷新后重试");
}
```

**规范**：

```java
public void update(String projectId, CredentialRow row) {
    var metadata = row.getMetadata();
    var encrypted = row.getEncrypted();
    String sql = """
            UPDATE project_credentials
            SET name = ?,
                description = ?,
                revision = revision + 1,
                key_id = ?,
                iv = ?,
                ciphertext = ?,
                updated_at = now()
            WHERE project_id = ?
              AND id = ?
              AND revision = ?
            """;

    int changed = jdbc.update(
            sql,
            metadata.getName(),
            metadata.getDescription(),
            encrypted.getKeyId(),
            encrypted.getIv(),
            encrypted.getCiphertext(),
            projectId,
            metadata.getId(),
            metadata.getRevision());

    if (changed != 1) {
        throw new HubException(ErrorCode.CONFLICT, "凭证已被修改，请刷新后重试");
    }
}
```

---

## 五、存量代码格式化重构提示词（可直接复用）

对已有模块或文件执行代码可读性重构时，使用以下约束：

1. **仅调整排版与可读性**：严禁改变任何业务逻辑、HTTP 路由、JSON 序列化字段名、校验注解语义、SQL 条件或异常处理行为。
2. **逐项对齐规范**：拆分同行注解与同行注释，展开单行方法与单行 `if`，补齐空格与区块空行，将通配符 `import` 转为显式导入并清理冗余全限定名和未使用导包，长 SQL 改为 Text Block。
3. **验证回归通过**：
   - 后端改动后在仓库根目录执行 `mvn test`（或 `mvn -Pisolated-build test`），确认测试全部通过。
   - 前端改动后在 `hub-web` 目录执行 `npm run format:check` 与 `npm run check`，确认格式、类型、单测与构建全部通过。
