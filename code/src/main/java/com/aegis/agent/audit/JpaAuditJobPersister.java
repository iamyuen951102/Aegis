package com.aegis.agent.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 质检报告的 JPA 持久化实现
 *
 * 报告结果以 JSON 存一行：查询接口只读快照，不需要按 finding 做 SQL 分析；
 * 用 JSON 避免为"一次质检 N 条发现"引入第二张表的写入放大。
 *
 * 失败策略：序列化/写入失败会抛出，由 {@link AuditService} 记录错误；
 * 不能让持久化问题悄悄吞掉（否则重启后才发现报告没了）。
 */
@Component
public class JpaAuditJobPersister implements AuditJobPersister {

    private static final Logger log = LoggerFactory.getLogger(JpaAuditJobPersister.class);
    private static final TypeReference<List<AuditSessionResult>> RESULTS_TYPE = new TypeReference<>() {
    };

    private final AuditJobRepository repository;
    private final ObjectMapper objectMapper;

    public JpaAuditJobPersister(AuditJobRepository repository, ObjectMapper objectMapper) {
        this.repository = Objects.requireNonNull(repository, "repository cannot be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper cannot be null");
    }

    @Override
    @Transactional
    public void save(AuditJob job) {
        String resultsJson = serialize(job.results());
        AuditJobEntity entity = repository.findById(job.jobId())
                .orElseGet(() -> new AuditJobEntity(job, resultsJson));
        entity.apply(job, resultsJson);
        repository.save(entity);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<AuditJob> find(String jobId) {
        if (jobId == null || jobId.isBlank()) {
            return Optional.empty();
        }
        return repository.findById(jobId).map(this::toJob);
    }

    private String serialize(List<AuditSessionResult> results) {
        try {
            return objectMapper.writeValueAsString(results);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("audit results cannot be serialized", e);
        }
    }

    private AuditJob toJob(AuditJobEntity entity) {
        List<AuditSessionResult> results;
        try {
            results = entity.getResultsJson() == null || entity.getResultsJson().isBlank()
                    ? List.of()
                    : objectMapper.readValue(entity.getResultsJson(), RESULTS_TYPE);
        } catch (JsonProcessingException e) {
            log.error("质检报告反序列化失败：job={}", entity.getJobId(), e);
            results = List.of();
        }
        return new AuditJob(
                entity.getJobId(),
                entity.getTenantId(),
                entity.getRuleVersion(),
                entity.getState(),
                entity.getSubmittedAt(),
                entity.getStartedAt(),
                entity.getCompletedAt(),
                entity.getTotal(),
                entity.getProcessed(),
                entity.getFailed(),
                entity.getSessionsWithFindings(),
                results,
                entity.getError());
    }
}
