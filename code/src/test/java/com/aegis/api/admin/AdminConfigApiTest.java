package com.aegis.api.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aegis.agent.gate.PrecheckLimits;
import com.aegis.agent.gate.PrecheckLimitsHolder;
import com.aegis.api.dto.BlacklistMutationRequest;
import com.aegis.api.dto.BlacklistView;
import com.aegis.api.dto.PrecheckLimitsView;
import com.aegis.infrastructure.cache.BlacklistCache;
import com.aegis.security.AegisSecurityProperties;
import com.aegis.security.TenantAccessGuard;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * 管理端配置接口：实时生效 + 能力缺失时明确报错（不假装成功）
 */
class AdminConfigApiTest {

    /** 测试默认关闭认证（与本地/demo 一致），授权行为由 SecurityApiKeyTest 覆盖 */
    private static TenantAccessGuard openGuard() {
        return new TenantAccessGuard(new AegisSecurityProperties());
    }

    private static PrecheckLimits defaults() {
        return new PrecheckLimits(3, 3, 2, 2, 3, 1, 120, 60, 1, 12,
                ZoneId.of("Asia/Shanghai"), true);
    }

    private static PrecheckLimitsView view(int phoneDaily) {
        return new PrecheckLimitsView(3, 3, 2, phoneDaily, 3, 1, 120, 60, 1, 12,
                "Asia/Shanghai", true);
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<BlacklistCache> provider(BlacklistCache cache) {
        ObjectProvider<BlacklistCache> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(cache);
        return provider;
    }

    @Test
    void limitsUpdateTakesEffectImmediately() {
        com.aegis.infrastructure.admin.PrecheckLimitsRepository repository =
                mock(com.aegis.infrastructure.admin.PrecheckLimitsRepository.class);
        when(repository.findById(com.aegis.infrastructure.admin.PrecheckLimitsEntity.SINGLETON_ID))
                .thenReturn(java.util.Optional.empty());
        when(repository.save(org.mockito.ArgumentMatchers.any()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        PrecheckLimitsHolder holder = new PrecheckLimitsHolder(defaults());
        com.aegis.infrastructure.admin.PrecheckLimitsService service =
                new com.aegis.infrastructure.admin.PrecheckLimitsService(repository, holder, defaults());
        // 生产里 controller 与判定路径注入的是同一个 Holder Bean（H-02 回归点）
        LimitsAdminController controller = new LimitsAdminController(holder, service, openGuard());

        assertEquals(2, controller.current().phoneDaily());

        controller.update(view(5), "运营-李四");

        // 关键：下一次读取（也就是下一次 precheck）立刻看到新阈值，无需重启
        assertEquals(5, service.current().phoneDaily());
        assertEquals(5, controller.current().phoneDaily());
    }

    @Test
    void blacklistAddDelegatesAndReturnsCurrentList() {
        BlacklistCache cache = mock(BlacklistCache.class);
        when(cache.list("t1")).thenReturn(List.of("phone:13800000000"));
        com.aegis.infrastructure.admin.BlacklistCommandService commands =
                mock(com.aegis.infrastructure.admin.BlacklistCommandService.class);
        when(commands.submit(org.mockito.ArgumentMatchers.eq("t1"),
                org.mockito.ArgumentMatchers.anyList(),
                org.mockito.ArgumentMatchers.eq(com.aegis.infrastructure.admin.BlacklistChangeLogEntity.Action.ADD),
                org.mockito.ArgumentMatchers.anyString())).thenReturn(List.of("c-1"));
        when(commands.applyNow(List.of("c-1"), cache)).thenReturn(1);
        BlacklistAdminController controller = new BlacklistAdminController(provider(cache), commands, openGuard());

        BlacklistView view = controller.add("t1",
                new BlacklistMutationRequest(List.of("phone:13800000000"), "法务-张三"));

        verify(commands).applyNow(List.of("c-1"), cache);
        assertEquals(1, view.count());
        assertTrue(view.subjects().contains("phone:13800000000"));
    }

    @Test
    void blacklistAdminReturns503WhenCapabilityNotConfigured() {
        BlacklistAdminController controller = new BlacklistAdminController(provider(null),
                mock(com.aegis.infrastructure.admin.BlacklistCommandService.class), openGuard());

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> controller.list("t1"));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, e.getStatusCode());
    }

    @Test
    void emptyListIsNotReportedAsLoaded() {
        BlacklistCache cache = mock(BlacklistCache.class);
        when(cache.list("t1")).thenReturn(List.of());
        BlacklistAdminController controller = new BlacklistAdminController(provider(cache),
                mock(com.aegis.infrastructure.admin.BlacklistCommandService.class), openGuard());

        assertFalse(controller.list("t1").loaded(), "空名单不应显示为已加载（会误导运营以为配好了）");
    }

    @Test
    void blacklistReports503WhenCommandsAreQueuedForRetry() {
        BlacklistCache cache = mock(BlacklistCache.class);
        com.aegis.infrastructure.admin.BlacklistCommandService commands =
                mock(com.aegis.infrastructure.admin.BlacklistCommandService.class);
        when(commands.submit(org.mockito.ArgumentMatchers.eq("t1"),
                org.mockito.ArgumentMatchers.anyList(),
                org.mockito.ArgumentMatchers.eq(com.aegis.infrastructure.admin.BlacklistChangeLogEntity.Action.ADD),
                org.mockito.ArgumentMatchers.anyString())).thenReturn(List.of("c-1", "c-2"));
        when(commands.applyNow(List.of("c-1", "c-2"), cache)).thenReturn(1);
        BlacklistAdminController controller = new BlacklistAdminController(
                provider(cache), commands, openGuard());

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> controller.add("t1", new BlacklistMutationRequest(
                        List.of("phone:13800000000", "phone:13900000000"), "伪造-运营")));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.getStatusCode());
        assertTrue(error.getReason() != null && error.getReason().contains("queued for retry"));
    }
}
