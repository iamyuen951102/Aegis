# Aegis

**Aegis - AI-Powered Compliance Orchestration Platform**  
合规智能编排平台

---

## 📌 项目定位

个人技术实践项目，面向外呼/催收业务的多智能体合规编排平台，融合**规则引擎刚性判定**与**LLM柔性辅助**，覆盖事前闸门、事中稽查、事后质检与智能话术推荐四大场景。

> **说明：** 本项目为个人技术验证项目，未上线生产环境。合规编排架构、规则引擎、AC自动机优化、Outbox模式为本人设计实现；LLM集成基于LangChain4j官方文档。
>
> **命名说明：** 项目名已由 CompliAgent 更名为 **Aegis**（Java 包 `com.aegis`、Maven 坐标 `com.aegis:aegis-platform`）。本地仓库目录当前仍为 `CompliAgent/`，尚未重命名；文档中的 `Aegis/` 指最终目录名。

---

## 🎯 核心特性

### 1. 多智能体编排架构
- **Master Orchestrator** 统一编排3个专业Agent
- **Gate Agent**（事前闸门）：规则引擎判定，P99 < 50ms
- **Guard Agent**（事中稽查）：AC自动机 + LLM二次确认，< 500ms
- **Advisor Agent**（智能顾问）：RAG + LLM话术推荐，3层降级

### 2. 版本化规则引擎
- YAML声明式规则 + 谓词编译器（编译与执行分离）
- 规则包状态机：DRAFT → GRAY(灰度%) → ACTIVE
- 会话级规则版本固化，确保判定可复现

### 3. 决策留痕与一致性
- Transactional Outbox模式保证判定与留痕的最终一致性
- 只追加、不可变的决策账本
- 任何时候可用相同输入 + 相同规则版本复现历史判定

### 4. 性能优化
- **AC自动机**：O(n)多模式匹配，200+条禁语一次扫描
- **滑动窗口**：增量检测，避免重复扫描全量对话
- **预算控制**：LLM调用有次数限制和超时降级

### 5. JDK 21特性实践
- `record` + `sealed interface`：编译期穷举决策结果类型
- `virtual threads`：事后质检的IO密集型并发
- Spring Boot 3.5 迁移验证

---

## 🏗️ 技术架构

```
┌─────────────────────────────────────────────────────────────┐
│                        Client Layer                          │
│  (REST API / SSE / WebSocket)                                │
└───────────────────────────┬─────────────────────────────────┘
                            │
┌───────────────────────────▼─────────────────────────────────┐
│                   Application Layer                          │
│  ┌────────────────────────────────────────────────────────┐ │
│  │  Master Orchestrator (主编排器)                        │ │
│  └────────────────────────────────────────────────────────┘ │
└───────────────────────────┬─────────────────────────────────┘
                            │
        ┌───────────────────┼───────────────────┐
        │                   │                   │
┌───────▼────────┐ ┌───────▼────────┐ ┌───────▼────────┐
│  Gate Agent    │ │  Guard Agent   │ │  Advisor Agent │
│  (事前闸门)     │ │  (事中稽查)     │ │  (智能顾问)     │
└───────┬────────┘ └───────┬────────┘ └───────┬────────┘
        │                   │                   │
└───────┴───────────────────┴───────────────────┴────────┘
                            │
┌───────────────────────────▼─────────────────────────────────┐
│                   Infrastructure Layer                       │
│  - Redis (缓存/限流/会话)                                     │
│  - MySQL/H2 (决策留痕/规则包)                                │
│  - LLM Provider (OpenAI/Anthropic/本地)                     │
│  - Observability (Prometheus/Grafana/OpenTelemetry)        │
└─────────────────────────────────────────────────────────────┘
```

---

## 🛠️ 技术栈

| 层次 | 技术 | 版本 |
|------|------|------|
| 语言/框架 | Java / Spring Boot | 21 / 3.5.x |
| 数据库 | H2 / MySQL | 8.0+ |
| 缓存 | Redis / Caffeine | 7.x / 3.x |
| LLM | LangChain4j | 0.36.x |
| 可观测性 | OpenTelemetry / Prometheus / Grafana | - |

---

## 🚀 快速开始

### 环境要求

- JDK 21+（虚拟线程、`switch` 模式匹配、record 全量使用）
- Maven 3.9+（已附带 Maven Wrapper，无需本机安装）
- Redis 7.x（可选：不启动 Redis 时，限流与黑名单在**查询期**降级/返回 UNKNOWN，不影响启动）

