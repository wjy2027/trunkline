package org.unreal.modelrouter.auth.security.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.unreal.modelrouter.common.dto.AuditEvent;
import org.unreal.modelrouter.common.dto.AuditEventType;
import org.unreal.modelrouter.persistence.jpa.entity.SecurityAuditEventEntity;
import org.unreal.modelrouter.persistence.jpa.entity.SecurityAuditEventEntity.RiskLevel;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 审计实体转换器
 * 负责Entity和DTO之间的转换
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuditEntityMapper {

    private final ObjectMapper objectMapper;

    /**
     * Entity转AuditEvent DTO
     */
    public AuditEvent entityToDto(final SecurityAuditEventEntity entity) {
        AuditEvent dto = new AuditEvent();
        dto.setId(entity.getEventId());
        dto.setType(entity.getEventType());
        dto.setUserId(entity.getUserId());
        dto.setResourceId(entity.getResourceId());
        dto.setAction(entity.getAction());
        dto.setDetails(entity.getDetails());
        dto.setIpAddress(entity.getClientIp());
        dto.setUserAgent(entity.getUserAgent());
        dto.setSuccess(entity.getSuccess());
        dto.setTimestamp(entity.getTimestamp());
        dto.setMetadata(parseJson(entity.getMetadata()));
        return dto;
    }

    /**
     * AuditEvent DTO转Entity
     */
    public SecurityAuditEventEntity dtoToEntity(final AuditEvent dto) {
        return SecurityAuditEventEntity.builder()
                .eventId(dto.getId() != null ? dto.getId() : UUID.randomUUID().toString())
                .eventType(dto.getType())
                .userId(dto.getUserId())
                .resourceId(dto.getResourceId())
                .clientIp(dto.getIpAddress())
                .userAgent(dto.getUserAgent())
                .action(dto.getAction())
                .details(dto.getDetails())
                .success(dto.isSuccess())
                .metadata(toJson(dto.getMetadata()))
                .timestamp(dto.getTimestamp() != null ? dto.getTimestamp() : LocalDateTime.now())
                .build();
    }

    /**
     * Entity转SecurityAuditEvent
     */
    public SecurityAuditEvent entityToSecurityEvent(final SecurityAuditEventEntity entity) {
        return SecurityAuditEvent.builder()
                .eventId(entity.getEventId())
                .eventType(entity.getEventType().name())
                .userId(entity.getUserId())
                .clientIp(entity.getClientIp())
                .userAgent(entity.getUserAgent())
                .timestamp(entity.getTimestamp())
                .resource(entity.getResource())
                .action(entity.getAction())
                .success(entity.getSuccess())
                .failureReason(entity.getFailureReason())
                .details(entity.getDetails())
                .additionalData(parseJson(entity.getMetadata()))
                .requestId(entity.getRequestId())
                .sessionId(entity.getSessionId())
                .build();
    }

    /**
     * SecurityAuditEvent转Entity
     *
     * <p>v0.5.0 修复：eventType 字符串无法映射到枚举时，此前静默回落
     * {@link AuditEventType#SYSTEM_MAINTENANCE} 且 metadata 不留痕——注入命中
     * （INJECTION_DETECTION）与响应脱敏（RESPONSE_SANITIZATION）因此以「系统维护」
     * 类型失真落库、且库内无法回溯。现回落分支在 metadata 注入 {@code rawEventType}
     * 留痕（对齐 {@code auditSecurityEvent} 通道的既有设计），仅回落时注入，
     * 正常事件 metadata 不受影响（B1 canonicalJson 结构不变）。</p>
     */
    public SecurityAuditEventEntity securityEventToEntity(final SecurityAuditEvent event) {
        final String rawType = event.getEventType();
        final AuditEventType resolved = resolveEventType(rawType);
        final Map<String, Object> metadata = event.getAdditionalData() == null
                ? new HashMap<>()
                : new HashMap<>(event.getAdditionalData());
        if (resolved == null) {
            metadata.put(RAW_EVENT_TYPE_KEY, rawType == null ? "" : rawType);
        }
        return SecurityAuditEventEntity.builder()
                .eventId(event.getEventId() != null ? event.getEventId() : UUID.randomUUID().toString())
                .eventType(resolved != null ? resolved : AuditEventType.SYSTEM_MAINTENANCE)
                .userId(event.getUserId())
                .clientIp(event.getClientIp())
                .userAgent(event.getUserAgent())
                .timestamp(event.getTimestamp() != null ? event.getTimestamp() : LocalDateTime.now())
                .resource(event.getResource())
                .action(event.getAction())
                .success(event.isSuccess())
                .failureReason(event.getFailureReason())
                // #1186：recordEvent 通道此前丢 details，落库恒空
                .details(event.getDetails())
                .metadata(toJson(metadata))
                .requestId(event.getRequestId())
                .sessionId(event.getSessionId())
                .build();
    }

    /** metadata 中回落留痕键名（与 auditSecurityEvent 通道一致）。 */
    public static final String RAW_EVENT_TYPE_KEY = "rawEventType";

    /**
     * 解析事件类型；无法映射返回 null（由调用方决定回落语义）。
     */
    public AuditEventType resolveEventType(final String eventType) {
        try {
            return AuditEventType.valueOf(eventType);
        } catch (IllegalArgumentException | NullPointerException e) {
            return null;
        }
    }

    /**
     * 解析事件类型（既有公开语义保持：失败回落 SYSTEM_MAINTENANCE 并告警日志）
     */
    public AuditEventType parseEventType(final String eventType) {
        final AuditEventType resolved = resolveEventType(eventType);
        if (resolved == null) {
            log.warn("无法解析事件类型: {}, 使用默认值", eventType);
            return AuditEventType.SYSTEM_MAINTENANCE;
        }
        return resolved;
    }

    /**
     * 确定风险级别
     */
    public RiskLevel determineRiskLevel(final AuditEventType type, final Boolean success) {
        if (type == null) return RiskLevel.LOW;
        if (success != null && !success) {
            if (type == AuditEventType.SECURITY_ALERT) return RiskLevel.CRITICAL;
            if (type == AuditEventType.SUSPICIOUS_ACTIVITY) return RiskLevel.HIGH;
            if (type == AuditEventType.AUTHORIZATION_FAILED) return RiskLevel.MEDIUM;
            return RiskLevel.LOW;
        }
        if (type == AuditEventType.JWT_TOKEN_REVOKED || type == AuditEventType.API_KEY_REVOKED) {
            return RiskLevel.MEDIUM;
        }
        // #10 被遗忘权擦除属高敏合规操作，显式归 MEDIUM（不被默判为 SYSTEM/低风险）
        if (type == AuditEventType.DATA_ERASURE) {
            return RiskLevel.MEDIUM;
        }
        return RiskLevel.LOW;
    }

    /**
     * Map转JSON字符串
     */
    public String toJson(final Map<String, Object> map) {
        if (map == null || map.isEmpty()) return null;
        try {
            return objectMapper.writeValueAsString(map);
        } catch (JsonProcessingException e) {
            log.error("JSON序列化失败", e);
            return null;
        }
    }

    /**
     * JSON字符串转Map
     */
    public Map<String, Object> parseJson(final String json) {
        if (json == null || json.isEmpty()) return new HashMap<>();
        try {
            return objectMapper.readValue(json, Map.class);
        } catch (JsonProcessingException e) {
            log.error("JSON解析失败", e);
            return new HashMap<>();
        }
    }
}
