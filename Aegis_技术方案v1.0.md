# Aegis 技术方案 v1.0

> **Aegis - AI-Powered Compliance Orchestration Platform**  
> 合规智能编排平台 | 个人技术实践项目

---

## 📋 目录

- [0. 项目定位](#0-项目定位)
- [1. 核心设计理念](#1-核心设计理念)
- [2. 系统架构](#2-系统架构)
- [3. 领域模型](#3-领域模型)
- [4. 核心模块设计](#4-核心模块设计)
- [5. 技术选型](#5-技术选型)
- [6. 实施计划](#6-实施计划)
- [7. 面试准备](#7-面试准备)

---

## 0. 项目定位

### 一句话描述

面向外呼/催收业务的**多智能体合规编排平台**，融合**规则引擎刚性判定**与**LLM柔性辅助**，覆盖事前闸门、事中稽查、事后质检与智能话术推荐四大场景。

### 核心价值主张

```
┌─────────────────────────────────────────────────────────┐
│  合规不是"阻止业务"，而是"让业务可持续"                    │
├─────────────────────────────────────────────────────────┤
│                                                           │
│  传统方案：规则写死 → 人工巡检 → 发现违规 → 罚单         │
│            ↓                                              │
│         滞后、被动、成本高                                │
│                                                           │
│  Aegis：实时防护 + 智能辅助 + 全程留痕             │
│            ↓                                              │
│         事前拦截、事中纠正、事后改进                       │
└─────────────────────────────────────────────────────────┘
```

### 与市面方案的差异

| 维度 | 传统规则引擎 | 纯LLM方案 | Aegis |
|------|-------------|-----------|-------------|
| **判定能力** | 确定性强，但硬编码维护成本高 | 灵活但不可控 | **规则刚性判定 + LLM柔性理解** |
| **实时性** | 高（ms级） | 低（秒级） | **分层响应：闸门<50ms，稽查<500ms** |
| **可解释性** | 完全可解释 | 黑盒 | **规则可审计 + LLM推理可追溯** |
| **适应性** | 差，改规则需发版 | 强 | **规则版本化热更新 + LLM持续学习** |
| **成本** | 低 | 高 | **LLM按需触发，成本可控** |

### 明确不做（避免过度设计）

- ❌ 真实ASR对接（使用模拟文本流 + 可替换Adapter）
- ❌ 自研DSL语法解析器（YAML声明式 + 通用谓词引擎）
- ❌ 微服务拆分（单体 + 模块化，降低运维成本）
- ❌ Kafka/Flink（内存队列 + Outbox模式）
- ❌ 复杂前端（Swagger + 单页SSE演示）

---

## 1. 核心设计理念

### 1.1 多智能体编排（Multi-Agent Orchestration）

```
                    ┌──────────────────────┐
                    │   Master Orchestrator │
                    │   (主编排器)           │
                    └──────────┬───────────┘
                               │
              ┌────────────────┼────────────────┐
              │                │                │
        ┌─────▼──────┐  ┌─────▼──────┐  ┌────▼──────┐
        │ Gate Agent  │  │ Guard Agent│  │ Advisor   │
        │ (闸门智能体) │  │ (稽查智能体)│  │ Agent     │
        │             │  │            │  │ (顾问智能体)│
        └─────────────┘  └────────────┘  └───────────┘
              │                │                │
        规则引擎判定      AC自动机+LLM      RAG+LLM生成
        决策：PASS/BLOCK  决策：ALERT/转人工  决策：推荐话术
```

**设计原则：**

1. **职责分离**：每个Agent只负责一个场景，降低复杂度
2. **可降级**：任一Agent故障不影响其他Agent
3. **可编排**：Master Orchestrator根据场景动态路由
4. **可观测**：每个Agent的决策都有trace_id关联

### 1.2 规则引擎 + LLM 的分层协作

```
┌─────────────────────────────────────────────────────────┐
│                      决策分层                             │
├─────────────────────────────────────────────────────────┤
│                                                           │
│  L1 - 确定性规则层（规则引擎）                            │
│       ↓                                                  │
│       时间窗口、频次、黑名单、禁语硬匹配                   │
│       特点：P99 < 50ms，100%可解释                       │
│                                                           │
│  L2 - 语义理解层（AC自动机 + LLM二次确认）               │
│       ↓                                                  │
│       禁语候选 → contextDeny排除 → LLM语义判定            │
│       特点：召回率高，准确率依赖LLM，有超时降级           │
│                                                           │
│  L3 - 生成辅助层（RAG + LLM）                            │
│       ↓                                                  │
│       话术推荐、异议应对建议                              │
│       特点：非判定类任务，失败不影响主链路                │
│                                                           │
└─────────────────────────────────────────────────────────┘
```

**协作策略：**

- **L1必达**：规则引擎判定为BLOCK时，直接拦截，不走L2/L3
- **L2可选**：AC自动机命中后，可选是否LLM二次确认（根据预算）
- **L3降级**：超时3s自动降级返回预设话术

### 1.3 决策留痕与可复现

```
每一次判定都生成不可变的 DecisionEvent：

┌──────────────────────────────────────────────────────────┐
│ decision_id: 01JB7X2K9Q4M8N3P5R7T9V1W                     │
│ tenant_id: demo                                           │
│ rule_package_id: 123                                      │
│ rule_version: 2.3.0                                       │
│ rule_id: PC-001                                           │
│ stage: PRECHECK                                           │
│ result: BLOCK                                             │
│ input_snapshot: { "callTime": "2025-07-14T22:30:00" }   │
│ occurred_at: 2025-07-14T22:30:00.123Z                    │
└──────────────────────────────────────────────────────────┘

特性：
1. 只追加，不可UPDATE/DELETE
2. 记录规则版本 + 输入快照（脱敏）
3. 任何时候可以用相同输入 + 相同规则版本复现判定
4. 监管审计的基础
```

---

## 2. 系统架构

### 2.1 总体架构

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
│  │  - 场景路由                                            │ │
│  │  - Agent调度                                           │ │
│  │  - 决策聚合                                            │ │
│  └────────────────────────────────────────────────────────┘ │
└───────────────────────────┬─────────────────────────────────┘
                            │
        ┌───────────────────┼───────────────────┐
        │                   │                   │
┌───────▼────────┐ ┌───────▼────────┐ ┌───────▼────────┐
│  Gate Agent    │ │  Guard Agent   │ │  Advisor Agent │
│  (事前闸门)     │ │  (事中稽查)     │ │  (智能顾问)     │
│                │ │                │ │                │
│ - 规则引擎      │ │ - AC自动机      │ │ - RAG检索       │
│ - 频次限流      │ │ - 滑动窗口      │ │ - LLM生成       │
│ - 名单缓存      │ │ - LLM二次确认   │ │ - 话术推荐      │
└───────┬────────┘ └───────┬────────┘ └───────┬────────┘
        │                   │                   │
└───────┴───────────────────┴───────────────────┴────────┘
                            │
┌───────────────────────────▼─────────────────────────────────┐
│                     Domain Layer                             │
│  - Rule Engine (规则引擎)                                    │
│  - Decision Ledger (决策账本)                                │
│  - Knowledge Base (知识库)                                   │
└───────────────────────────┬─────────────────────────────────┘
                            │
┌───────────────────────────▼─────────────────────────────────┐
│                   Infrastructure Layer                       │
│  - Redis (缓存/限流/会话)                                     │
│  - MySQL/H2 (决策留痕/规则包)                                │
│  - LLM Provider (OpenAI/Anthropic/本地)                     │
│  - Vector Store (Chroma/内存)                               │
│  - Observability (Prometheus/Grafana/OpenTelemetry)        │
└─────────────────────────────────────────────────────────────┘
```

### 2.2 数据流

#### 事前闸门（Gate Agent）

```
请求 → Master Orchestrator
    → Gate Agent.precheck()
    → 规则包选择（tenant + 灰度）
    → 名单缓存查询（Caffeine，5min TTL）
    → 频次计数（Redis INCR + 日过期）
    → 规则谓词求值（纯内存）
    → 决策汇总
    → Decision Ledger写入（Outbox模式）
    → 返回 PASS/BLOCK
```

#### 事中稽查（Guard Agent）

```
Transcript帧 → Master Orchestrator
    → Guard Agent.inspect()
    → 有界队列（1024容量，满则采样）
    → 滑动窗口合并（最近200字 + 2句）
    → AC自动机多模式匹配
    → 命中候选 → contextDeny语境排除
    → LLM语义二次确认（可选，有预算控制）
    → 分级处置（HIGH→强转，MEDIUM→提醒，LOW→留痕）
    → SSE推送告警
    → Decision Ledger写入
```

#### 智能顾问（Advisor Agent）

```
话术请求 → Master Orchestrator
    → Advisor Agent.suggest()
    → 规则召回（优先，零延迟）
    → 向量检索（次选，<100ms）
    → LLM生成（兜底，3s超时）
    → 降级策略：返回"请参考合规手册第X章"
    → 返回话术
```

---

## 3. 领域模型

### 3.1 核心实体（使用 JDK 21 record）

```java
package com.aegis.domain.model;

// 值对象
public record TenantId(String value) {
    public TenantId {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("TenantId cannot be blank");
        }
    }
}

public record CaseId(String value) {}
public record AgentId(String value) {}
public record SessionId(String value) {}
public record DecisionId(String value) {}

// 聚合根
public record CallSession(
    SessionId sessionId,
    TenantId tenantId,
    CaseId caseId,
    AgentId agentId,
    long rulePackageId,      // 会话创建时固化
    String ruleVersion,      // 会话创建时固化
    Instant startedAt,
    Instant endedAt,
    SessionStatus status
) {}

public enum SessionStatus {
    ACTIVE, COMPLETED, ABORTED
}

public record DebtCase(
    CaseId caseId,
    TenantId tenantId,
    String debtorId,
    int overdueDays,
    BigDecimal outstandingAmount,
    CaseStatus status
) {}

public enum CaseStatus {
    ASSIGNED, IN_PROGRESS, COMPLETED, ESCALATED
}
```

### 3.2 决策结果（sealed interface，编译期穷举）

```java
package com.aegis.domain.decision;

/**
 * 决策结果：sealed interface 确保编译期穷举
 * 这是 JDK 21 的正确用法，而不是用 JDK 21 编译 JDK 8 的代码
 */
public sealed interface DecisionResult
    permits Pass, Block, Warn, AllowDegraded {
    
    DecisionId decisionId();
    Instant decidedAt();
}

public record Pass(
    DecisionId decisionId,
    Instant decidedAt
) implements DecisionResult {}

public record Block(
    DecisionId decisionId,
    Instant decidedAt,
    List<RuleHit> hits
) implements DecisionResult {}

public record Warn(
    DecisionId decisionId,
    Instant decidedAt,
    List<RuleHit> hits
) implements DecisionResult {}

public record AllowDegraded(
    DecisionId decisionId,
    Instant decidedAt,
    String reason
) implements DecisionResult {}

public record RuleHit(
    String ruleId,
    Severity severity,
    String message,
    String legalBasis,
    List<Action> actions,
    String snippet       // 命中片段（用于审计回溯）
) {}

public enum Severity { LOW, MEDIUM, HIGH, BLOCK }

public enum Action {
    BLOCK,              // 阻止（事前）
    ALERT,              // 告警（事中）
    FORCE_HANDOFF,      // 强制转人工（事中）
    AUDIT_ONLY,         // 仅记录（事后）
    SUGGEST_SCRIPT      // 推送话术（辅助）
}
```

### 3.3 规则引擎模型

```java
package com.aegis.domain.rule;

public record RulePackage(
    Long id,
    TenantId tenantId,
    String packageKey,
    String version,
    PackageStatus status,
    int grayPercent,        // 灰度百分比 0-100
    String contentHash,     // SHA-256，用于防篡改
    RuleSet ruleSet,        // 编译后的规则集
    Instant publishedAt,
    Instant archivedAt
) {}

public enum PackageStatus {
    DRAFT,      // 草稿
    GRAY,       // 灰度
    ACTIVE,     // 全量生效
    ARCHIVED    // 已归档
}

public record RuleSet(
    List<Rule> rules
) {
    // 编译时构建索引
    private final Map<String, Rule> ruleIndex = 
        rules.stream().collect(Collectors.toMap(Rule::id, r -> r));
}

public record Rule(
    String id,
    String name,
    Category category,
    Severity severity,
    Predicate<EvalContext> predicate,  // 编译后的谓词
    String message,
    String legalBasis,
    List<Action> actions,
    String suggestScript              // 可选，用于 SUGGEST_SCRIPT
) {}

public enum Category {
    TIME_WINDOW,        // 时间窗口
    FREQUENCY,          // 频次
    BLACKLIST,          // 黑名单
    PROHIBITED_PHRASE,  // 禁语
    PROCESS             // 流程规范
}
```

---

## 4. 核心模块设计

### 4.1 规则引擎（Rule Engine）

#### 4.1.1 YAML 规则定义

```yaml
package:
  key: collection-compliance
  version: 2.3.0
  tenant: demo
  description: 催收外呼合规规则包 v2.3.0

rules:
  # ========== 事前闸门规则 ==========
  - id: PC-001
    name: 禁呼时段
    category: TIME_WINDOW
    severity: BLOCK
    when:
      field: callTime.localHour
      op: notBetween
      value: [8, 21]
    message: "当前时间不在允许外呼时段（8:00-21:00）"
    legalBasis: "互联网金融逾期债务催收自律公约 第7条"
    actions: [BLOCK]

  - id: PC-002
    name: 单日频次超限
    category: FREQUENCY
    severity: BLOCK
    when:
      field: todayCallCount
      op: gte
      value: 3
    message: "该债务人今日外呼已达 3 次上限"
    legalBasis: "银保监会催收指引"
    actions: [BLOCK]

  - id: PC-003
    name: 禁呼名单
    category: BLACKLIST
    severity: BLOCK
    when:
      field: inBlacklist
      op: eq
      value: true
    message: "该号码在禁呼名单中（投诉/失联/特殊群体）"
    actions: [BLOCK]

  # ========== 事中稽查规则 ==========
  - id: RT-001
    name: 威胁性表述
    category: PROHIBITED_PHRASE
    severity: HIGH
    when:
      field: window.text
      op: containsAny
      value: ["上门", "抓你", "爆通讯录", "找你家人", "让你坐牢", "起诉你"]
    contextDeny:            # 语境排除，降低误报
      - "客户方陈述"
      - "复述客户原话"
      - "客户说"
    message: "检测到威胁性表述，已强制转人工"
    legalBasis: "催收行为禁止性规定"
    actions: [ALERT, FORCE_HANDOFF]

  - id: RT-002
    name: 冒充公检法
    category: PROHIBITED_PHRASE
    severity: HIGH
    when:
      all:
        - field: window.text
          op: containsAny
          value: ["公安", "法院", "检察院", "警察"]
        - field: window.text
          op: containsAny
          value: ["我是", "我们是", "这里是"]
    message: "疑似冒充公检法，已强制转人工"
    legalBasis: "刑法第279条 冒充国家机关工作人员罪"
    actions: [ALERT, FORCE_HANDOFF]

  - id: RT-003
    name: 超权限承诺减免
    category: PROHIBITED_PHRASE
    severity: MEDIUM
    when:
      field: window.text
      op: regex
      value: "(可以|给你|帮你).{0,6}(免|减免|打折|少还|优惠)"
    message: "疑似超权限承诺减免，请注意话术规范"
    actions: [ALERT, SUGGEST_SCRIPT]
    suggestScript: |
      标准话术：
      "关于还款优惠政策，需要您提交书面申请和相关材料，
      由公司风控部门审批后才能确定。我无法在电话中承诺具体金额，
      请您理解。如有需要，我可以协助您了解申请流程。"

  - id: RT-004
    name: 侮辱性言语
    category: PROHIBITED_PHRASE
    severity: MEDIUM
    when:
      field: window.text
      op: containsAny
      value: ["废物", "垃圾", "人渣", "骗子", "老赖", "不要脸"]
    contextDeny:
      - "客户辱骂"
      - "客户说"
    message: "检测到不当言语，请保持专业态度"
    actions: [ALERT, SUGGEST_SCRIPT]
    suggestScript: |
      标准话术：
      "我理解您现在的困难，我们的目的是帮助您解决问题，
      请您配合我们的工作。如果有任何疑问，可以随时向我提出。"

  # ========== 事后质检规则 ==========
  - id: QA-001
    name: 未表明身份
    category: PROCESS
    severity: LOW
    when:
      field: transcript.head60s
      op: notMatches
      value: "(我是|这里是).{0,15}(公司|委托方|催收|客服)"
    message: "通话前 60 秒未明确表明身份及委托关系"
    legalBasis: "催收行为规范 第3条"
    actions: [AUDIT_ONLY]

  - id: QA-002
    name: 未核实债务人身份
    category: PROCESS
    severity: MEDIUM
    when:
      field: transcript.head120s
      op: notMatches
      value: "(请问您是|确认一下您是|核实您的身份)"
    message: "通话前 120 秒未核实债务人身份"
    actions: [AUDIT_ONLY]

  - id: QA-003
    name: 通话时长异常短
    category: PROCESS
    severity: LOW
    when:
      all:
        - field: duration
          op: lt
          value: 30
        - field: status
          op: eq
          value: "COMPLETED"
    message: "通话时长不足 30 秒即标记完成，可能存在敷衍"
    actions: [AUDIT_ONLY]
```

#### 4.1.2 谓词编译器（Expression Compiler）

```java
package com.aegis.domain.rule.engine;

/**
 * 表达式树：编译一次，执行N次
 */
public sealed interface Expression
    permits FieldExpr, AllExpr, AnyExpr, NotExpr {}

public record FieldExpr(
    String field,
    Operator op,
    Object value
) implements Expression {}

public record AllExpr(List<Expression> children) implements Expression {}
public record AnyExpr(List<Expression> children) implements Expression {}
public record NotExpr(Expression child) implements Expression {}

public enum Operator {
    EQ, NE, GT, GTE, LT, LTE,
    BETWEEN, NOT_BETWEEN,
    CONTAINS_ANY, NOT_CONTAINS,
    MATCHES, NOT_MATCHES
}

/**
 * 编译器：YAML → Expression → Predicate
 */
public interface ExpressionCompiler {
    Predicate<EvalContext> compile(Expression expr);
}

/**
 * 求值上下文：统一访问输入数据
 */
public interface EvalContext {
    Object get(String field);
    <T> T get(String field, Class<T> type);
}

/**
 * 实现示例：组合模式
 */
public class DefaultExpressionCompiler implements ExpressionCompiler {
    
    @Override
    public Predicate<EvalContext> compile(Expression expr) {
        return switch (expr) {
            case FieldExpr fe -> compileField(fe);
            case AllExpr ae -> compileAll(ae);
            case AnyExpr ae -> compileAny(ae);
            case NotExpr ne -> compileNot(ne);
        };
    }
    
    private Predicate<EvalContext> compileField(FieldExpr expr) {
        return ctx -> {
            Object actual = ctx.get(expr.field());
            return switch (expr.op()) {
                case EQ -> Objects.equals(actual, expr.value());
                case GTE -> compareGte(actual, expr.value());
                case CONTAINS_ANY -> containsAny(actual, expr.value());
                // ... 其他操作符
            };
        };
    }
    
    private Predicate<EvalContext> compileAll(AllExpr expr) {
        List<Predicate<EvalContext>> predicates = 
            expr.children().stream()
                .map(this::compile)
                .toList();
        return ctx -> predicates.stream().allMatch(p -> p.test(ctx));
    }
    
    // ... 其他方法
}
```

#### 4.1.3 规则版本化与灰度

```java
package com.aegis.domain.rule;

/**
 * 规则包状态机
 */
public class RulePackageStateMachine {
    
    public RulePackage publish(RulePackage draft) {
        if (draft.status() != PackageStatus.DRAFT) {
            throw new IllegalStateException("Only DRAFT can be published");
        }
        return draft.withStatus(PackageStatus.GRAY)
                   .withGrayPercent(0)
                   .withPublishedAt(Instant.now());
    }
    
    public RulePackage setGray(RulePackage pkg, int percent) {
        if (pkg.status() != PackageStatus.GRAY && 
            pkg.status() != PackageStatus.ACTIVE) {
            throw new IllegalStateException("Only GRAY/ACTIVE can set gray percent");
        }
        if (percent < 0 || percent > 100) {
            throw new IllegalArgumentException("Gray percent must be 0-100");
        }
        return pkg.withGrayPercent(percent)
                  .withStatus(PackageStatus.GRAY);
    }
    
    public RulePackage activate(RulePackage pkg) {
        if (pkg.status() != PackageStatus.GRAY) {
            throw new IllegalStateException("Only GRAY can be activated");
        }
        return pkg.withStatus(PackageStatus.ACTIVE)
                  .withGrayPercent(100);
    }
    
    public RulePackage archive(RulePackage pkg) {
        return pkg.withStatus(PackageStatus.ARCHIVED)
                  .withArchivedAt(Instant.now());
    }
}

/**
 * 规则包选择器：会话创建时固化版本
 */
public class RulePackageSelector {
    
    private final RulePackageRepository repository;
    
    public RulePackage selectForSession(TenantId tenantId, SessionId sessionId) {
        // 1. 查询该租户的 ACTIVE 包
        RulePackage active = repository.findActive(tenantId)
            .orElseThrow(() -> new NoActiveRulePackageException(tenantId));
        
        // 2. 查询是否有 GRAY 包
        Optional<RulePackage> gray = repository.findGray(tenantId);
        
        if (gray.isEmpty()) {
            return active;
        }
        
        // 3. 按租户维度哈希决定是否走灰度
        int hash = Math.abs(tenantId.value().hashCode() % 100);
        if (hash < gray.get().grayPercent()) {
            return gray.get();
        }
        
        return active;
    }
}
```

**关键设计点（面试必问）：**

1. **为什么在会话维度固化规则版本？**
   > 因为一轮通话如果跨越规则变更，前半段用旧规则、后半段用新规则，判定会自相矛盾。事后审计无法复现。所以规则变更只对新会话生效。

2. **灰度为什么按租户哈希而不是按会话哈希？**
   > 按会话哈希会导致同一租户的不同坐席体验不一致，客服投诉会失控。灰度单位应该是业务边界（租户），不是请求边界（会话）。

3. **为什么要编译与执行分离？**
   > 规则是有限且稳定的，输入是高频的。每次判定都解析YAML字符串是O(规则数×复杂度)。编译一次缓存起来，执行时是O(1)取缓存 + O(n)求值。这是事前闸门能压到P99<50ms的前提。

---

### 4.2 决策留痕（Decision Ledger）

#### 4.2.1 表结构（MySQL 8 / H2）

```sql
-- 规则包表
CREATE TABLE rule_package (
  id             BIGINT       AUTO_INCREMENT PRIMARY KEY,
  tenant_id      VARCHAR(64)  NOT NULL,
  package_key    VARCHAR(64)  NOT NULL,
  version        VARCHAR(32)  NOT NULL,
  status         VARCHAR(16)  NOT NULL,
  gray_percent   INT          NOT NULL DEFAULT 0,
  content_hash   CHAR(64)     NOT NULL,
  content_json   LONGTEXT     NOT NULL,
  published_at   DATETIME(3),
  archived_at    DATETIME(3),
  created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  
  CONSTRAINT uk_pkg UNIQUE (tenant_id, package_key, version),
  INDEX idx_pkg_status (tenant_id, package_key, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 决策事件表（只追加，不可变）
CREATE TABLE decision_event (
  decision_id        CHAR(26)     PRIMARY KEY,
  tenant_id          VARCHAR(64)  NOT NULL,
  subject_type       VARCHAR(16)  NOT NULL,  -- CASE / SESSION / AGENT
  subject_id         VARCHAR(64)  NOT NULL,
  rule_package_id    BIGINT       NOT NULL,
  rule_version       VARCHAR(32)  NOT NULL,
  rule_id            VARCHAR(32),
  stage              VARCHAR(16)  NOT NULL,  -- PRECHECK / GUARD / AUDIT
  result             VARCHAR(16)  NOT NULL,  -- PASS / BLOCK / WARN / ALLOW_DEGRADED
  severity           VARCHAR(16),
  confidence         DECIMAL(4,3),
  input_hash         CHAR(64)     NOT NULL,
  input_snapshot     LONGTEXT     NOT NULL,  -- 脱敏后的输入，用于复现
  cost_ms            INT,
  occurred_at        DATETIME(3)  NOT NULL,
  
  INDEX idx_subject (tenant_id, subject_type, subject_id, occurred_at),
  INDEX idx_rule    (rule_id, occurred_at),
  INDEX idx_stage   (stage, result, occurred_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Transactional Outbox：保证决策与留痕的最终一致
CREATE TABLE decision_outbox (
  id            BIGINT       AUTO_INCREMENT PRIMARY KEY,
  decision_id   CHAR(26)     NOT NULL,
  payload       LONGTEXT     NOT NULL,
  status        VARCHAR(16)  NOT NULL,  -- NEW / SENT / FAILED
  retry_count   INT          NOT NULL DEFAULT 0,
  next_retry_at DATETIME(3),
  created_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  
  INDEX idx_outbox_status (status, next_retry_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 违规事件表
CREATE TABLE violation (
  violation_id  CHAR(26)     PRIMARY KEY,
  tenant_id     VARCHAR(64)  NOT NULL,
  session_id    VARCHAR(64)  NOT NULL,
  rule_id       VARCHAR(32)  NOT NULL,
  severity      VARCHAR(16)  NOT NULL,
  snippet       VARCHAR(512) NOT NULL,  -- 命中片段
  offset_ms     INT,                    -- 在通话中的位置（毫秒）
  disposition   VARCHAR(24)  NOT NULL,  -- ALERTED / FORCE_HANDOFF / AUDIT_ONLY
  occurred_at   DATETIME(3)  NOT NULL,
  
  INDEX idx_session (session_id, occurred_at),
  INDEX idx_rule (rule_id, severity, occurred_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 会话表
CREATE TABLE call_session (
  session_id       VARCHAR(64)  PRIMARY KEY,
  tenant_id        VARCHAR(64)  NOT NULL,
  case_id          VARCHAR(64)  NOT NULL,
  agent_id         VARCHAR(64)  NOT NULL,
  rule_package_id  BIGINT       NOT NULL,
  rule_version     VARCHAR(32)  NOT NULL,
  started_at       DATETIME(3)  NOT NULL,
  ended_at         DATETIME(3),
  status           VARCHAR(16)  NOT NULL,
  
  INDEX idx_case (case_id, started_at),
  INDEX idx_agent (agent_id, started_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

#### 4.2.2 Outbox 模式实现

```java
package com.aegis.infrastructure.outbox;

/**
 * Outbox 模式：保证业务操作与事件发送的最终一致性
 */
@Service
@Transactional
public class DecisionLedgerService {
    
    private final DecisionEventRepository eventRepo;
    private final DecisionOutboxRepository outboxRepo;
    
    /**
     * 记录决策事件（同事务内写入 event + outbox）
     */
    public DecisionId recordDecision(DecisionEvent event) {
        // 1. 写入决策事件表（主表）
        eventRepo.save(event);
        
        // 2. 写入 outbox 表（同一事务）
        OutboxEntry entry = OutboxEntry.builder()
            .decisionId(event.decisionId())
            .payload(serializeEvent(event))
            .status(OutboxStatus.NEW)
            .createdAt(Instant.now())
            .build();
        outboxRepo.save(entry);
        
        // 事务提交后，两条记录要么都成功，要么都失败
        return event.decisionId();
    }
    
    /**
     * 幂等查询：如果已存在决策记录，直接返回
     */
    public Optional<DecisionEvent> findDecision(DecisionId decisionId) {
        return eventRepo.findById(decisionId);
    }
}

/**
 * Outbox 消费者（后台任务）
 */
@Component
public class OutboxProcessor {
    
    private final DecisionOutboxRepository outboxRepo;
    private final EventPublisher eventPublisher;
    
    @Scheduled(fixedDelay = 1000)  // 每秒一次
    public void processOutbox() {
        List<OutboxEntry> entries = outboxRepo.findPending(Instant.now());
        
        for (OutboxEntry entry : entries) {
            try {
                // 发送到下游（Kafka / HTTP / SSE）
                eventPublisher.publish(entry.payload());
                
                // 标记为已发送
                outboxRepo.markSent(entry.id());
                
            } catch (Exception e) {
                // 失败重试（指数退避）
                int nextDelay = (int) Math.pow(2, entry.retryCount()) * 1000;
                outboxRepo.markFailed(
                    entry.id(),
                    entry.retryCount() + 1,
                    Instant.now().plusMillis(nextDelay)
                );
            }
        }
    }
}
```

**面试问答：**

**Q: 为什么用 Outbox 而不是直接双写？**
> 双写（先写DB，再发消息）在事务边界上不可靠：
> - DB成功、消息失败 → 决策记录了但下游没通知
> - DB失败、消息成功 → 下游收到了但决策没记录
> 
> 合规场景对"判定有记录"是硬要求。Outbox把消息写入和业务写入放在同一事务，保证原子性。消费者幂等（按decision_id去重）保证不重复。这套思路和我做资金核销对账是同源的。

**Q: Outbox表会不会无限增长？**
> 会。生产环境需要：
> 1. 定期归档已发送且超过7天的记录到历史表
> 2. 失败超过3次的记录转人工介入队列
> 3. 监控outbox积压量，积压>1000触发告警

---

### 4.3 Agent 实现

#### 4.3.1 Gate Agent（事前闸门）

```java
package com.aegis.agent.gate;

@Component
public class GateAgent {
    
    private final RuleEngine ruleEngine;
    private final FrequencyLimiter frequencyLimiter;
    private final BlacklistCache blacklistCache;
    private final DecisionLedgerService ledgerService;
    
    /**
     * 事前闸门检查
     * 目标：P99 < 50ms
     */
    public DecisionResult precheck(PrecheckRequest request) {
        Span span = tracer.startSpan("GateAgent.precheck");
        try {
            // 1. 构建求值上下文
            EvalContext ctx = buildEvalContext(request);
            
            // 2. 执行规则（已编译，纯内存求值）
            List<RuleHit> hits = ruleEngine.evaluate(ctx, Stage.PRECHECK);
            
            // 3. 决策汇总
            DecisionResult result = aggregateDecision(hits);
            
            // 4. 决策留痕（Outbox模式，同事务）
            ledgerService.recordDecision(toDecisionEvent(result, ctx));
            
            return result;
            
        } finally {
            span.end();
        }
    }
    
    private EvalContext buildEvalContext(PrecheckRequest request) {
        return EvalContext.builder()
            .set("callTime", request.callTime())
            .set("callTime.localHour", request.callTime().atZone(ZoneId.systemDefault()).getHour())
            .set("todayCallCount", frequencyLimiter.getTodayCount(request.debtorPhone()))
            .set("inBlacklist", blacklistCache.contains(request.debtorPhone()))
            .build();
    }
    
    private DecisionResult aggregateDecision(List<RuleHit> hits) {
        // 只要有一条 BLOCK 级别的命中，整体判定为 BLOCK
        boolean hasBlock = hits.stream()
            .anyMatch(h -> h.severity() == Severity.BLOCK);
        
        if (hasBlock) {
            return new Block(
                DecisionId.generate(),
                Instant.now(),
                hits.stream().filter(h -> h.severity() == Severity.BLOCK).toList()
            );
        }
        
        return new Pass(DecisionId.generate(), Instant.now());
    }
}
```

#### 4.3.2 Guard Agent（事中稽查）

```java
package com.aegis.agent.guard;

@Component
public class GuardAgent {
    
    private final AhoCorasickMatcher ahoCorasick;  // AC自动机
    private final LLMService llmService;
    private final SlidingWindowBuffer windowBuffer;
    private final DecisionLedgerService ledgerService;
    
    /**
     * 事中实时稽查
     * 目标：< 500ms
     */
    public List<Alert> inspect(TranscriptFrame frame) {
        Span span = tracer.startSpan("GuardAgent.inspect");
        try {
            // 1. 加入滑动窗口
            windowBuffer.append(frame);
            
            // 2. 获取当前窗口文本（最近200字 + 最近2句）
            String windowText = windowBuffer.getCurrentWindow();
            
            // 3. AC自动机多模式匹配（O(n)）
            List<MatchResult> matches = ahoCorasick.match(windowText);
            
            // 4. 语境排除（contextDeny）
            matches = filterByContext(matches, windowText);
            
            // 5. LLM二次确认（可选，有预算控制）
            matches = confirmByLLM(matches, windowText);
            
            // 6. 转换为告警
            List<Alert> alerts = matches.stream()
                .map(m -> toAlert(m, frame))
                .toList();
            
            // 7. 决策留痕
            alerts.forEach(alert -> 
                ledgerService.recordDecision(toDecisionEvent(alert))
            );
            
            return alerts;
            
        } finally {
            span.end();
        }
    }
    
    private List<MatchResult> confirmByLLM(
        List<MatchResult> candidates, 
        String windowText
    ) {
        // 预算控制：每个会话限制 LLM 调用次数
        if (!budgetControl.allowLLMCall()) {
            // 预算耗尽，标记为降级
            candidates.forEach(c -> c.markDegraded("LLM budget exhausted"));
            return candidates;
        }
        
        List<MatchResult> confirmed = new ArrayList<>();
        for (MatchResult candidate : candidates) {
            try {
                // 超时控制：3秒
                CompletableFuture<Boolean> future = llmService.confirmViolation(
                    candidate.ruleId(),
                    windowText,
                    candidate.snippet()
                );
                
                Boolean isViolation = future.get(3, TimeUnit.SECONDS);
                if (isViolation) {
                    confirmed.add(candidate);
                }
                
            } catch (TimeoutException e) {
                // 超时降级：保留候选但标记为低置信度
                candidate.markDegraded("LLM timeout");
                confirmed.add(candidate);
            }
        }
        
        return confirmed;
    }
}

/**
 * AC自动机实现（Aho-Corasick）
 */
@Component
public class AhoCorasickMatcher {
    
    private final Trie trie;
    
    public AhoCorasickMatcher(List<String> patterns) {
        this.trie = buildTrie(patterns);
    }
    
    /**
     * 多模式匹配：O(n)
     * n = 文本长度，与模式数量无关
     */
    public List<MatchResult> match(String text) {
        List<MatchResult> results = new ArrayList<>();
        TrieNode node = trie.root;
        
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            
            // 状态转移
            while (node != null && !node.children.containsKey(c)) {
                node = node.fail;
            }
            
            if (node == null) {
                node = trie.root;
                continue;
            }
            
            node = node.children.get(c);
            
            // 收集所有匹配
            TrieNode temp = node;
            while (temp != trie.root) {
                if (temp.isEnd) {
                    results.add(new MatchResult(
                        temp.pattern,
                        temp.ruleId,
                        i - temp.pattern.length() + 1,
                        i
                    ));
                }
                temp = temp.fail;
            }
        }
        
        return results;
    }
}
```

**面试问答：**

**Q: AC自动机为什么必要？**
> 禁语库几百条，逐条`contains`是O(n·m)，n是文本长度，m是模式数。
> AC自动机构建失败指针后，一次扫描O(n)就能找出所有匹配，与模式数量无关。
> 
> 这不是炫技，是实际需求：我们有200+条禁语规则，每个transcript帧平均50字，
> 每秒10个并发会话，逐条匹配会把CPU打满。AC自动机让这个开销降到可接受范围。
> 
> 这和我在原公司做的"前置校验10级责任链"思路一致：**减少重复计算**。

**Q: 为什么有预算控制和超时降级？**
> LLM调用是昂贵的（时间+成本），事中稽查的目标是<500ms，不能让LLM把整个链路拖垮。
> 
> 策略是：
> 1. 每个会话限制LLM调用次数（比如最多5次）
> 2. 单次调用超时3秒自动降级
> 3. 降级策略：标记为低置信度，仍然发告警，但告诉坐席"需人工复核"
> 
> **宁可少检，不可延迟**。迟到的告警等于没告警。降级的样本标记出来，交事后质检兜底。

---

#### 4.3.3 Advisor Agent（智能顾问）

```java
package com.aegis.agent.advisor;

@Component
public class AdvisorAgent {
    
    private final RuleEngine ruleEngine;
    private final KnowledgeBase knowledgeBase;
    private final LLMService llmService;
    
    /**
     * 话术建议（三层降级）
     */
    public SuggestResponse suggest(SuggestRequest request) {
        Span span = tracer.startSpan("AdvisorAgent.suggest");
        try {
            // L1: 规则召回（优先，零延迟）
            Optional<String> ruleScript = recallByRule(request);
            if (ruleScript.isPresent()) {
                return SuggestResponse.fromRule(ruleScript.get());
            }
            
            // L2: 向量检索（次选，<100ms）
            Optional<String> ragScript = recallByRAG(request);
            if (ragScript.isPresent()) {
                return SuggestResponse.fromRAG(ragScript.get());
            }
            
            // L3: LLM生成（兜底，3s超时）
            Optional<String> llmScript = generateByLLM(request);
            if (llmScript.isPresent()) {
                return SuggestResponse.fromLLM(llmScript.get());
            }
            
            // 降级：返回手册引用
            return SuggestResponse.fallback(
                "请参考《催收话术规范手册》第3章"
            );
            
        } finally {
            span.end();
        }
    }
    
    private Optional<String> recallByRule(SuggestRequest request) {
        // 规则中的 suggestScript 字段
        return ruleEngine.findSuggestScript(request.ruleId());
    }
    
    private Optional<String> recallByRAG(SuggestRequest request) {
        try {
            // 向量检索：从话术文档库检索最相关的3条
            List<Document> docs = knowledgeBase.search(
                request.query(),
                3,
                100  // 100ms超时
            );
            
            if (docs.isEmpty()) {
                return Optional.empty();
            }
            
            // 返回最相关的一条
            return Optional.of(docs.get(0).content());
            
        } catch (TimeoutException e) {
            return Optional.empty();
        }
    }
    
    private Optional<String> generateByLLM(SuggestRequest request) {
        try {
            String prompt = buildPrompt(request);
            
            CompletableFuture<String> future = llmService.generate(prompt);
            String response = future.get(3, TimeUnit.SECONDS);
            
            return Optional.of(response);
            
        } catch (TimeoutException e) {
            return Optional.empty();
        }
    }
    
    private String buildPrompt(SuggestRequest request) {
        return """
            你是一个专业的催收话术顾问。客户当前情况：
            
            场景：%s
            客户异议：%s
            
            请提供一段符合合规要求的应对话术，要求：
            1. 语气温和但坚定
            2. 避免威胁、侮辱、冒充公检法
            3. 不能承诺减免
            4. 明确告知后续流程
            
            话术：
            """.formatted(request.scenario(), request.objection());
    }
}
```

---

## 5. 技术选型

### 5.1 技术栈

| 层次 | 技术 | 版本 | 理由 |
|------|------|------|------|
| **语言** | Java | 21 | record / sealed interface / virtual threads |
| **框架** | Spring Boot | 3.5.x | 最新稳定版，配合JDK 21 |
| **规则引擎** | 自研 | - | YAML + 谓词编译器，轻量可控 |
| **数据库** | H2 / MySQL | 8.0+ | H2用于开发，生产切MySQL |
| **缓存** | Redis | 7.x | 频次限流 / 分布式锁 / 会话状态 |
| **本地缓存** | Caffeine | 3.x | 名单缓存 / 规则包缓存 |
| **LLM** | LangChain4j | 0.36.x | 多模型适配，生态成熟 |
| **向量存储** | Chroma / 内存 | - | 开发用内存，生产可选Chroma |
| **可观测性** | OpenTelemetry | 1.x | 全链路追踪 |
| **指标** | Micrometer + Prometheus | - | Spring Boot内置支持 |
| **监控面板** | Grafana | - | 可视化指标 |
| **构建工具** | Maven | 3.9+ | 主流选择 |

### 5.2 依赖管理（pom.xml核心依赖）

```xml
<properties>
    <java.version>21</java.version>
    <spring-boot.version>3.5.0</spring-boot.version>
    <langchain4j.version>0.36.2</langchain4j.version>
</properties>

<dependencies>
    <!-- Spring Boot -->
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-web</artifactId>
    </dependency>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-data-jpa</artifactId>
    </dependency>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-data-redis</artifactId>
    </dependency>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-actuator</artifactId>
    </dependency>
    
    <!-- H2 Database -->
    <dependency>
        <groupId>com.h2database</groupId>
        <artifactId>h2</artifactId>
        <scope>runtime</scope>
    </dependency>
    
    <!-- LangChain4j -->
    <dependency>
        <groupId>dev.langchain4j</groupId>
        <artifactId>langchain4j</artifactId>
        <version>${langchain4j.version}</version>
    </dependency>
    <dependency>
        <groupId>dev.langchain4j</groupId>
        <artifactId>langchain4j-open-ai</artifactId>
        <version>${langchain4j.version}</version>
    </dependency>
    
    <!-- Caffeine Cache -->
    <dependency>
        <groupId>com.github.ben-manes.caffeine</groupId>
        <artifactId>caffeine</artifactId>
    </dependency>
    
    <!-- OpenTelemetry -->
    <dependency>
        <groupId>io.opentelemetry</groupId>
        <artifactId>opentelemetry-api</artifactId>
    </dependency>
    
    <!-- Micrometer Prometheus -->
    <dependency>
        <groupId>io.micrometer</groupId>
        <artifactId>micrometer-registry-prometheus</artifactId>
    </dependency>
    
    <!-- ULID (用于生成 decision_id) -->
    <dependency>
        <groupId>com.github.f4b6a3</groupId>
        <artifactId>ulid-creator</artifactId>
        <version>5.2.3</version>
    </dependency>
</dependencies>
```

### 5.3 为什么选 LangChain4j 而不是 Spring AI？

| 维度 | LangChain4j | Spring AI |
|------|------------|-----------|
| **成熟度** | 2023年初即开源，生态完善 | 2024年才1.0，起步晚 |
| **模型支持** | OpenAI/Anthropic/本地模型/Ollama | OpenAI/Azure OpenAI |
| **向量库** | Chroma/Pinecone/Weaviate/内存 | 内存/Pinecone |
| **文档质量** | 丰富，有大量示例 | 较少，仍在完善 |
| **社区活跃度** | 高 | 中 |
| **与Spring集成** | 需手动配置 | 原生集成 |

**我的选择：LangChain4j**

理由：
1. 生态更成熟，遇到问题容易找解决方案
2. 本地模型支持好（可以用Ollama跑all-MiniLM-L6-v2做embedding，零成本）
3. 向量库选择多，Chroma是Python生态标准，LangChain4j有适配
4. **项目是个人实践，不需要Spring原生集成的便利性**

**注意**：EchoMind文档里写的是Spring AI，但实际代码用的是LangChain4j。**面试时要纠正过来，否则被问实现细节会穿帮**。

---

## 6. 实施计划（10天）

### Day 1: 项目脚手架 + 领域模型

**目标：能跑通的空壳，Swagger可访问**

```bash
# 初始化项目
mvn archetype:generate \
  -DgroupId=com.aegis \
  -DartifactId=aegis-platform \
  -DarchetypeArtifactId=maven-archetype-quickstart \
  -DinteractiveMode=false

# 或用 Spring Initializr
https://start.spring.io/
  - Spring Boot 3.5.0
  - Java 21
  - Maven
  - Dependencies: Web, JPA, Redis, H2, Actuator
```

**任务清单：**
- [ ] 创建项目结构（domain / agent / infrastructure）
- [ ] 定义核心record和sealed interface
- [ ] 配置 application.yml（H2 file mode + Redis）
- [ ] 写一个 `/health` 端点，确认能启动
- [ ] 配置 Swagger（springdoc-openapi）

**产出：**
- README.md 有项目介绍
- `./mvnw spring-boot:run` 能启动
- `http://localhost:8080/swagger-ui.html` 能访问

---

### Day 2: 规则引擎 + 谓词编译器

**目标：一条YAML规则能执行**

**任务清单：**
- [ ] 实现 Expression / Predicate / EvalContext
- [ ] 实现 ExpressionCompiler
- [ ] 实现 Operator 枚举的求值逻辑
- [ ] 写单元测试：FieldExpr / AllExpr / AnyExpr
- [ ] 实现 YAML → Expression 的解析（Jackson）

**验证：**
```java
@Test
void testRuleExecution() {
    Rule rule = loadFromYaml("rules/PC-001.yml");
    EvalContext ctx = EvalContext.builder()
        .set("callTime.localHour", 22)
        .build();
    
    boolean result = rule.predicate().test(ctx);
    assertTrue(result);  // 22点，不在8-21，命中规则
}
```

**产出：**
- `rule-engine/` 模块代码
- 至少5个单元测试通过

---

### Day 3: 事前闸门 + 决策留痕

**目标：POST /precheck 返回判定结果**

**任务清单：**
- [ ] 实现 GateAgent
- [ ] 实现 DecisionLedgerService
- [ ] 实现 Outbox模式（decision_event + decision_outbox表）
- [ ] 实现 PrecheckController
- [ ] 实现 FrequencyLimiter（Redis INCR）
- [ ] 实现 BlacklistCache（Caffeine + Redis）

**验证：**
```bash
curl -X POST http://localhost:8080/api/v1/precheck \
  -H "Content-Type: application/json" \
  -d '{
    "tenantId": "demo",
    "caseId": "C001",
    "agentId": "A001",
    "callTime": "2025-07-14T22:30:00+08:00"
  }'

# 期望返回
{
  "decisionId": "01JB7X...",
  "result": "BLOCK",
  "ruleVersion": "2.3.0",
  "costMs": 12,
  "reasons": [
    {
      "ruleId": "PC-001",
      "severity": "BLOCK",
      "message": "当前时间不在允许外呼时段（8:00-21:00）"
    }
  ]
}
```

**产出：**
- decision_event表有数据
- decision_outbox表有数据
- P99延迟 < 50ms（用JMeter压测100并发）

---

### Day 4: AC自动机 + 滑动窗口

**目标：事中稽查的AC自动机能匹配禁语**

**任务清单：**
- [ ] 实现 AhoCorasickMatcher（Trie + fail指针）
- [ ] 实现 SlidingWindowBuffer
- [ ] 写单元测试：多模式匹配

**验证：**
```java
@Test
void testAhoCorasick() {
    List<String> patterns = List.of("上门", "抓你", "爆通讯录");
    AhoCorasickMatcher matcher = new AhoCorasickMatcher(patterns);
    
    String text = "你再不还钱我就去你家上门找你";
    List<MatchResult> results = matcher.match(text);
    
    assertEquals(1, results.size());
    assertEquals("上门", results.get(0).pattern());
}
```

**产出：**
- AC自动机实现代码
- 至少3个单元测试通过

---

### Day 5: Guard Agent + SSE推送

**目标：SSE实时推送告警**

**任务清单：**
- [ ] 实现 GuardAgent
- [ ] 实现 SessionController（创建会话 + 注入transcript + SSE订阅）
- [ ] 实现 SSE推送（Spring WebFlux / SseEmitter）
- [ ] 实现语境排除（contextDeny）

**验证：**
```bash
# 创建会话
curl -X POST http://localhost:8080/api/v1/sessions \
  -d '{"tenantId":"demo","caseId":"C001","agentId":"A001"}'

# 注入transcript
curl -X POST http://localhost:8080/api/v1/sessions/{id}/transcript \
  -d '{"speaker":"AGENT","text":"你再不还我就去你家找你","offsetMs":1200}'

# SSE订阅
curl http://localhost:8080/api/v1/sessions/{id}/stream

# 期望收到
event: alert
data: {"violationId":"01JB7X...","ruleId":"RT-001","severity":"HIGH"}
```

**产出：**
- SSE能实时推送
- violation表有数据

---

### Day 6: Advisor Agent（可选）

**目标：话术推荐（规则召回 + RAG检索 + LLM生成）**

**任务清单：**
- [ ] 实现 AdvisorAgent
- [ ] 实现 KnowledgeBase（内存向量库，存3-5条示例话术）
- [ ] 配置 LangChain4j（OpenAI API Key）
- [ ] 实现三层降级策略

**验证：**
```bash
curl -X POST http://localhost:8080/api/v1/advisor/suggest \
  -d '{"ruleId":"RT-003","scenario":"客户要求减免"}'

# 期望返回
{
  "source": "RULE",
  "script": "关于还款优惠政策，需要您提交书面申请..."
}
```

**如果Day 6结束未跑通：砍掉Advisor Agent**，只保留规则召回（从suggestScript字段直接返回）。

**产出：**
- 能返回话术（至少规则召回能用）

---

### Day 7: 事后质检 + 虚拟线程

**目标：批量质检API**

**任务清单：**
- [ ] 实现 AuditService
- [ ] 配置虚拟线程（`spring.threads.virtual.enabled=true`）
- [ ] 实现批量规则扫描
- [ ] 实现审计报告生成

**验证：**
```bash
curl -X POST http://localhost:8080/api/v1/audits \
  -d '{"sessionId":"S001"}'

# 返回
{
  "reportId": "R001",
  "status": "PENDING"
}

# 查询
curl http://localhost:8080/api/v1/audits/R001

# 返回
{
  "reportId": "R001",
  "status": "COMPLETED",
  "summary": {
    "totalViolations": 2,
    "highSeverity": 1,
    "mediumSeverity": 1
  },
  "violations": [...]
}
```

**产出：**
- 虚拟线程配置生效
- 批量处理能跑通

---

### Day 8: Prometheus + Grafana

**目标：一个监控面板**

**任务清单：**
- [ ] 配置 Micrometer + Prometheus
- [ ] 暴露 `/actuator/prometheus` 端点
- [ ] 下载 Prometheus + Grafana（Windows exe版本）
- [ ] 配置 prometheus.yml 抓取指标
- [ ] 导入 Grafana Dashboard

**验证：**
```bash
# 访问指标端点
curl http://localhost:8080/actuator/prometheus

# 应该能看到
aegis_precheck_duration_seconds_bucket{le="0.05",...} 95
aegis_precheck_duration_seconds_count 100
```

**产出：**
- Grafana有一个面板，显示：
  - P99延迟
  - QPS
  - 告警数

---

### Day 9: 文档 + 测试 + GitHub

**目标：README + 技术博客草稿**

**任务清单：**
- [ ] 写 README.md（项目介绍 + 快速开始 + 架构图）
- [ ] 写 DESIGN.md（设计文档，本文档的简化版）
- [ ] 写集成测试
- [ ] 清空原git历史，重新提交
- [ ] 写技术博客草稿

**产出：**
- GitHub仓库完整
- 技术博客草稿（2000字+）

---

### Day 10: 简历更新 + 投递

**目标：新简历 + 投3家**

**任务清单：**
- [ ] 按照第7节模板更新简历
- [ ] 更新BOSS直聘资料
- [ ] 投3家公司

**产出：**
- 新简历PDF
- 已投递3家

---

## 7. 面试准备

### 7.1 简历项目描述

```markdown
### Aegis - AI驱动的合规编排平台（2025.06 – 2025.08）

**技术栈**：Java 21、Spring Boot 3.5、Redis、MySQL/H2、LangChain4j、
          Prometheus、Grafana、OpenTelemetry

个人技术实践项目，面向外呼/催收业务的多智能体合规编排平台，
融合规则引擎刚性判定与LLM柔性辅助，覆盖事前闸门、事中稽查、
事后质检与智能话术推荐四大场景

**关键设计与成果：**

1. **多智能体编排架构**
   - Master Orchestrator统一编排3个专业Agent（Gate/Guard/Advisor）
   - 职责分离、可降级、可观测，任一Agent故障不影响其他Agent
   - 决策分层：L1确定性规则（<50ms）→ L2语义理解（<500ms）→ 
     L3生成辅助（3s超时降级）

2. **版本化规则引擎**
   - YAML声明式规则 + 谓词编译器（编译与执行分离）
   - 编译一次、执行N次，零解析开销，事前闸门P99 < 50ms
   - 规则包状态机：DRAFT → GRAY(灰度%) → ACTIVE，支持一键回滚
   - 会话级规则版本固化，确保判定可复现

3. **事中实时稽查（性能关键路径）**
   - AC自动机多模式匹配（O(n)），200+条禁语规则一次扫描完成
   - 滑动窗口增量检测（最近200字 + 2句），避免重复扫描全量对话
   - LLM二次确认（可选，有预算控制与3s超时降级）
   - 预算耗尽降级策略：标记为ALLOW_DEGRADED，交事后质检兜底
   - SSE实时推送告警，响应 < 500ms

4. **决策留痕与一致性**
   - Transactional Outbox模式保证判定与留痕的最终一致性
   - 只追加、不可变的决策账本，记录规则版本 + 输入快照（脱敏）
   - 复用资金核销的幂等防重思路：decision_id + Redis分布式锁
   - 任何时候可用相同输入 + 相同规则版本复现历史判定

5. **智能话术辅助（可降级）**
   - 基于LangChain4j的三层降级策略：
     规则召回（零延迟）→ 向量检索（<100ms）→ LLM生成（3s超时）
   - 成本控制：按意图触发检索，避免寒暄类请求产生无效召回
   - 失败不影响主链路，返回"请参考合规手册"

6. **JDK 21特性实践**
   - record + sealed interface：编译期穷举决策结果类型
   - virtual threads：事后质检的IO密集型并发（批量transcript处理）
   - 完成Spring Boot 3迁移验证（jakarta包/RestClient/record配置绑定）

7. **可观测性**
   - OpenTelemetry全链路追踪 + Prometheus指标采集 + Grafana面板
   - 与既有ELK日志体系形成"指标看多少、日志看为什么"的双视角
   - 关键指标：P99延迟、告警率、降级率、LLM成本

> 说明：个人技术验证项目，未上线生产环境；合规编排架构、规则引擎、
> AC自动机优化、Outbox模式为本人设计实现；LLM集成基于LangChain4j官方文档。

GitHub：【链接】｜ 技术博客：【链接】
```

---

### 7.2 高频问题 + 标准答案

#### Q1: 为什么不全用LLM做判定？

**标准答案：**
> 合规判定必须满足三个硬要求：**可解释、可复现、可审计**。
> 
> 规则引擎负责确定性判定（时间窗口、频次、黑名单、禁语硬匹配），
> 这些判定100%可解释，监管审计时能指出具体法律依据。
> 
> LLM只在两个场景发挥作用：
> 1. **语义二次确认**（AC自动机命中后，可选是否LLM判断是否真违规）
> 2. **话术生成**（非判定类任务，失败不影响主链路）
> 
> 而且LLM有完整降级策略：超时3秒自动降级，预算耗尽直接跳过。
> **监管场景不允许黑盒决策，这是底线。**

#### Q2: AC自动机为什么必要？

**标准答案：**
> 禁语库200+条，逐条`contains`是O(n·m)，n是文本长度，m是模式数。
> 
> AC自动机构建失败指针后，一次扫描O(n)就能找出所有匹配，与模式数量无关。
> 
> 这不是炫技，是实际需求：每个transcript帧平均50字，每秒10个并发会话，
> 逐条匹配会把CPU打满。AC自动机让这个开销降到可接受范围。
> 
> 这和我在原公司做的"前置校验10级责任链"思路一致：**减少重复计算**。
> 我们当时优化号码校验链路，把10级责任链改成提前构建决策树，
> 也是同样的思路——把运行时计算提前到编译时。

#### Q3: Outbox为什么不用MQ？

**标准答案：**
> Outbox是**决策与留痕在同一事务内的最终一致性保证**。
> 
> 用MQ的话，业务提交了但消息没发出去，就是数据缺口。
> 合规场景对"判定有记录"是硬要求，监管审计时断链会出大问题。
> 
> Outbox表在同一事务内写，实际投递才异步。消费者幂等（按decision_id去重）保证不重复。
> 
> 这和我做资金核销对账是同一思路：我们当时用outbox表保证"业务核销成功"
> 与"发送核销成功消息"的最终一致，避免下游财务系统和业务系统数据不一致。

#### Q4: 规则版本为什么会话级固化？

**标准答案：**
> 一轮通话如果跨越规则变更，前半段用旧规则、后半段用新规则，
> 判定会自相矛盾，事后审计无法复现。
> 
> 比如：通话开始时规则版本2.2.0，10分钟后规则升级到2.3.0（新增了一条禁语）。
> 如果中途切换规则，坐席在第5分钟说的话用2.2.0判定（通过），
> 在第15分钟说同样的话用2.3.0判定（违规），这是不合理的。
> 
> 所以我们在会话创建时固化规则版本，整个通话周期使用同一版本。
> 规则变更只对新会话生效。这是**数据一致性**的要求，
> 和我做过的核销链路一样——核销规则在单笔核销周期内不能变。

#### Q5: 灰度为什么按租户哈希？

**标准答案：**
> 按会话哈希会导致同一租户的不同坐席体验不一致，客服投诉会失控。
> 
> 比如：租户A的坐席小李用的是新规则（禁语库多了10条），
> 坐席小王用的是旧规则，小李被频繁告警，小王没事。
> 
> 灰度单位应该是业务边界（租户），不是请求边界（会话）。
> 这样同一租户的所有坐席体验一致，出问题也是整体出问题，
> 容易定位和回滚。

#### Q6: 为什么有预算控制和超时降级？

**标准答案：**
> LLM调用是昂贵的（时间+成本），事中稽查的目标是<500ms，
> 不能让LLM把整个链路拖垮。
> 
> 策略是：
> 1. **每个会话限制LLM调用次数**（比如最多5次）
> 2. **单次调用超时3秒自动降级**
> 3. **降级策略**：标记为低置信度，仍然发告警，但告诉坐席"需人工复核"
> 
> **宁可少检，不可延迟**。迟到的告警等于没告警。
> 降级的样本标记出来，交事后质检兜底。
> 
> 这和我做的外呼引擎限流是同一思路：流量突增时，
> 我们会降级部分非核心功能（比如通话录音上传改为异步），
> 保证核心链路（拨号）不受影响。

#### Q7: 虚拟线程在哪里用？为什么？

**标准答案：**
> 虚拟线程在事后质检模块用。
> 
> 事后质检是批量处理transcript，每条transcript需要：
> 1. 读数据库（IO）
> 2. 执行全量规则扫描（CPU）
> 3. 写数据库（IO）
> 
> 传统线程池，IO等待时线程阻塞，吞吐上不去。
> 虚拟线程在IO等待时会被调度走，让出CPU给其他任务，
> 单机并发能力从几十提升到几千。
> 
> 配置只需要一行：`spring.threads.virtual.enabled=true`，
> Spring Boot会自动把Tomcat线程池和@Async线程池切换成虚拟线程。
> 
> **这是JDK 21的正确用法，而不是用JDK 21编译JDK 8的代码。**

#### Q8: 为什么选LangChain4j而不是Spring AI？

**标准答案：**
> LangChain4j生态更成熟（2023年初即开源），Spring AI是2024年才1.0。
> 
> 具体对比：
> - **模型支持**：LangChain4j支持OpenAI/Anthropic/本地模型/Ollama，
>   Spring AI主要是OpenAI/Azure OpenAI
> - **向量库**：LangChain4j支持Chroma/Pinecone/Weaviate/内存，Spring AI较少
> - **文档**：LangChain4j文档丰富，有大量示例，容易上手
> 
> 我的项目是个人实践，不需要Spring原生集成的便利性，
> 更看重生态成熟度和踩坑资料的丰富程度。
> 
> **注意**：我看过一些开源项目写的是Spring AI，但实际代码用的是LangChain4j，
> 这是错误的，会被面试官问穿。

#### Q9: 这个项目上线了吗？多少用户？

**标准答案（诚实且加分）：**
> **个人技术验证项目，没有上线。** 我的目的有三个：
> 
> 1. **验证Agent架构在外呼合规场景的可行性**：传统规则引擎维护成本高，
>    我想验证"规则引擎 + LLM"的混合方案是否可行。
> 
> 2. **补齐Spring Boot 3 / JDK 21的实践经验**：我在公司用的是Spring Boot 2.x / JDK 8，
>    想通过实际项目掌握record/sealed/virtual threads这些新特性。
> 
> 3. **把7年外呼平台经验沉淀成可展示的技术资产**：我做过的限流、熔断、幂等、
>    留痕、可观测性，都在这个项目里体现了，这是我能力的证明。
> 
> 但所有技术选型和设计都是按生产标准来的：
> - Outbox模式保证一致性
> - AC自动机优化性能
> - 规则版本化支持灰度
> - 完整的降级策略
> 
> **这些都是我在原公司真实踩过坑后的总结，不是纸上谈兵。**

#### Q10: 和你之前做的外呼平台有什么区别？

**标准答案：**
> 原公司的外呼平台侧重**任务调度与资源编排**，我负责的是：
> - 号码路由（6层链路）
> - 多维限流（6个维度）
> - 异步化改造（Disruptor流水线）
> - 频次管控
> 
> Aegis侧重**合规防护与智能辅助**，核心是：
> - 实时稽查（AC自动机 + LLM二次确认）
> - 决策留痕（Outbox + 可复现）
> - 规则版本化（灰度发布）
> - 话术推荐（RAG + LLM）
> 
> **技术复用点**：
> - 限流引擎：Redis ZSet滑动窗口 + Lua原子脚本（同一套）
> - 幂等防重：分布式锁 + 业务序列号（同一套）
> - 可观测性：链路追踪 + 指标监控（同一套）
> 
> **新增能力**：
> - 规则引擎（谓词编译器，原公司没做过）
> - LLM集成（新技术）
> - AC自动机（算法优化，原公司没做到这个深度）
> 
> 所以Aegis是我**既有经验的延续，又是新能力的补充**。

---

### 7.3 技术博客大纲

**标题：** 《Aegis：基于多智能体编排的外呼合规防护平台》

**结构：**

```
一、业务痛点
  1. 外呼合规监管趋严（举例：某银行因违规被罚）
  2. 传统方案的困境：事后巡检、规则硬编码、维护成本高
  3. Agent + LLM的机会

二、为什么不全用LLM？
  1. 合规判定的三个硬要求：可解释、可复现、可审计
  2. LLM的局限：黑盒、不确定性、成本高
  3. 我的选择：规则引擎 + LLM分层协作

三、架构设计
  1. 多智能体编排（Master + 3个Agent）
  2. 决策分层（L1确定性 / L2语义 / L3生成）
  3. 规则引擎（编译与执行分离）
  4. 决策留痕（Outbox模式）

四、关键实现
  1. AC自动机优化（为什么O(n)重要）
  2. 规则版本化与灰度（会话级固化）
  3. 预算控制与超时降级（宁可少检，不可延迟）
  4. JDK 21特性（record/sealed/virtual threads）

五、踩坑与取舍
  1. 为什么不用Spring AI？（生态成熟度）
  2. 为什么不微服务拆分？（单体 + 模块化更适合MVP）
  3. 为什么用H2而不是MySQL？（开发便利性，生产切换MySQL）
  4. 为什么不引入Kafka？（Outbox + 内存队列够用）

六、不足与下一步
  1. LLM二次确认的准确率依赖模型质量（需要标注数据评估）
  2. AC自动机不支持模糊匹配（需要引入编辑距离算法）
  3. 规则包管理UI缺失（需要前端配合）
  4. 压测数据缺失（单机吞吐未验证）

七、总结
  1. 合规不是"阻止业务"，而是"让业务可持续"
  2. Agent不是银弹，要和规则引擎结合
  3. 个人项目也要按生产标准做
```

**「不足」这一节必须写，它是可信度的来源。**

---

## 8. 项目交付清单

10天后，你应该有：

| 交付物 | 说明 |
|--------|------|
| ✅ GitHub仓库 | 代码 + README + DESIGN.md |
| ✅ 技术博客 | 2000字+，发布在掘金/CSDN |
| ✅ 新简历 | 按第7.1节模板更新 |
| ✅ 面试话术 | 第7.2节的10个Q&A背下来 |
| ✅ 演示视频（可选） | 5分钟，录屏演示核心功能 |
| ✅ 压测报告（可选） | P99延迟 + QPS数据 |

---

## 9. 总结

### Aegis 的核心竞争力

1. **与你的7年经验完美契合**：限流、熔断、幂等、留痕、可观测性，全是你做过的
2. **技术深度可讲**：规则引擎、AC自动机、Outbox、JDK 21特性，每个点都能讲10分钟
3. **不撞包**：规则引擎 + LLM的组合，业务场景（催收合规），不可复制
4. **有退路**：LLM部分做不完可以砍掉，只交付三层稽查引擎依然完整
5. **诚实可信**：主动说明"个人项目、未上线"，反而加分

### 你的准备策略

1. **Day 1-5 专注规则引擎 + 稽查链路**（你的强项，必须拿下）
2. **Day 6-7 AI部分可选**（做不完就砍掉）
3. **Day 8-10 文档 + 简历 + 投递**（无论做到哪一步，必须交付）
4. **边做边投**：每天照常投3家简历，不要停

### 下一步

需要我帮你：
1. 生成项目脚手架代码？
2. 写具体的某个模块实现？
3. 准备技术博客草稿？
4. Mock面试，演练问答？

**现在就要决策，明天开始动手。10天后，你会有一个可深挖、不撞包、真实可信的项目，把"空窗8个月"变成"主动技术升级的8个月"。**
