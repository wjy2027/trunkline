/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.core.Authentication;
import org.unreal.modelrouter.auth.security.audit.ExtendedSecurityAuditService;
import org.unreal.modelrouter.common.controller.response.RouterResponse;
import org.unreal.modelrouter.common.dto.AuditEvent;
import org.unreal.modelrouter.common.dto.AuditEventQuery;
import org.unreal.modelrouter.common.dto.AuditEventType;
import org.unreal.modelrouter.common.exception.ApiException;
import org.unreal.modelrouter.monitor.dto.AlertItem;
import org.unreal.modelrouter.monitor.dto.AlertListResponse;
import org.unreal.modelrouter.monitor.monitoring.security.AlertStateService;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SecurityAlertController} 单测（v0.3.0 V0-1 列表 + V0-2 状态闭环）。
 *
 * <p>覆盖 cap 分页口径、内存过滤、字段白名单投影、「count 不参与总数」约束、
 * 状态 left-join（一次 getAll）、默认过滤、端点参数校验与操作人不信任请求体。</p>
 *
 * @author Trunkline Team
 */
@DisplayName("SecurityAlertController 告警查询与状态闭环测试")
class SecurityAlertControllerTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 8, 15, 0, 0);
    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    private ExtendedSecurityAuditService auditService;
    private AlertStateService alertStateService;
    private SecurityAlertController controller;

    @BeforeEach
    void setUp() {
        auditService = mock(ExtendedSecurityAuditService.class);
        alertStateService = mock(AlertStateService.class);
        when(alertStateService.getAll()).thenReturn(Mono.just(Map.of()));
        controller = new SecurityAlertController(auditService, alertStateService);
    }

    @Test
    @DisplayName("默认时间窗为近 7 天，查询固定 SECURITY_ALERT 与 DESC 排序")
    void defaultWindowAndQueryShape() {
        mockPages(List.of(event("evt-1", "AUTH_FAILURE_SPIKE", "HIGH", Map.of())));

        final AlertListResponse body = list(null, null, "ALL", "ALL", false, 0, 20);

        final ArgumentCaptor<AuditEventQuery> captor = ArgumentCaptor.forClass(AuditEventQuery.class);
        verify(auditService, atLeastOnce()).findAuditEvents(captor.capture());
        final AuditEventQuery first = captor.getAllValues().get(0);
        assertEquals(List.of(AuditEventType.SECURITY_ALERT, AuditEventType.INJECTION_DETECTION,
                AuditEventType.RESPONSE_SANITIZATION, AuditEventType.OUTPUT_MODERATION_HIT),
                first.getEventTypes());
        assertEquals(100, first.getSize());
        assertEquals("timestamp", first.getSortBy());
        assertEquals("DESC", first.getSortDirection());
        final long days = Duration.between(first.getStartTime(), first.getEndTime()).toDays();
        assertEquals(7L, days);
        assertEquals(1L, body.getTotalElements());
    }

    @Test
    @DisplayName("size 钳制到 [1,100]，page 钳制到非负")
    void clampsPageAndSize() {
        mockPages(List.of(event("evt-1", "AUTH_FAILURE_SPIKE", "HIGH", Map.of())));

        final AlertListResponse large = list(null, null, "ALL", "ALL", false, 0, 500);
        assertEquals(100, large.getSize());

        final AlertListResponse negative = list(null, null, "ALL", "ALL", false, -3, 0);
        assertEquals(0, negative.getPage());
        assertEquals(1, negative.getSize());
    }

    @Test
    @DisplayName("severity 与 alertType 内存过滤，totalElements 为过滤后条数")
    void filtersInMemoryAndCountsFiltered() {
        final List<AuditEvent> events = List.of(
                event("evt-1", "AUTH_FAILURE_SPIKE", "HIGH", Map.of()),
                event("evt-2", "JWT_ANOMALY", "MEDIUM", Map.of()),
                event("evt-3", "SUSPICIOUS_IP_ACTIVITY", "HIGH", Map.of()));
        mockPages(events);

        final AlertListResponse high = list(null, null, "high", "ALL", false, 0, 20);
        assertEquals(2L, high.getTotalElements());
        assertEquals(2, high.getItems().size());
        assertEquals("HIGH", high.getItems().get(0).getSeverity());

        final AlertListResponse typed = list(null, null, "ALL", "jwt_anomaly", false, 0, 20);
        assertEquals(1L, typed.getTotalElements());
        assertEquals("evt-2", typed.getItems().get(0).getEventId());
    }

    @Test
    @DisplayName("客户端分页取当前页，不越界")
    void clientSidePaging() {
        final List<AuditEvent> events = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            events.add(event("evt-" + i, "JWT_ANOMALY", "LOW", Map.of()));
        }
        mockPages(events);

        final AlertListResponse first = list(null, null, "ALL", "ALL", false, 0, 10);
        assertEquals(25L, first.getTotalElements());
        assertEquals(10, first.getItems().size());
        assertEquals("evt-0", first.getItems().get(0).getEventId());

        final AlertListResponse last = list(null, null, "ALL", "ALL", false, 2, 10);
        assertEquals(5, last.getItems().size());
        assertEquals("evt-20", last.getItems().get(0).getEventId());

        final AlertListResponse beyond = list(null, null, "ALL", "ALL", false, 99, 10);
        assertTrue(beyond.getItems().isEmpty());
    }

    @Test
    @DisplayName("扫描到 cap 时 truncated=true，scanned=1000")
    void capsAtOneThousand() {
        final List<AuditEvent> events = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            events.add(event("evt-" + i, "JWT_ANOMALY", "LOW", Map.of()));
        }
        mockPages(events);

        final AlertListResponse body = list(null, null, "ALL", "ALL", false, 0, 20);

        assertTrue(body.isTruncated());
        assertEquals(1000, body.getScanned());
        assertEquals(1000L, body.getTotalElements());
    }

    @Test
    @DisplayName("空 metadata 不抛异常，severity 回落 UNKNOWN")
    void toleratesEmptyMetadata() {
        mockPages(List.of(event("evt-1", "JWT_ANOMALY", null, null)));

        final AlertListResponse body = list(null, null, "ALL", "ALL", false, 0, 20);

        assertEquals(1, body.getItems().size());
        assertEquals("UNKNOWN", body.getItems().get(0).getSeverity());
    }

    @Test
    @DisplayName("字段白名单投影齐全，不携带正文与 userId")
    void projectsAllowedFieldsOnly() {
        final Map<String, Object> metadata = new HashMap<>();
        metadata.put("title", "JWT令牌异常活动");
        metadata.put("description", "在过去5分钟内检测到10次JWT相关失败");
        metadata.put("severity", "HIGH");
        metadata.put("clientIp", "10.20.***.30");
        metadata.put("threshold", 10);
        metadata.put("userId", "should-not-leak");
        metadata.put("requestBody", "should-not-leak");
        mockPages(List.of(event("evt-9", "JWT_ANOMALY", "HIGH", metadata)));

        final AlertItem item = list(null, null, "ALL", "ALL", false, 0, 20).getItems().get(0);

        assertEquals("evt-9", item.getEventId());
        assertEquals("JWT_ANOMALY", item.getAlertType());
        assertEquals("JWT令牌异常活动", item.getTitle());
        assertNotNull(item.getDescription());
        assertEquals("HIGH", item.getSeverity());
        assertEquals("10.20.***.30", item.getClientIp());
        assertEquals("10", item.getThreshold());
        assertEquals(NOW, item.getTimestamp());
        assertEquals("OPEN", item.getStatus());
        assertEquals("SECURITY_ALERT", item.getSource());
    }

    @Test
    @DisplayName("totalElements 不依赖 countAuditEvents")
    void neverCallsCount() {
        mockPages(List.of(event("evt-1", "JWT_ANOMALY", "LOW", Map.of())));

        list(null, null, "ALL", "ALL", false, 0, 20);

        verify(auditService, never()).countAuditEvents(any());
    }

    // ==================== V0-2 状态闭环 ====================

    @Test
    @DisplayName("状态合并只调用一次 getAll，ACK 显示、RESOLVED 默认隐藏、includeHandled 看全量")
    void stateLeftJoinAndDefaultFilter() {
        mockPages(List.of(
                event("evt-1", "JWT_ANOMALY", "HIGH", Map.of()),
                event("evt-2", "JWT_ANOMALY", "HIGH", Map.of()),
                event("evt-3", "JWT_ANOMALY", "HIGH", Map.of())));
        final LocalDateTime realNow = LocalDateTime.now();
        final Map<String, Object> state = Map.of(
                "evt-1", stateEntry("ACK", null),
                "evt-2", stateEntry("RESOLVED", null),
                "evt-3", stateEntry("MUTED", realNow.plusHours(1).format(FORMATTER)));
        when(alertStateService.getAll()).thenReturn(Mono.just(state));

        final AlertListResponse visible = list(null, null, "ALL", "ALL", false, 0, 20);
        assertEquals(1L, visible.getTotalElements());
        assertEquals("evt-1", visible.getItems().get(0).getEventId());
        assertEquals("ACK", visible.getItems().get(0).getStatus());

        final AlertListResponse all = list(null, null, "ALL", "ALL", true, 0, 20);
        assertEquals(3L, all.getTotalElements());
        assertEquals("RESOLVED", all.getItems().get(1).getStatus());
        assertEquals("MUTED", all.getItems().get(2).getStatus());
        verify(alertStateService, times(2)).getAll(); // 两次 list 各一次，无逐条查询
    }

    @Test
    @DisplayName("MUTED 到期后恢复默认可见")
    void expiredMuteBecomesVisible() {
        mockPages(List.of(event("evt-1", "JWT_ANOMALY", "HIGH", Map.of())));
        when(alertStateService.getAll()).thenReturn(Mono.just(
                Map.of("evt-1", stateEntry("MUTED", LocalDateTime.now().minusMinutes(1).format(FORMATTER)))));

        final AlertListResponse body = list(null, null, "ALL", "ALL", false, 0, 20);

        assertEquals(1L, body.getTotalElements());
        assertEquals("MUTED", body.getItems().get(0).getStatus());
    }

    @Test
    @DisplayName("markState 非法 status / 过期 muteUntil 返回 ApiException")
    void markStateRejectsInvalidInput() {
        assertThrows(ApiException.class,
                () -> controller.markState("evt-1", Map.of("status", "BOGUS"), null).block());
        assertThrows(ApiException.class,
                () -> controller.markState("evt-1", Map.of(), null).block());
        assertThrows(ApiException.class,
                () -> controller.markState("evt-1",
                        Map.of("status", "MUTED", "muteUntil", "not-a-date"), null).block());
        assertThrows(ApiException.class,
                () -> controller.markState("evt-1",
                        Map.of("status", "MUTED",
                                "muteUntil", LocalDateTime.now().minusDays(1).format(FORMATTER)), null).block());
        verify(alertStateService, never()).mark(any(), any(), any(), any());
    }

    @Test
    @DisplayName("markState 操作人取认证主体而非请求体自报，missing body 400")
    void markStateUsesAuthenticatedOperator() {
        when(alertStateService.mark(any(), any(), any(), any())).thenReturn(Mono.empty());
        final Authentication auth = mock(Authentication.class);
        when(auth.getName()).thenReturn("alice");

        assertThrows(ApiException.class, () -> controller.markState("evt-1", null, auth).block());

        final LocalDateTime until = LocalDateTime.now().plusHours(2);
        final RouterResponse<Void> response = controller.markState("evt-1",
                Map.of("status", "MUTED", "muteUntil", until.format(FORMATTER),
                        "operator", "self-claimed-admin"), auth).block();
        assertNotNull(response);
        assertTrue(response.isSuccess());
        verify(alertStateService).mark(eq("evt-1"), eq("MUTED"), eq("alice"), eq(until));
    }

    private AlertListResponse list(final LocalDateTime start, final LocalDateTime end,
                                   final String severity, final String alertType,
                                   final boolean includeHandled, final int page, final int size) {
        final RouterResponse<AlertListResponse> response = controller
                .list(start, end, severity, alertType, includeHandled, page, size)
                .block();
        assertNotNull(response);
        assertTrue(response.isSuccess());
        return response.getData();
    }

    private static Map<String, Object> stateEntry(final String status, final String until) {
        final Map<String, Object> entry = new HashMap<>();
        entry.put("status", status);
        entry.put("until", until);
        entry.put("by", "alice");
        entry.put("at", NOW.format(FORMATTER));
        return entry;
    }

    private void mockPages(final List<AuditEvent> all) {
        when(auditService.findAuditEvents(any())).thenAnswer(invocation -> {
            final AuditEventQuery query = invocation.getArgument(0);
            final int from = query.getPage() * query.getSize();
            if (from >= all.size()) {
                return Flux.empty();
            }
            final int to = Math.min(from + query.getSize(), all.size());
            return Flux.fromIterable(all.subList(from, to));
        });
    }

    @Test
    @DisplayName("注入命中行转告警项：alertType=事件类型、BLOCK 为 HIGH、description 含规则与路径")
    void injectionEventMapsToScanAlert() {
        final AuditEvent evt = scanEvent("inj-1", AuditEventType.INJECTION_DETECTION, "BLOCK",
                Map.of("rules", "INJ-001", "categories", "instruction-override"));
        evt.setResourceId("/v1/chat/completions");
        mockPages(List.of(evt));

        final AlertListResponse body = list(null, null, "ALL", "INJECTION_DETECTION", false, 0, 20);

        assertEquals(1, body.getTotalElements());
        final AlertItem item = body.getItems().get(0);
        assertEquals("INJECTION_DETECTION", item.getAlertType());
        assertEquals("注入特征命中", item.getTitle());
        assertEquals("HIGH", item.getSeverity());
        assertTrue(item.getDescription().contains("INJ-001"));
        assertTrue(item.getDescription().contains("/v1/chat/completions"));
    }

    @Test
    @DisplayName("LOG 灰度与脱敏/输出扫描行映射为 MEDIUM，且不误伤既有 SECURITY_ALERT 行")
    void logAndOtherScanTypesMapToMedium() {
        final AuditEvent logHit = scanEvent("inj-2", AuditEventType.INJECTION_DETECTION, "LOG", Map.of());
        final AuditEvent resp = scanEvent("san-1", AuditEventType.RESPONSE_SANITIZATION, "SANITIZE_RESPONSE", Map.of());
        final AuditEvent out = scanEvent("mod-1", AuditEventType.OUTPUT_MODERATION_HIT, "LOG", Map.of());
        final AuditEvent legacy = event("sec-1", "AUTH_FAILURE_SPIKE", "HIGH", Map.of());
        mockPages(List.of(logHit, resp, out, legacy));

        final AlertListResponse body = list(null, null, "ALL", "ALL", false, 0, 20);

        assertEquals(4, body.getTotalElements());
        assertEquals("MEDIUM", body.getItems().get(0).getSeverity());
        assertEquals("响应脱敏处理", body.getItems().get(1).getTitle());
        assertEquals("RESPONSE_SANITIZATION", body.getItems().get(1).getAlertType());
        assertEquals("输出扫描命中", body.getItems().get(2).getTitle());
        // 既有 SECURITY_ALERT 行仍按 action 作 alertType、metadata severity 优先
        assertEquals("AUTH_FAILURE_SPIKE", body.getItems().get(3).getAlertType());
        assertEquals("HIGH", body.getItems().get(3).getSeverity());
    }

    private static AuditEvent scanEvent(final String id, final AuditEventType type, final String action,
                                        final Map<String, Object> metadata) {
        final AuditEvent evt = new AuditEvent();
        evt.setId(id);
        evt.setType(type);
        evt.setAction(action);
        evt.setTimestamp(NOW);
        evt.setMetadata(metadata == null ? new HashMap<>() : new HashMap<>(metadata));
        return evt;
    }

    private static AuditEvent event(final String id, final String action,
                                    final String severity, final Map<String, Object> metadata) {
        final AuditEvent event = new AuditEvent();
        event.setId(id);
        event.setType(AuditEventType.SECURITY_ALERT);
        event.setAction(action);
        event.setTimestamp(NOW);
        final Map<String, Object> data = metadata == null ? new HashMap<>() : new HashMap<>(metadata);
        if (severity != null) {
            data.put("severity", severity);
        }
        event.setMetadata(data);
        return event;
    }
}
