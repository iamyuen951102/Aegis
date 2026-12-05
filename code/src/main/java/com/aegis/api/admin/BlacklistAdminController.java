package com.aegis.api.admin;

import com.aegis.api.dto.BlacklistMutationRequest;
import com.aegis.api.dto.BlacklistView;
import com.aegis.infrastructure.admin.BlacklistChangeLogEntity;
import com.aegis.infrastructure.admin.BlacklistCommandService;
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
 * 一致性（M-03 返工）：同一事务写审计 + 可执行命令，再逐条应用到 Redis；
 * Redis 失败时命令保持 PENDING（带退避），接口 503，后台 worker 重试。
 * 这样不会出现"名单已生效但没有记录"，也不会丢掉待生效的变更。
 */
@RestController
@RequestMapping("/api/v1/admin/blacklist")
@Tag(name = "黑名单管理", description = "名单增删查（实时生效）")
public class BlacklistAdminController {

    private static final Logger log = LoggerFactory.getLogger(BlacklistAdminController.class);

    private final ObjectProvider<BlacklistCache> cacheProvider;
    private final BlacklistCommandService commandService;
    private final TenantAccessGuard tenantAccessGuard;

    public BlacklistAdminController(ObjectProvider<BlacklistCache> cacheProvider,
                                    BlacklistCommandService commandService,
                                    TenantAccessGuard tenantAccessGuard) {
        this.cacheProvider = cacheProvider;
        this.commandService = commandService;
        this.tenantAccessGuard = tenantAccessGuard;
    }

    @PostMapping("/{tenantId}")
    @Operation(summary = "增量加入名单")
    public BlacklistView add(@PathVariable String tenantId,
                             @Valid @RequestBody BlacklistMutationRequest request) {
        tenantAccessGuard.verifyTenant(tenantId);
        BlacklistCache cache = requireCache();
        String operator = operatorOf(request);
        List<String> commandIds = commandService.submit(
                tenantId, request.subjects(), BlacklistChangeLogEntity.Action.ADD, operator);
        int applied = commandService.applyNow(commandIds, cache);
        requireAllApplied(applied, commandIds.size(), "ADD", tenantId, operator);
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
        List<String> commandIds = commandService.submit(
                tenantId, request.subjects(), BlacklistChangeLogEntity.Action.REMOVE, operator);
        int applied = commandService.applyNow(commandIds, cache);
        requireAllApplied(applied, commandIds.size(), "REMOVE", tenantId, operator);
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

    private static void requireAllApplied(int applied, int total, String action,
                                          String tenantId, String operator) {
        if (applied >= total) {
            return;
        }
        // 命令已持久化，后台 worker 会重试；接口必须如实报告"暂未全部生效"
        log.warn("黑名单{}部分未生效：tenant={} applied={}/{} operator={}（已排队重试）",
                action, tenantId, applied, total, operator);
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "blacklist store unavailable; change queued for retry");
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
