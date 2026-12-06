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
- **AC自动机**：O(n) 多模式热词匹配（热词表可配置），一次扫描完成全部命中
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

> 生产开启认证后，抓取端用 `Authorization: Bearer` 携带管理密钥
> （`prometheus.yml` 中的 `credentials_file` 示例），否则 `/actuator/prometheus` 会 401。

关键指标：

| 指标 | 含义 |
| --- | --- |
| `aegis_precheck_duration_seconds_bucket` | 事前闸门耗时直方图（p99 用 `histogram_quantile` 聚合） |
| `aegis_precheck_decisions_total{result}` | 判定分布 PASS/BLOCK/WARN/ALLOW_DEGRADED |
| `aegis_guard_alerts_total{rule,severity}` | 事中告警（按规则号与严重度） |
| `aegis_guard_frames_total{outcome}` | 稽查帧数，`degraded` 表示 LLM 二次确认未给出结论 |
| `aegis_audit_sessions_total{outcome}` | 质检会话数 succeeded/failed |
| `aegis_blacklist_hit_rate` | 黑名单缓存命中率（P3.5 验收项；**需 Redis 可用**，否则缓存 Bean 不装配、该指标不出现） |

> 分位用**直方图桶**而不是客户端分位：`summary` 在多实例下只能被平均，`histogram_quantile` 才能正确聚合。
>
> **黑名单与频次限流均已接入事前闸门**，均按 fail-closed 处理：
> - 黑名单：多维度主体（`case:<caseId>` / `name:<姓名>` / `phone:<号码>`，任一命中即拦），
>   `BLOCKED` 与 `UNKNOWN` 都拦（规则 PC-003/PC-004）；
> - 频次：案件 / 号码 / 坐席三档维度，每档「每日 N 次 + 每 M 小时 K 次」，超限即 `BLOCK`（PC-005），
>   不依赖调用方自报的 `todayCallCount`；同号码另有最小呼叫间隔（`SET NX EX` 占位，默认 120 分钟）；
>   存储故障时默认也拦（`aegis.limiter.precheck.fail-closed-on-error=true`）。
>
> 唯一例外：对应 Bean 不存在（未部署 Redis 能力）时按"能力未启用"处理 —— 没部署不等于查不到。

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
  "localHour": 22,
  "todayCallCount": 0
}

# 响应（节选）
{
  "decision": "BLOCK",              # PASS / BLOCK / WARN / ALLOW_DEGRADED
  "decisionId": "01J...",           # 留痕 ID，可追溯
  "ruleVersion": "2.3.0",           # 判定所用规则版本（会话会固化该版本）
  "hits": [ { "ruleId": "PC-001", "severity": "HIGH", "message": "...", "actions": ["BLOCK"] } ]
}
```


### 配置管理（实时生效）

```bash
# 黑名单：按维度增删查（case:/name:/phone: 前缀），写入后立即影响事前判定
POST   /api/v1/admin/blacklist/{tenantId}   { "subjects": ["phone:13800000000"], "operator": "法务-张三" }
DELETE /api/v1/admin/blacklist/{tenantId}   { "subjects": ["phone:13800000000"], "operator": "法务-张三" }
GET    /api/v1/admin/blacklist/{tenantId}

# 频次阈值：读取 / 热更新（案件/号码/坐席三档，日 + 窗口 + 号码冷却）
GET /api/v1/admin/limits
PUT /api/v1/admin/limits
{ "caseDaily": 3, "caseWindowHours": 3, "caseWindowLimit": 2,
  "phoneDaily": 2, "phoneWindowHours": 3, "phoneWindowLimit": 1, "phoneMinIntervalMinutes": 120,
  "agentDaily": 60, "agentWindowHours": 1, "agentWindowLimit": 12,
  "zone": "Asia/Shanghai", "failClosedOnError": true }
