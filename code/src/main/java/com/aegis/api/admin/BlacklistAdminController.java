package com.aegis.api.admin;

import com.aegis.api.dto.BlacklistMutationRequest;
import com.aegis.api.dto.BlacklistView;
import com.aegis.infrastructure.admin.BlacklistChangeLogEntity;
import com.aegis.infrastructure.admin.BlacklistChangeLogRepository;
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
 * （TenantAccessGuard）。operator 字段仍会被记录，但它**不是**可信身份，
 * 审计以服务端认证的调用方名称为准（H-01）。
 */
@RestController
@RequestMapping("/api/v1/admin/blacklist")
@Tag(name = "黑名单管理", description = "名单增删查（实时生效）")
public class BlacklistAdminController {

    private static final Logger log = LoggerFactory.getLogger(BlacklistAdminController.class);

    private final ObjectProvider<BlacklistCache> cacheProvider;
    private final BlacklistChangeLogRepository changeLog;
    private final TenantAccessGuard tenantAccessGuard;

    public BlacklistAdminController(ObjectProvider<BlacklistCache> cacheProvider,
                                    BlacklistChangeLogRepository changeLog,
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
        cache.add(tenantId, request.subjects());
        record(tenantId, request, BlacklistChangeLogEntity.Action.ADD);
        log.info("黑名单加入：tenant={} count={} operator={}", tenantId,
                request.subjects().size(), request.operator());
        return view(cache, tenantId);
    }

    @DeleteMapping("/{tenantId}")
    @Operation(summary = "从名单移除")
    public BlacklistView remove(@PathVariable String tenantId,
                                @Valid @RequestBody BlacklistMutationRequest request) {
        tenantAccessGuard.verifyTenant(tenantId);
        BlacklistCache cache = requireCache();
        cache.remove(tenantId, request.subjects());
        record(tenantId, request, BlacklistChangeLogEntity.Action.REMOVE);
        log.info("黑名单移除：tenant={} count={} operator={}", tenantId,
                request.subjects().size(), request.operator());
        return view(cache, tenantId);
    }

    @GetMapping("/{tenantId}")
    @Operation(summary = "查看当前名单")
    public BlacklistView list(@PathVariable String tenantId) {
        tenantAccessGuard.verifyTenant(tenantId);
        return view(requireCache(), tenantId);
    }

    /** 只追加不修改：Redis 里的名单没有历史，复盘"谁在什么时候改了什么"只能靠这张表 */
    private void record(String tenantId, BlacklistMutationRequest request,
                        BlacklistChangeLogEntity.Action action) {
        String operator = request.operator() == null || request.operator().isBlank()
                ? "unknown"
                : request.operator().trim();
        changeLog.saveAll(request.subjects().stream()
                .filter(subject -> subject != null && !subject.isBlank())
                .map(subject -> new BlacklistChangeLogEntity(tenantId, subject.trim(), action, operator))
                .toList());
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
