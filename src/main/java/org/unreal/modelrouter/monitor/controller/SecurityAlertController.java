/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.monitor.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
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

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * OSS 告警中心查询面（v0.3.0 V0-1 列表 / V0-2 状态闭环）。
 *
 * <p>数据源是既有的 {@code SECURITY_ALERT} 审计行，零新表、零迁移、不改审计结构。
 * {@code AuditEventQuery.action} 当前未透传到仓储，且 severity / alertType 存在 JSON
 * metadata 中，因此本版采用「有上限抓取（最多 1000 条）+ 内存过滤 + 客户端分页」，
 * 不提供伪精确的数据库分页。</p>
 *
 * <p>S1 已拍板维持可见：SLA 只读机器主体可 GET 本列表。返回字段由 {@link AlertItem}
 * 白名单冻结，禁止加入正文 / userId / 明文 IP / tenantId。</p>
 *
 * @author Trunkline Team
 */
@RestController
@RequestMapping("/api/monitoring/alerts")
@RequiredArgsConstructor
public class SecurityAlertController {

    private static final int FETCH_SIZE = 100;
    private static final int MAX_PAGES = 10;
    private static final int CAP = FETCH_SIZE * MAX_PAGES;
    private static final String ALL = "ALL";
    private static final String SOURCE = "SECURITY_ALERT";
    private static final String UNKNOWN = "UNKNOWN";
    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    /**
     * 告警中心抓取的事件类型集（v0.5.0 扩展）：除既有 SECURITY_ALERT 外，
     * 纳入 G10 注入检测、响应脱敏与输出扫描命中——三者 V22 起可落库，
     * 此前 INJECTION/RESPONSE 两类经 parseEventType 失真回落 SYSTEM_MAINTENANCE，
     * 本表不可能存在其正确类型行，故扩充集合不影响既有行为。
     */
    private static final List<AuditEventType> QUERY_EVENT_TYPES = List.of(
            AuditEventType.SECURITY_ALERT,
            AuditEventType.INJECTION_DETECTION,
            AuditEventType.RESPONSE_SANITIZATION,
            AuditEventType.OUTPUT_MODERATION_HIT);

    private static final Map<AuditEventType, String> SCAN_TITLES = Map.of(
            AuditEventType.INJECTION_DETECTION, "注入特征命中",
            AuditEventType.RESPONSE_SANITIZATION, "响应脱敏处理",
            AuditEventType.OUTPUT_MODERATION_HIT, "输出扫描命中");

    private final ExtendedSecurityAuditService extendedAuditService;
    private final AlertStateService alertStateService;