```

> **鉴权与租户边界**：
> - 默认本地/演示/测试 `aegis.security.mode=off`（零配置可跑）；生产 profile **默认 `api-key`**（未配置密钥时 fail-closed）。
> - 开启后除健康探针外的接口都要求 `X-Aegis-Api-Key`；管理端与 Actuator 额外要求 `ADMIN` 角色。
> - 凭证自带租户范围，请求体/路径里的 `tenantId` 必须落在范围内，否则 403（不接受客户端声明作为授权依据）。
> - `operator`（黑名单请求体 / 阈值 `X-Operator` 头）只作留痕辅助，**不是可信身份**；审计以服务端认证的调用方名称为准。
> - 无 Redis 时黑名单接口返回 503，而不是假装保存成功。
>
> **持久化**：阈值落在 `precheck_limits_config`（启动时库优先于 yml，**事务提交后**立即生效且跨重启保留）；
> 名单变更追加到 `blacklist_change_log`，可用于事后复盘。

### 会话管理

```bash
# 创建会话（ruleVersion 省略时按灰度策略选版本）
POST /api/v1/sessions
{ "tenantId": "demo", "caseId": "C202507001", "agentId": "A001" }
# -> { "sessionId": "S01J...", "ruleVersion": "2.3.0" }

# 注入转写帧（同步返回本帧告警）
POST /api/v1/sessions/{sessionId}/transcript
{ "text": "我警告你今天必须还钱" }
# -> { "alerts": [ { "violationId": "01J...", "ruleId": "RT-001", "severity": "HIGH",
#                    "message": "...", "actions": ["ALERT"], "speaker": "AGENT", "windowSeq": 1 } ],
#      "hitRuleIds": ["RT-001"], "confirmation": "..." }

# SSE 订阅（需在注入帧之前订阅；不重放历史）
GET /api/v1/sessions/{sessionId}/stream