### 本地运行

```bash
cd code

# 1. 全量验证（当前 289 个用例）
./mvnw -B clean verify

# 2. 启动（H2 file 数据库，端口 8080）
./mvnw spring-boot:run

# 3. Swagger UI
open http://localhost:8080/swagger-ui.html

# 4. 健康检查 / 指标
curl -s http://localhost:8080/api/v1/health
curl -s http://localhost:8080/actuator/prometheus | grep ^aegis_
```

### 接入 Prometheus

仓库自带抓取配置 `code/prometheus.yml`（`/actuator/prometheus`，10s 一次）：

```bash
docker run -d --name prometheus -p 9090:9090 \
  -v "$PWD/code/prometheus.yml:/etc/prometheus/prometheus.yml:ro" prom/prometheus
```

关键指标：

| 指标 | 含义 |
| --- | --- |
| `aegis_precheck_duration_seconds_bucket` | 事前闸门耗时直方图（p99 用 `histogram_quantile` 聚合） |
| `aegis_precheck_decisions_total{result}` | 判定分布 PASS/BLOCK/WARN/ALLOW_DEGRADED |
| `aegis_guard_alerts_total{rule,severity}` | 事中告警（按规则号与严重度） |
| `aegis_guard_frames_total{outcome}` | 稽查帧数，`degraded` 表示 LLM 二次确认未给出结论 |
| `aegis_audit_sessions_total{outcome}` | 质检会话数 succeeded/failed |
| `aegis_blacklist_hit_rate` | 黑名单缓存命中率（P3.5 验收项） |

> 分位用**直方图桶**而不是客户端分位：`summary` 在多实例下只能被平均，`histogram_quantile` 才能正确聚合。

---

## 📖 API文档

### 事前闸门

```bash
POST /api/v1/precheck
Content-Type: application/json

{
  "tenantId": "demo",
  "caseId": "C202507001",
  "agentId": "A001",
  "callTime": "2025-07-14T22:30:00+08:00"
}
```

### 会话管理

```bash
# 创建会话
POST /api/v1/sessions

# 注入transcript
POST /api/v1/sessions/{id}/transcript

# SSE订阅
GET /api/v1/sessions/{id}/stream
```

### 话术建议

```bash
POST /api/v1/advisor/suggest
{
  "ruleId": "RT-003",
  "scenario": "客户要求减免"
}
```

详细API文档见：[API.md](./doc/API.md)

---

## 📂 项目结构

```
Aegis/
├── code/                           # 源代码
│   ├── src/
│   │   ├── main/
│   │   │   ├── java/com/aegis/
│   │   │   │   ├── domain/        # 领域模型
│   │   │   │   │   ├── model/     # 实体和值对象
│   │   │   │   │   ├── decision/  # 决策结果
│   │   │   │   │   └── rule/      # 规则引擎
│   │   │   │   ├── agent/          # 三个 Agent + 编排
│   │   │   │   │   ├── gate/       # 事前闸门（precheck）
│   │   │   │   │   ├── guard/      # 事中稽查（帧级窗口 + 二次确认）
│   │   │   │   │   ├── audit/      # 事后质检（虚拟线程 + 异步报告）
│   │   │   │   │   └── advisor/    # 智能顾问（P2 未实现，仅骨架）
│   │   │   │   ├── infrastructure/ # 基础设施
│   │   │   │   │   ├── outbox/     # Outbox 模式（失败投递补偿）
│   │   │   │   │   ├── cache/      # 黑名单两级缓存（Caffeine + Redis）
│   │   │   │   │   ├── limiter/    # 多维频次限流（Redis Lua）
│   │   │   │   │   ├── ledger/     # 决策留痕 + 片段脱敏
│   │   │   │   │   ├── matcher/    # AC 自动机
│   │   │   │   │   ├── session/    # 会话编排 + SSE 告警流
│   │   │   │   │   ├── violation/  # 告警落库
│   │   │   │   │   ├── metrics/    # Micrometer 业务指标
│   │   │   │   │   └── llm/        # LLM 集成（接口 + 降级）
│   │   │   │   ├── rule/           # 规则执行与版本目录
│   │   │   │   ├── api/            # REST API + SSE + 统一异常
│   │   │   │   └── config/         # 跨切面配置
│   │   │   └── resources/
│   │   │       ├── rules/          # 事前/事中/质检 DRL
│   │   │       ├── META-INF/spring/ # 自动配置注册（Redis 相关 Bean）
│   │   │       └── application.yml
│   │   └── test/                   # 289 个用例（含端到端贯通）
│   ├── pom.xml
│   └── prometheus.yml              # Prometheus 抓取配置
├── doc/                            # 文档
│   ├── 实施日志.md                  # 分阶段实现记录（决策/审查/验证）
│   ├── 任务拆分.md                  # 任务清单与进度
│   └── 项目结构.md                  # 最新目录结构（以此为准）
└── README.md
```

