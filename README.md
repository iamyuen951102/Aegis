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

- JDK 21+
- Maven 3.9+
- Redis 7.x（可选，开发环境可用内存模式）

### 本地运行

```bash
# 1. 克隆项目
git clone https://github.com/yourusername/aegis-platform.git
cd aegis-platform

# 2. 编译（已附带 Maven Wrapper，无需本机安装 Maven）
./mvnw clean package -DskipTests

# 3. 启动（使用H2 file数据库）
./mvnw spring-boot:run

# 4. 访问Swagger
http://localhost:8080/swagger-ui.html

# 5. 访问监控指标
http://localhost:8080/actuator/prometheus
```

### Docker运行（开发中）

```bash
docker-compose up -d
```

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
│   │   │   │   ├── agent/         # Agent实现
│   │   │   │   │   ├── gate/      # 事前闸门
│   │   │   │   │   ├── guard/     # 事中稽查
│   │   │   │   │   └── advisor/   # 智能顾问
│   │   │   │   ├── infrastructure/ # 基础设施
│   │   │   │   │   ├── outbox/    # Outbox模式
│   │   │   │   │   ├── cache/     # 缓存
│   │   │   │   │   └── llm/       # LLM集成
│   │   │   │   └── api/           # REST API
│   │   │   └── resources/
│   │   │       ├── rules/         # YAML规则文件
│   │   │       └── application.yml
│   │   └── test/
│   └── pom.xml
├── doc/                           # 文档
│   ├── Aegis_技术方案v1.0.md
│   ├── API.md
│   ├── DESIGN.md
│   └── 参考_*.md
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

## 📊 性能指标（开发中）

| 指标 | 目标 | 当前 |
|------|------|------|
| 事前闸门 P99延迟 | < 50ms | 待测试 |
| 事中稽查响应时间 | < 500ms | 待测试 |
| 单机并发会话数 | > 100 | 待测试 |

---

## 🔄 开发计划

- [x] Day 1: 项目脚手架 + 领域模型
- [ ] Day 2: 规则引擎 + 谓词编译器
- [ ] Day 3: 事前闸门 + 决策留痕
- [ ] Day 4: AC自动机 + 滑动窗口
- [ ] Day 5: Guard Agent + SSE推送
- [ ] Day 6: Advisor Agent（可选）
- [ ] Day 7: 事后质检 + 虚拟线程
- [ ] Day 8: Prometheus + Grafana
- [ ] Day 9: 文档 + 测试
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
