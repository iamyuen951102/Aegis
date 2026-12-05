package com.aegis.api.admin;

import com.aegis.api.dto.BlacklistMutationRequest;
import com.aegis.api.dto.BlacklistView;
import com.aegis.infrastructure.admin.BlacklistChangeLogEntity;
import com.aegis.infrastructure.admin.BlacklistChangeLogService;
import com.aegis.infrastructure.cache.BlacklistCache;
import com.aegis.security.TenantAccessGuard;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 黑名单管理（质检员 / 法务 / 运营 / 项目经理）
 *
 * 实时生效：写入后立即失效该租户的 L1 缓存，下一次事前判定即按新名单执行。
 *
 * 授权说明：本接口要求 ADMIN 角色（见 SecurityConfig），并校验凭证的租户范围
 * （TenantAccessGuard）。审计操作者取服务端认证主体，请求体 operator 只是
 * mode=off 下的不可信 fallback（H-01 返工）。
 *
 * 一致性（M-03 返工）：先写审计意图，再改 Redis；Redis 失败时按 changeId 撤销审计，
 * 避免"名单已生效但没有变更记录"。
 */
@RestController
@RequestMapping("/api/v1/admin/blacklist")
@Tag(name = "黑名单管理", description = "名单增删查（实时生效）")
public class BlacklistAdminController {

    private static final Logger log = LoggerFactory.getLogger(BlacklistAdminController.class);

    private final ObjectProvider<BlacklistCache> cacheProvider;
    private final BlacklistChangeLogService changeLog;
    private final TenantAccessGuard tenantAccessGuard;

    public BlacklistAdminController(ObjectProvider<BlacklistCache> cacheProvider,
                                    BlacklistChangeLogService changeLog,
                                    TenantAccessGuard tenantAccessGuard) {
        this.cacheProvider = cacheProvider;
        this.changeLog = changeLog;
        this.tenantAccessGuard = tenantAccessGuard;
    }

    @PostMapping("/{tenantId}")
    @Operation(summary = "增量加入名单")
    public BlacklistView add(@PathVariable String tenantId,
                             @Valid @RequestBody BlacklistMutationRequest request) {
        tenantAccessGuard.verifyTenant(tenantId);
        BlacklistCache cache = requireCache();
        String operator = operatorOf(request);
        List<String> changeIds = changeLog.record(
                tenantId, request.subjects(), BlacklistChangeLogEntity.Action.ADD, operator);
        try {
            cache.add(tenantId, request.subjects());
        } catch (RuntimeException e) {
            rollback(changeIds, tenantId, request.subjects().size(), operator, e);
        }
        log.info("黑名单加入：tenant={} count={} operator={}", tenantId,
                request.subjects().size(), operator);
        return view(cache, tenantId);
    }

    @DeleteMapping("/{tenantId}")
    @Operation(summary = "从名单移除")
    public BlacklistView remove(@PathVariable String tenantId,
                                @Valid @RequestBody BlacklistMutationRequest request) {
        tenantAccessGuard.verifyTenant(tenantId);
        BlacklistCache cache = requireCache();
        String operator = operatorOf(request);
        List<String> changeIds = changeLog.record(
                tenantId, request.subjects(), BlacklistChangeLogEntity.Action.REMOVE, operator);
        try {
            cache.remove(tenantId, request.subjects());
        } catch (RuntimeException e) {
            rollback(changeIds, tenantId, request.subjects().size(), operator, e);
        }
        log.info("黑名单移除：tenant={} count={} operator={}", tenantId,
                request.subjects().size(), operator);
        return view(cache, tenantId);
    }

    @GetMapping("/{tenantId}")
    @Operation(summary = "查看当前名单")
    public BlacklistView list(@PathVariable String tenantId) {
        tenantAccessGuard.verifyTenant(tenantId);
        return view(requireCache(), tenantId);
    }

    /** 审计身份：服务端认证主体优先；mode=off 才回落到请求体自称值（不可信） */
    private String operatorOf(BlacklistMutationRequest request) {
        String operator = tenantAccessGuard.currentOperator(request.operator());
        log.info("黑名单变更操作者：operator={} clientClaimed={}", operator, request.operator());
        return operator;
    }

    private void rollback(List<String> changeIds, String tenantId, int count,
                          String operator, RuntimeException cause) {
        changeLog.discard(changeIds);
        log.error("黑名单变更失败，已回滚审计意图：tenant={} count={} operator={}",
                tenantId, count, operator, cause);
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "blacklist store unavailable, change was rolled back");
    }

    private BlacklistView view(BlacklistCache cache, String tenantId) {
        List<String> subjects = List.copyOf(cache.list(tenantId));
        return new BlacklistView(tenantId, subjects, subjects.size(), !subjects.isEmpty());
    }

    /** 无 Redis（未部署该能力）时返回 503，而不是"假装配置成功" */
    private BlacklistCache requireCache() {
        BlacklistCache cache = cacheProvider.getIfAvailable();
        if (cache == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "blacklist capability is not configured (Redis required)");
        }
        return cache;
    }
}
