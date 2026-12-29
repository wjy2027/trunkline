package org.unreal.modelrouter.auth.security.output;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.auth.security.injection.InjectionRule;
import org.unreal.modelrouter.auth.security.injection.InjectionRuleEngine;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.common.dto.AuditEventType;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 输出安全扫描判定组件（W3，v0.5.0）。
 *
 * <p>纯本地正则判定，复用 G10 的 {@link InjectionRuleEngine} 规则面——同步、
 * 无 IO，满足 {@code ModerationProvider.OutputSession}「本地、无阻塞、无外部 IO」
 * 契约。审计事件经 {@code ObjectProvider} 可选依赖 fire-and-forget 写入，
 * 失败不影响主链路（与 G10 同哲学：fail-open，安全组件不做可用性单点）。</p>
 *
 * <p><b>诚实边界</b>：方案 W3 原计划同时复用 {@code SanitizationRuleEngine}
 * 脱敏规则面，但该引擎是 Mono 异步接口、会话契约禁阻塞（Netty event loop），
 * 一期收窄为注入规则面；脱敏规则面接入列为后续项。</p>
 *
 * @author Trunkline Team
 */
@Slf4j
@Component
public class OutputScanService {

    private final OutputModerationProperties properties;
    private final InjectionRuleEngine ruleEngine;
    /** 可选依赖：migrate-only 等受限 profile 下审计 bean 缺席时只判定不审计 */
    private final ObjectProvider<SecurityAuditService> auditServiceProvider;

    public OutputScanService(final OutputModerationProperties properties,
                             final InjectionRuleEngine ruleEngine,
                             @Qualifier("enhancedSecurityAuditService")
                             final ObjectProvider<SecurityAuditService> auditServiceProvider) {
        this.properties = properties;
        this.ruleEngine = ruleEngine;
        this.auditServiceProvider = auditServiceProvider;
    }

    /** 总开关是否打开（关闭时判定与审计全部短路，零开销）。 */
    public boolean isEnabled() {
        return properties.isEnabled();
    }

    public OutputModerationProperties.DetectionAction getAction() {
        return properties.getAction();
    }

    public int getWindowChars() {
        return properties.getScanWindowChars();
    }

    /**
     * 纯本地判定：返回文本命中的注入规则（fail-open：引擎异常返回空）。
     *
     * @param text 待审文本（不得为 null）
     * @return 命中规则列表；关闭 / 异常 / 未命中返回空列表
     */
    public List<InjectionRule> match(final String text) {
        if (!properties.isEnabled() || text == null || text.isEmpty()) {
            return Collections.emptyList();
        }
        try {
            final List<InjectionRule> hits = ruleEngine.match(text);
            return hits == null ? Collections.emptyList() : hits;
        } catch (Exception e) {
            log.warn("[输出扫描] 判定异常（fail-open 放行）: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * 记录输出扫描命中审计（fire-and-forget，失败只告警不影响主链路）。
     *
     * @param hits      命中规则（只取 id 与 category 进 metadata，不带待审原文）
     * @param model     模型名（可为 null）
     * @param username  调用者用户名（可为 null）
     * @param action    审计动作（BLOCK / LOG）
     */
    public void recordAudit(final List<InjectionRule> hits, final String model,
                            final String username, final String action) {
        if (hits == null || hits.isEmpty()) {
            return;
        }
        try {
            final SecurityAuditService auditService = auditServiceProvider.getIfAvailable();
            if (auditService == null) {
                log.debug("[输出扫描] 审计服务不可用（受限 profile），跳过审计事件");
                return;
            }
            final String matchedIds = hits.stream()
                    .map(InjectionRule::getId).distinct().collect(Collectors.joining(","));
            final String categories = hits.stream()
                    .map(InjectionRule::getCategory).distinct().collect(Collectors.joining(","));
            final SecurityAuditEvent event = SecurityAuditEvent.builder()
                    .eventId(UUID.randomUUID().toString())
                    .eventType(AuditEventType.OUTPUT_MODERATION_HIT.name())
                    .userId(username)
                    .timestamp(LocalDateTime.now())
                    .resource(model == null ? "output-moderation" : model)
                    .action(action)
                    .success(false)
                    .failureReason("matched-rules=" + matchedIds)
                    .additionalData(Map.of("rules", matchedIds, "categories", categories))
                    .build();
            auditService.recordEvent(event).subscribe(
                    unused -> { },
                    error -> log.warn("[输出扫描] 审计事件写入失败（不影响主链路）: {}", error.getMessage()));
        } catch (Exception e) {
            log.warn("[输出扫描] 审计事件构造失败（不影响主链路）: {}", e.getMessage());
        }
    }
}