# 结束会话
POST /api/v1/sessions/{sessionId}/end   { "reason": "COMPLETED" }
```

> **会话元数据持久化**：create/end 与活动时间（节流 5 秒）写 `call_session`；
> 实例崩溃留下的陈旧 ACTIVE 由定时任务回收为 ABORTED。
> 窗口/SSE 仍是实例内状态：多实例部署需要 **sticky routing**，请求落到非宿主实例时返回 **410**
> （会话在别的实例上），未知会话仍是 404。
>
> 告警载荷**刻意不含通话原文**（前端日志/代理日志会留存），原文仅以脱敏片段落库。
> `violationId` 可通过 `GET /api/v1/violations/{id}` 查询（脱敏、租户边界、访问留痕），
> 列表接口见下文"违规/审计查询"。
> 话术建议（Advisor Agent）为 P2 可选能力，当前未实现，因此**没有** `/api/v1/advisor/*` 接口。

### 事后质检与受控回放

```bash
# 业务质检：异步 202 + jobId；ruleVersion 只能省略或复述服务端当前版本
POST /api/v1/audit
{ "tenantId": "demo", "ruleVersion": "2.3.0",
  "sessions": [ { "sessionId": "S01J...", "durationSeconds": 60, "status": "COMPLETED" } ] }

GET /api/v1/audit/{jobId}          # 本实例优先读内存，否则读 audit_job（重启/多实例可查）

# 受控回放（ADMIN）：指定任意**已注册**版本，用于对比/复现
POST /api/v1/admin/audit/replay
{ "tenantId": "demo", "ruleVersion": "2.3.0", "sessions": [ ... ] }

# 释放同号码冷却占位（呼叫未真正发起时）
DELETE /api/v1/cooldown/{tenantId}?phone=13800000000
```

> 质检报告落 `audit_job`（状态/计数/结果 JSON/错误/租户），执行仍在本实例虚拟线程；
> 多实例保证**查询一致**，不保证任务迁移。执行器丢失（租约过期）时任务会被标记
> `FAILED`（"executor lost; resubmit"），而不是永久 `RUNNING`；原始转写不落库，故不自动重放。
> prod 首次启动由 Flyway 建表（见实施日志）。

### 违规/审计查询

```bash
GET /api/v1/violations/{violationId}   # 单条（按记录所属租户校验；跨租户 403）
GET /api/v1/violations?tenantId=demo&caseId=C1&from=2026-12-01T00:00:00Z&page=0&size=20
# -> { "items": [...脱敏字段...], "total": 12, "page": 0, "size": 20 }
```

> 时间倒序分页，`size<=100`；`snippet` 落库前已脱敏（8+…+8），响应不含通话原文。
> 所有查询要求认证并按凭证租户范围校验，访问行为记录到应用日志（审计闭环，M-08）。

---

## 📂 项目结构

```text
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
│   └── 任务拆分.md                  # 任务清单与进度                  # 最新目录结构（注：文件在仓库根目录）
├── 项目结构.md                      # 最新目录结构（以此为准）
└── README.md
```

---

## 🎓 核心设计

### 规则引擎

三个阶段的规则都是 **Drools DRL**（`precheck.drl` / `guard.drl` / `quality.drl`），
由 `RuleBaseCatalog` 按版本号加载成独立 `KieBase`：

- 版本固定为 `aegis.rule-engine.version`，灰度比例 `gray-percent` 控制新版本流量占比；
- 会话创建即固化版本，事中与事后复用同一版本（端到端测试覆盖）；
- 未知版本在提交期 fail-fast（HTTP 422），避免"整批会话失败"被误判成数据质量问题；
- 规则语义由 `QualityRuleContractTest` / `PrecheckRuleContractTest` 用边界用例钉死
  （如质检时长恰好 30 秒不触发 QA-003）。

#### 规则元数据与严重度口径（K-1 / K-2）

每条规则必须在 DRL 里声明四项审计元数据，**加载期强校验**，缺一项即启动失败：

| 注解 | 含义 | 校验 |
| --- | --- | --- |
| `@ruleId` | 规则号（全局唯一） | 非空 + 不重复 |
| `@legalBasis` | 法规/制度依据（即 basis） | **必填**，空值拒绝加载 |
| `@severity` | 严重度 | 必须是已知枚举值 |
| `@actions` | 处置动作 | 非空、枚举合法 |

严重度决定默认处置（误拦/漏拦取舍，见 `doc/决策清单.md` K-2）：

| 严重度 | 默认处置 | 含义 |
| --- | --- | --- |
| `HIGH` / `BLOCK` | 阻断 | 高危规则，边界 case 宁可误拦 |
| `MEDIUM` | 告警 + 待复核 | 提示坐席/转人工 |
| `LOW` | 仅留痕 | 审计记录，不打断通话 |

> `@legalBasis` 必填的理由：没有依据的规则解释不了"为什么拦这句"，也无法在申诉/复核时自证。
> 现有规则的 `@legalBasis` 为**类别级表述**（如"催收行为禁止性规定"），接入真实业务前需法务对齐到具体条款号。

#### 规则内容哈希与可复现（E-3）

规则版本号是人写的字符串，同号内容被热改后版本号不变，判定口径却已经变了。
因此加载时对全部 DRL 按路径排序折叠计算 **SHA-256**，并随判定一起留痕
（`call_session.rule_content_hash` / `decision_event.rule_content_hash`）：

- 同版本号重复注册且哈希不同 -> `RuleContentChangedException`，启动/热更新失败（**版本不可变**）；
- 复现时用 `RuleBaseCatalog#checkReproducible(version, recordedHash)` 三态判定：
  `MATCH` 可复现 / `MISMATCH` 规则包已变更（明确报"无法复现"）/ `UNKNOWN` 缺信息。

示例（事前闸门禁呼时段）：

```java
rule "PC-001 禁呼时段"
when
    $f : PrecheckFact(localHour < 8 || localHour > 21)
then
    insert(new RuleHit("PC-001", Severity.HIGH, "当前时间不在允许外呼时段（8:00-21:00）", ...));
end
```

### AC自动机

禁语热词表可配置（`aegis.agent.guard.hotwords`，当前示例 6 条），使用 Aho-Corasick
实现 O(n) 多模式匹配：一次扫描完成全部匹配，UTF-16 偏移可直接用于前端高亮。
命中热词只是"可疑"，最终告警仍由 DRL 规则判定。

### Outbox模式

保证决策与留痕在同一事务内的最终一致性：

```text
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
| --- | --- | --- |
| 事前闸门 P99 延迟 | < 50ms | 规则内存执行（Drools + 版本化 DRL），由 `aegis_precheck_duration_seconds` 直方图持续观测 |
| 事中稽查响应时间 | < 500ms | AC 自动机初筛 < 1ms；LLM 二次确认异步、有超时与预算上限，降级时记 `outcome="degraded"` |
| 频次限流 | P99 < 5ms | Redis Lua 单次往返（`INCR` + `EXPIRE` 原子）；存储故障时按 `aegis.limiter.precheck.fail-closed-on-error` 决定（**默认拦截**并标记 `degraded`） |
| 黑名单查询 | P99 < 2ms | L1 Caffeine 命中为进程内查表；L2 为单次 Lua（三态） |
| 单机并发会话 | > 100 | 会话级帧内串行（含 ≤3s LLM 调用），虚拟线程承载；上限 `aegis.session.max-sessions` |

> 未做压测（无生产环境），上表是**设计目标 + 已实现的观测口径**，不是实测值。

---

## 🔐 安全与生产化

本地/演示默认配置追求"零依赖可跑"（H2 文件库、`ddl-auto=update`、DEBUG 日志）。
**不要把默认 profile 直接暴露到不可信网络**；生产请显式启用 `prod`：

```bash
export AEGIS_DB_URL='jdbc:mysql://db:3306/aegis?useSSL=false&serverTimezone=UTC'
export AEGIS_DB_USER=aegis AEGIS_DB_PASSWORD='***'
export AEGIS_ADMIN_API_KEY='***' AEGIS_AGENT_API_KEY='***' AEGIS_AGENT_TENANT=demo
java -jar aegis-platform.jar --spring.profiles.active=prod
```

| 能力 | 本地/演示默认 | prod profile |
| --- | --- | --- |
| 数据库 | H2 文件库 | 外部 MySQL（`AEGIS_DB_*`） |
| Schema | Flyway 迁移 + `validate`（本地旧库自动 baseline） | Flyway `db/migration/mysql` + `validate` |
| SQL/日志 | `show-sql=true`、`com.aegis=DEBUG` | 关闭 SQL、INFO |
| 认证 | `aegis.security.mode=off` | `api-key`（`X-Aegis-Api-Key`） |
| 管理端/Actuator | 无鉴权（仅本地） | 要求 `ADMIN` 角色，独立管理端口 |
| 健康 | `/api/v1/health` 读 Actuator 聚合状态 | 同上 + readiness/liveness，明细不公开 |
| Swagger | 开启 | 关闭 |

会话资源有界：`aegis.session.max-sessions`、`max-sessions-per-tenant`、`idle-ttl-seconds`
（超限 503/429，空闲由定时任务回收）。Outbox 采用"原子领取 + 租约"，
实例崩溃后由下一轮回收重投；下游仍需按 `decisionId` 幂等。

> **仍未完成（不粉饰）**：完整 IAM（OIDC/细粒度角色）；质检执行不跨实例迁移
>（租约过期会明确标记 FAILED，需重新提交）；多实例真实并发/故障注入/压测/渗透测试均**未执行**。
> 详见 `doc/项目整体审查与改进建议.md` 的"整改状态"与"返工完成记录"；
> 需要拍板的事项见 `doc/决策清单.md`（含决策记录表）。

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
