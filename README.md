# data-evaluation-hub（数据·评测中心）

> 面向全组织多项目通用的 **Java 21 企业级数据工程与自动化评测底座**，践行“**跨项目通用、插件化扩展、数据驱动评测、评测反哺数据**”核心理念。

---

## 仓库目录结构

```text
data-evaluation-hub/
├── AGENTS.md                       # 工程协作规范、架构红线与编码约定
├── .agents/skills/                 # 项目专属 Agent Skills（脚手架/适配器/算子/评测/门禁）
├── docs/                           # 建设规划方案与接口契约文档
│   ├── 数据评测中心综合建设规划方案.md
│   └── api/                        # OpenAPI 规范与外部集成契约文档
├── docker/                         # 本地开发中间件编排（PostgreSQL/ClickHouse/MinIO/Redis/Kafka）
├── deploy/                         # 生产环境部署清单（K8s/Helm）与可观测性面板配置
├── hub-core/                       # 核心领域契约与 SPI 接口定义（零重框架依赖）
├── hub-control-plane/              # Spring Boot 3 控制面（项目空间/RBAC/版本血缘/调度编排）
├── hub-pipeline/                   # 数据加工、去重、PII 脱敏与合成数据算子引擎
├── hub-eval-engine/                # 多维度自动化评测引擎、裁判消偏与质量门禁判定
├── hub-sdk/                        # 业务项目接入 Java SDK（Maven Starter）与 CLI 工具
└── hub-web/                        # 前端可视化控制台（React 19 + TypeScript）
```

## 前端启动

要求 Node.js >= 22.12。从仓库根目录进入 `hub-web` 后执行：

```powershell
cd hub-web
npm ci
Copy-Item .env.example .env.local
npm run dev
```

访问 `http://127.0.0.1:5173`。前端命令与依赖统一维护在 `hub-web/package.json`，仓库根目录不提供 npm 命令入口。在 `hub-web` 中运行 `npm run check` 可完成类型检查、接口契约检查、测试与生产构建。

后端当前仍为目录骨架，未启动真实控制面时前端会显示连接失败。详细连接配置见 [hub-web/README.md](./hub-web/README.md)。

## 核心文档与扩展指南

- **综合建设方案**：[docs/数据评测中心综合建设规划方案.md](./docs/%E6%95%B0%E6%8D%AE%E8%AF%84%E6%B5%8B%E4%B8%AD%E5%BF%83%E7%BB%BC%E5%90%88%E5%BB%BA%E8%AE%BE%E8%A7%84%E5%88%92%E6%96%B9%E6%A1%88.md)
- **功能点拆分与开发指南**：[docs/功能点拆分与开发文档.md](./docs/%E5%8A%9F%E8%83%BD%E7%82%B9%E6%8B%86%E5%88%86%E4%B8%8E%E5%BC%80%E5%8F%91%E6%96%87%E6%A1%A3.md)
- **工程协作规范**：[AGENTS.md](./AGENTS.md)
- **前端启动与验证**：[hub-web/README.md](./hub-web/README.md) — React 19 控制台，直接请求真实 API
- **前端先行接口契约**：[docs/api/README.md](./docs/api/README.md) — 项目分析、OpenAPI 与后端实现约束
- **项目专属 Skills**：
  - [init-java-hub-scaffold](./.agents/skills/init-java-hub-scaffold/SKILL.md) — 初始化 Java 21 多模块 Maven 骨架与本地环境
  - [create-sut-adapter](./.agents/skills/create-sut-adapter/SKILL.md) — 新增被测对象 `SutAdapter` SPI 适配器
  - [develop-data-operator](./.agents/skills/develop-data-operator/SKILL.md) — 开发数据清洗、脱敏与合成算子
  - [create-evaluator-plugin](./.agents/skills/create-evaluator-plugin/SKILL.md) — 新增评测指标与 LLM-as-a-Judge 插件
  - [configure-quality-gate](./.agents/skills/configure-quality-gate/SKILL.md) — 设计与集成 CI/CD 质量门禁
