package com.aegis.agent.audit;

import com.aegis.domain.decision.RuleHit;
import com.aegis.infrastructure.metrics.AegisMetrics;
import com.aegis.rule.RuleExecutionService;
import com.aegis.rule.VersionSelector;
import com.aegis.rule.fact.AuditFact;
import com.github.f4b6a3.ulid.UlidCreator;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 事后质检服务（Task-7.1）
 *
 * 处理链路：批量会话输入 -> 每通构造 {@code AuditFact} -> DRL 质检（QA-001~003）
 * -> 汇总审计报告。批量并发用虚拟线程执行器（{@code auditExecutor}），
 * 单批会话数受 {@code max-sessions} 限制，防止一次请求打满内存。
 *
 * 四条刻意取舍：
 * 1. **规则是唯一判定口径**：本类不做任何"补规则"，只负责编排与汇总。
 * 2. **失败与通过严格区分**：解析失败（如时长为负）计入 {@code failed}，
 *    不产生"空结果=通过"的错觉；整批崩了才是 {@code FAILED}。
 * 3. **顺序稳定**：结果按**索引**回填（{@code Map<index, result>}），snapshot 按索引升序输出，
 *    因此**运行中**的部分报告也是"提交顺序的子序列"，而不是"完成顺序"；
 *    并发完成先后不影响报告可 diff 性。
 * 4. **任务状态可查**：提交返回快照（正常异步执行器下为 {@code PENDING}；若注入同步执行器，
 *    任务可能已跑完，快照直接是 {@code COMPLETED}）；同一 jobId 重复执行是幂等的。
 *
 * 报告持久化到 {@code audit_job}（状态/计数/结果 JSON/错误/租户），
 * 本实例 Map 只是热缓存（{@code max-retained-jobs} 上限，按完成时间淘汰已完成任务）；
 * 查询在本实例找不到时回落数据库，因此重启或请求落到另一实例仍可查到。
 */
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    private static final Comparator<AuditFinding> FINDING_ORDER =
            Comparator.comparing(AuditFinding::ruleId).thenComparing(AuditFinding::severity);

    private final RuleExecutionService ruleExecutionService;
    private final VersionSelector versionSelector;
    private final Executor executor;
    private final int maxSessions;
    private final int maxRetainedJobs;
    private final AegisMetrics metrics;
    private final AuditJobPersister persister;
    private final ConcurrentMap<String, JobState> jobs = new ConcurrentHashMap<>();

    @Autowired
    public AuditService(
            RuleExecutionService ruleExecutionService,
            VersionSelector versionSelector,
            @org.springframework.beans.factory.annotation.Qualifier("auditExecutor") Executor executor,
            @Value("${aegis.agent.audit.max-sessions:500}") int maxSessions,
            @Value("${aegis.agent.audit.max-retained-jobs:100}") int maxRetainedJobs,
            AegisMetrics metrics,
            AuditJobPersister persister) {
        this.ruleExecutionService = Objects.requireNonNull(ruleExecutionService, "ruleExecutionService cannot be null");
        this.versionSelector = Objects.requireNonNull(versionSelector, "versionSelector cannot be null");
        this.executor = Objects.requireNonNull(executor, "executor cannot be null");
        if (maxSessions <= 0) {
            throw new IllegalArgumentException("max-sessions must be positive");
        }
        if (maxRetainedJobs <= 0) {
            throw new IllegalArgumentException("max-retained-jobs must be positive");
        }
        this.maxSessions = maxSessions;
        this.maxRetainedJobs = maxRetainedJobs;
        this.metrics = Objects.requireNonNull(metrics, "metrics cannot be null");
        this.persister = Objects.requireNonNull(persister, "persister cannot be null");
    }

    /** 轻量装配（单测用）：不接指标注册表 */
    public AuditService(
            RuleExecutionService ruleExecutionService,
            VersionSelector versionSelector,
            Executor executor,
            int maxSessions,
            int maxRetainedJobs) {
        this(ruleExecutionService, versionSelector, executor, maxSessions, maxRetainedJobs,
                AegisMetrics.noop(), AuditJobPersister.noop());
    }

    /** 轻量装配 + 显式持久化（集成测试模拟"重启后仍可查"） */
    public AuditService(
            RuleExecutionService ruleExecutionService,
            VersionSelector versionSelector,
            Executor executor,
            int maxSessions,
            int maxRetainedJobs,
            AuditJobPersister persister) {
        this(ruleExecutionService, versionSelector, executor, maxSessions, maxRetainedJobs,
                AegisMetrics.noop(), persister);
    }

    /**
     * 提交批量质检任务（业务路径，异步）
     *
     * 普通调用方**不能自选规则版本**：显式版本必须等于服务端本租户当前版本
     * （或配置白名单），否则 422；受控回放走 {@link #submitReplay(AuditRequest)}（ADMIN）。
     *
     * @return 任务快照（异步执行器下为 PENDING；注入同步执行器时可能已 COMPLETED）
     * @throws IllegalArgumentException 会话数超过上限（调用方应拆分批次）
     */
    public AuditJob submit(AuditRequest request) {
        return submit(request, false);
    }

    /**
     * 受控回放：允许指定任意**已注册**版本（不要求等于当前灰度/默认版本）。
     *
     * 仅供管理端回放/对比使用（`/api/v1/admin/audit/replay`，要求 ADMIN 角色）；
     * 版本存在性仍由规则目录校验（未知版本 422）。
     */
    public AuditJob submitReplay(AuditRequest request) {
        return submit(request, true);
    }

    private AuditJob submit(AuditRequest request, boolean replay) {
        Objects.requireNonNull(request, "request cannot be null");
        if (request.sessions().size() > maxSessions) {
            throw new IllegalArgumentException(
                    "too many sessions in one batch: " + request.sessions().size() + " > " + maxSessions);
        }
        String jobId = UlidCreator.getUlid().toString();
        // 业务路径走 select（白名单/本租户当前版本）；回放路径走 selectTrusted（仍需目录校验）
        String ruleVersion = replay
                ? versionSelector.selectTrusted(request.tenantId(), request.ruleVersion())
                : versionSelector.select(request.tenantId(), request.ruleVersion());
        // 未知版本必须在提交时暴露（IllegalStateException -> 422），
        // 否则会变成"每一通会话都质检失败"，把配置错误伪装成数据质量问题
        ruleExecutionService.requireVersion(ruleVersion);
        JobState state = new JobState(jobId, request, ruleVersion);
        jobs.put(jobId, state);
        persist(state, "submit");
        evictIfNeeded();
        CompletableFuture.runAsync(() -> run(jobId), executor);
        log.info("质检任务提交：job={} tenant={} sessions={} ruleVersion={}",
                jobId, request.tenantId(), request.sessions().size(), ruleVersion);
        return state.snapshot();
    }

    /**
     * 同步执行（测试与本地重跑入口）
     *
     * 幂等：只有 PENDING 的任务会被执行；已执行/执行中的直接返回当前快照。
     */
    public AuditJob run(String jobId) {
        return runInternal(jobId, System.nanoTime());
    }

    /**
     * @param startedAtNanos 用于记录**本次**执行耗时；只在真正跑起来的这一次记账
     *                       （幂等重跑直接返回快照，不重复计数，也不会污染分位）
     */
    private AuditJob runInternal(String jobId, long startedAtNanos) {
        JobState job = jobs.get(jobId);
        if (job == null) {
            throw new IllegalArgumentException("unknown audit job: " + jobId);
        }
        if (!job.markRunning()) {
            return job.snapshot();
        }
        persist(job, "start");
        try {
            List<AuditSessionInput> sessions = job.request().sessions();
            List<CompletableFuture<AuditSessionResult>> futures = new ArrayList<>(sessions.size());
            for (AuditSessionInput input : sessions) {
                futures.add(CompletableFuture.supplyAsync(() -> auditOne(job.ruleVersion(), input), executor));
            }
            for (int i = 0; i < futures.size(); i++) {
                CompletableFuture<AuditSessionResult> future = futures.get(i);
                try {
                    job.results().put(i, future.join());
                } catch (CompletionException e) {
                    // 单通解析/执行失败：计入 failed，不污染其他会话
                    job.failures().incrementAndGet();
                    log.warn("质检单通失败：job={} session={} cause={}",
                            jobId, sessions.get(i).sessionId(), e.getCause() == null ? e : e.getCause());
                } finally {
                    // processed = 实际跑过的会话数（成功 + 失败）。
                    // 先加 processed、再加 failures，保证观察到的快照恒满足 processed >= failed
                    int done = job.processed().incrementAndGet();
                    // 每 25 通落一次进度：既持久化部分结果，也给执行租约续期（长时间批处理不被误回收）
                    if (done % 25 == 0) {
                        persist(job, "progress");
                    }
                }
            }
            job.complete();
            persist(job, "complete");
            metrics.auditBatch(System.nanoTime() - startedAtNanos,
                    job.processed().get(), job.failures().get());
            log.info("质检任务完成：job={} processed={} failed={} findings={}",
                    jobId, job.processed().get(), job.failures().get(), job.snapshot().findingCount());
        } catch (RuntimeException e) {
            job.fail(e.getMessage());
            persist(job, "fail");
            metrics.auditBatch(System.nanoTime() - startedAtNanos,
                    job.processed().get(), job.failures().get());
            log.error("质检任务失败：job={}", jobId, e);
        }
        return job.snapshot();
    }

    /** 查询任务快照 */
    public Optional<AuditJob> find(String jobId) {
        JobState state = jobId == null ? null : jobs.get(jobId);
        if (state != null) {
            return Optional.of(state.snapshot());
        }
        // 本实例没有（重启后/请求落到另一实例）：从数据库读最后一次快照
        return persister.find(jobId);
    }

    /** 当前驻留任务数（指标/测试用） */
    public int retainedJobCount() {
        return jobs.size();
    }

    /** 快照落库；失败只记录不阻断执行（但绝不影响查询口径：日志必须能定位） */
    private void persist(JobState job, String stage) {
        try {
            persister.save(job.snapshot());
        } catch (RuntimeException e) {
            log.error("质检报告持久化失败：job={} stage={}", job.jobId(), stage, e);
        }
    }

    private AuditSessionResult auditOne(String ruleVersion, AuditSessionInput input) {
        // AuditFact 自身会校验取值；非法输入在此抛出，由调用方计入 failed
        AuditFact fact = new AuditFact(input.sessionId(), input.head60s(), input.head120s(),
                input.durationSeconds(), input.status());
        List<AuditFinding> findings = ruleExecutionService.evaluate(ruleVersion, fact).stream()
                .map(hit -> AuditFinding.from(input.sessionId(), hit))
                .sorted(FINDING_ORDER)
                .toList();
        return new AuditSessionResult(input.sessionId(), findings);
    }

    private void evictIfNeeded() {
        while (jobs.size() > maxRetainedJobs) {
            Optional<String> oldest = jobs.values().stream()
                    .filter(job -> job.snapshot().finished())
                    .min(Comparator.comparingLong(job -> job.completedAtNanos()))
                    .map(JobState::jobId);
            if (oldest.isEmpty()) {
                // 没有已结束任务可淘汰（全在跑）：直接返回，宁可瞬时超限也不阻塞提交线程，
                // 更不能淘汰正在执行的任务（等了很久的客户端会拿不到报告）
                return;
            }
            jobs.remove(oldest.get());
            log.debug("质检任务驻留超限，淘汰已完成任务：{}", oldest.get());
        }
    }

    /** 任务可变状态（对外只通过 snapshot 暴露不可变视图） */
    private static final class JobState {

        private final String jobId;
        private final AuditRequest request;
        private final String ruleVersion;
        private final Instant submittedAt = Instant.now();
        private final AtomicBoolean started = new AtomicBoolean();
        private final AtomicInteger processed = new AtomicInteger();
        private final AtomicInteger failures = new AtomicInteger();
        /** 索引 -> 结果（索引 = 提交顺序）；用 Map 而非预填 null 的 List，避免部分完成时读成"完成顺序" */
        private final ConcurrentMap<Integer, AuditSessionResult> results = new ConcurrentHashMap<>();
        private volatile AuditJobState state = AuditJobState.PENDING;
        private volatile Instant startedAt;
        private volatile Instant completedAt;
        private volatile String error;

        private JobState(String jobId, AuditRequest request, String ruleVersion) {
            this.jobId = jobId;
            this.request = request;
            this.ruleVersion = ruleVersion;
        }

        private boolean markRunning() {
            if (!started.compareAndSet(false, true)) {
                return false;
            }
            startedAt = Instant.now();
            state = AuditJobState.RUNNING;
            return true;
        }

        private void complete() {
            completedAt = Instant.now();
            state = AuditJobState.COMPLETED;
        }

        private void fail(String message) {
            error = message;
            completedAt = Instant.now();
            state = AuditJobState.FAILED;
        }

        private String jobId() {
            return jobId;
        }

        private AuditRequest request() {
            return request;
        }

        private String ruleVersion() {
            return ruleVersion;
        }

        private AtomicInteger processed() {
            return processed;
        }

        private AtomicInteger failures() {
            return failures;
        }

        private ConcurrentMap<Integer, AuditSessionResult> results() {
            return results;
        }

        private long completedAtNanos() {
            Instant completed = completedAt;
            return completed == null ? Long.MAX_VALUE : completed.getEpochSecond() * 1_000_000_000L + completed.getNano();
        }

        private AuditJob snapshot() {
            // 按索引升序收集：运行中也保证是"提交顺序的子序列"，而不是完成顺序
            List<AuditSessionResult> done = new ArrayList<>(results.size());
            for (int i = 0; i < request.sessions().size(); i++) {
                AuditSessionResult result = results.get(i);
                if (result != null) {
                    done.add(result);
                }
            }
            int sessionsWithFindings = (int) done.stream().filter(result -> !result.passed()).count();
            return new AuditJob(jobId, request.tenantId(), ruleVersion, state, submittedAt, startedAt,
                    completedAt, request.sessions().size(), processed.get(), failures.get(),
                    sessionsWithFindings, done, error);
        }
    }
}