---

## 🎓 核心设计

### 规则引擎

**编译与执行分离**：YAML规则在加载时编译成Predicate对象树，运行时零解析开销。

```yaml
- id: PC-001
  name: 禁呼时段
  when:
    field: callTime.localHour
    op: notBetween
    value: [8, 21]
  message: "当前时间不在允许外呼时段（8:00-21:00）"
  actions: [BLOCK]
```

### AC自动机

200+条禁语规则，使用Aho-Corasick算法实现O(n)多模式匹配，一次扫描完成所有匹配。

### Outbox模式

保证决策与留痕在同一事务内的最终一致性：

```
业务逻辑 + decision_event + decision_outbox → 同一事务提交
后台消费者 → 读取outbox → 发送到下游 → 标记已发送
```

### JDK 21特性

**sealed interface + record**：编译期穷举决策结果类型

```java
public sealed interface DecisionResult
    permits Pass, Block, Warn, AllowDegraded {}

public record Block(
    DecisionId decisionId,
    Instant decidedAt,
    List<RuleHit> hits
) implements DecisionResult {}
```

---

## 📊 性能指标

| 指标 | 目标 | 现状 |
|------|------|------|
| 事前闸门 P99 延迟 | < 50ms | 规则内存执行（Drools + 版本化 DRL），由 `aegis_precheck_duration_seconds` 直方图持续观测 |
| 事中稽查响应时间 | < 500ms | AC 自动机初筛 < 1ms；LLM 二次确认异步、有超时与预算上限，降级时记 `outcome="degraded"` |
| 频次限流 | P99 < 5ms | Redis Lua 单次往返（`INCR` + `EXPIRE` 原子），Redis 故障时 fail-open 并标记 `degraded` |
| 黑名单查询 | P99 < 2ms | L1 Caffeine 命中为进程内查表；L2 为单次 Lua（三态） |
| 单机并发会话 | > 100 | 会话级帧内串行（含 ≤3s LLM 调用），虚拟线程承载；上限 `aegis.session.max-sessions` |

> 未做压测（无生产环境），上表是**设计目标 + 已实现的观测口径**，不是实测值。

---

## 🔄 开发计划

- [x] Day 1: 项目脚手架 + 领域模型
- [x] Day 2: 规则引擎 + 谓词编译器（DRL + 版本灰度 + 契约测试）
- [x] Day 3: 事前闸门 + 决策留痕（Outbox）+ 频次限流 + 黑名单缓存
- [x] Day 4: AC自动机 + 滑动窗口（UTF-16 偏移、失败指针、热词）
- [x] Day 5: Guard Agent + SSE 推送 + 告警落库
- [x] Day 7: 事后质检 + 虚拟线程（异步任务 + 报告）
- [x] Day 8: Prometheus 指标（Grafana 面板未做，属演示层）
- [x] Day 9: 文档 + 端到端集成测试
- [ ] Day 6: Advisor Agent（P2 可选，RAG + LLM 话术推荐）
- [ ] Day 10: 简历更新 + 投递

---

## 📝 技术博客

- [ ] 《Aegis：基于多智能体编排的外呼合规防护平台》（待发布）

---

## 🤝 贡献

个人学习项目，暂不接受PR。

---

## 📄 许可证

MIT License

---

## 👨‍💻 作者

刘中源 - 7年Java后端开发经验  
Email: chuenyuenlau@163.com  
GitHub: [yourusername](https://github.com/yourusername)

---

## ⚠️ 免责声明

本项目为个人技术学习项目，仅供学习交流使用。涉及的业务场景、合规要求均为示例，不构成任何法律或合规建议。如需用于生产环境，请咨询专业法律和合规团队。