    /**
     * 查询安全告警列表。
     *
     * <p>一次读取整张状态表做 left-join；默认隐藏 RESOLVED 与静默未到期条目，
     * {@code includeHandled=true} 看全量。</p>
     *
     * @param startTime      起始时间，缺省为结束时间前 7 天
     * @param endTime        结束时间，缺省为当前时间
     * @param severity       级别过滤，ALL 表示不过滤
     * @param alertType      告警类型过滤，ALL 表示不过滤
     * @param includeHandled 是否包含已处理（RESOLVED / 静默未到期）告警
     * @param page           客户端页号，从 0 开始
     * @param size           每页条数，钳制到 [1,100]
     * @return 告警列表响应
     */
    @GetMapping
    public Mono<RouterResponse<AlertListResponse>> list(
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) final LocalDateTime startTime,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) final LocalDateTime endTime,
            @RequestParam(required = false, defaultValue = ALL) final String severity,
            @RequestParam(required = false, defaultValue = ALL) final String alertType,
            @RequestParam(defaultValue = "false") final boolean includeHandled,
            @RequestParam(defaultValue = "0") final int page,
            @RequestParam(defaultValue = "20") final int size) {

        final LocalDateTime finalEnd = endTime != null ? endTime : LocalDateTime.now();
        final LocalDateTime finalStart = startTime != null ? startTime : finalEnd.minusDays(7);
        final int safePage = Math.max(0, page);
        final int safeSize = Math.max(1, Math.min(size, FETCH_SIZE));
        final String finalSeverity = normalizeFilter(severity);
        final String finalAlertType = normalizeFilter(alertType);

        return Flux.range(0, MAX_PAGES)
                .concatMap(pageIndex -> extendedAuditService.findAuditEvents(
                        buildQuery(finalStart, finalEnd, pageIndex, FETCH_SIZE)))
                .take(CAP)
                .collectList()
                .zipWith(alertStateService.getAll())
                .map(tuple -> buildResponse(tuple.getT1(), tuple.getT2(),
                        finalSeverity, finalAlertType, includeHandled, safePage, safeSize));
    }

    /**
     * 标记告警处理状态（ACK / MUTED / RESOLVED）。
     *
     * <p>操作人从认证主体 {@code getName()} 取（JwtPrincipal.getName() 即 token subject），
     * 不信任请求体自报。非法 status / 过期 muteUntil 返回 400。</p>
     *
     * @param eventId      告警事件 ID
     * @param request      状态请求体 {status, muteUntil}
     * @param authentication 认证主体
     * @return 成功响应
     */
    @PutMapping("/{eventId}/state")
    public Mono<RouterResponse<Void>> markState(
            @PathVariable final String eventId,
            @RequestBody(required = false) final Map<String, Object> request,
            final Authentication authentication) {

        if (request == null) {
            return Mono.error(ApiException.of("INVALID_REQUEST", "缺少状态请求体"));
        }
        final String status = asString(request.get("status"));
        if (status == null
                || !(AlertStateService.STATUS_ACK.equals(status)
                || AlertStateService.STATUS_MUTED.equals(status)
                || AlertStateService.STATUS_RESOLVED.equals(status))) {
            return Mono.error(ApiException.of("INVALID_STATUS", "status 必须是 ACK / MUTED / RESOLVED"));
        }

        LocalDateTime muteUntil = null;
        final String rawUntil = asString(request.get("muteUntil"));
        if (rawUntil != null && !rawUntil.isBlank()) {
            try {
                muteUntil = LocalDateTime.parse(rawUntil, FORMATTER);
            } catch (final DateTimeParseException e) {
                return Mono.error(ApiException.of("INVALID_MUTE_UNTIL", "muteUntil 必须是 ISO 本地日期时间"));
            }
            if (!muteUntil.isAfter(LocalDateTime.now())) {
                return Mono.error(ApiException.of("INVALID_MUTE_UNTIL", "muteUntil 必须晚于当前时间"));
            }
        }

        final String operator = resolveOperator(authentication);
        return alertStateService.mark(eventId, status, operator, muteUntil)
                .thenReturn(RouterResponse.success());
    }

    private static String resolveOperator(final Authentication authentication) {
        if (authentication == null || authentication.getName() == null
                || authentication.getName().isBlank()) {
            return "unknown";
        }
        return authentication.getName();
    }

    private static AuditEventQuery buildQuery(final LocalDateTime startTime,
                                              final LocalDateTime endTime,
                                              final int page, final int size) {
        final AuditEventQuery query = new AuditEventQuery();
        query.setStartTime(startTime);
        query.setEndTime(endTime);
        query.setEventTypes(QUERY_EVENT_TYPES);
        query.setPage(page);
        query.setSize(size);
        query.setSortBy("timestamp");
        query.setSortDirection("DESC");
        return query;
    }

    private static RouterResponse<AlertListResponse> buildResponse(
            final List<AuditEvent> scanned, final Map<String, Object> state,
            final String severity, final String alertType, final boolean includeHandled,
            final int page, final int size) {
        final LocalDateTime now = LocalDateTime.now();
        final List<AlertItem> filtered = scanned.stream()
                .map(event -> toAlertItem(event, state))
                .filter(item -> matches(item, severity, alertType))
                .filter(item -> includeHandled
                        || AlertStateService.isVisible(state.get(item.getEventId()), now))
                .collect(Collectors.toList());

        final int fromIndex = Math.min(page * size, filtered.size());
        final int toIndex = Math.min(fromIndex + size, filtered.size());
        final AlertListResponse response = AlertListResponse.builder()
                .items(filtered.subList(fromIndex, toIndex))
                .totalElements(filtered.size())
                .scanned(scanned.size())
                .truncated(scanned.size() == CAP)
                .page(page)
                .size(size)
                .build();
        return RouterResponse.success(response);
    }

    private static boolean matches(final AlertItem item, final String severity, final String alertType) {
        if (!ALL.equals(severity) && !severity.equals(item.getSeverity())) {
            return false;
        }
        return ALL.equals(alertType) || alertType.equals(item.getAlertType());
    }

    private static String normalizeFilter(final String value) {
        if (value == null || value.trim().isEmpty()) {
            return ALL;
        }
        final String normalized = value.trim().toUpperCase(Locale.ROOT);
        return ALL.equals(normalized) ? ALL : normalized;
    }

    private static AlertItem toAlertItem(final AuditEvent event, final Map<String, Object> state) {
        final Map<String, Object> metadata = event.getMetadata() == null
                ? Collections.<String, Object>emptyMap() : event.getMetadata();
        final String title = SCAN_TITLES.get(event.getType());
        if (title != null) {
            return toScanAlertItem(event, title, metadata, state);
        }
        final String severity = normalizeSeverity(metadata.get("severity"));
        return AlertItem.builder()
                .eventId(event.getId())
                .alertType(event.getAction())
                .title(asString(metadata.get("title")))
                .description(asString(metadata.get("description")))
                .severity(severity)
                .clientIp(asString(metadata.get("clientIp")))
                .threshold(asString(metadata.get("threshold")))
                .timestamp(event.getTimestamp())
                .status(AlertStateService.statusOf(state.get(event.getId())))
                .source(SOURCE)
                .build();
    }

    /**
     * 注入/脱敏/输出扫描命中行转告警项（v0.5.0）。
     *
     * <p>alertType 用事件类型名（前端按档筛选）；severity 按 action 推导——
     * BLOCK（默认拦截）为 HIGH，LOG/灰度为 MEDIUM；title/description 从
     * metadata 的 rules/categories 等键构造（这三类事件 metadata 无 title/description 键）。</p>
     */
    private static AlertItem toScanAlertItem(final AuditEvent event, final String title,
                                             final Map<String, Object> metadata,
                                             final Map<String, Object> state) {
        final String action = event.getAction() == null ? "" : event.getAction();
        final boolean blocking = "BLOCK".equals(action);
        final String rules = asString(metadata.get("rules"));
        final String categories = asString(metadata.get("categories"));
        final StringBuilder description = new StringBuilder();
        if (rules != null) {
            description.append("命中规则: ").append(rules);
        }
        if (categories != null) {
            if (description.length() > 0) {
                description.append("；");
            }
            description.append("类别: ").append(categories);
        }
        final String resource = event.getResourceId();
        if (resource != null && !resource.isBlank()) {
            if (description.length() > 0) {
                description.append("；");
            }
            description.append("路径: ").append(resource);
        }
        return AlertItem.builder()
                .eventId(event.getId())
                .alertType(event.getType().name())
                .title(title)
                .description(description.length() > 0 ? description.toString() : null)
                .severity(blocking ? "HIGH" : "MEDIUM")
                .clientIp(event.getIpAddress())
                .timestamp(event.getTimestamp())
                .status(AlertStateService.statusOf(state.get(event.getId())))
                .source(SOURCE)
                .build();
    }

    private static String normalizeSeverity(final Object value) {
        final String text = asString(value);
        return text == null || text.trim().isEmpty() ? UNKNOWN : text.trim().toUpperCase(Locale.ROOT);
    }

    private static String asString(final Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
