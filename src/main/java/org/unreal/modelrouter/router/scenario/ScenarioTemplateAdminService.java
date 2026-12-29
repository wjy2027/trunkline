/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.router.scenario;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;
import org.unreal.modelrouter.auth.security.audit.SecurityAuditService;
import org.unreal.modelrouter.auth.security.model.SecurityAuditEvent;
import org.unreal.modelrouter.common.dto.AuditEventType;
import org.unreal.modelrouter.persistence.jpa.entity.ScenarioTemplateEntity;
import org.unreal.modelrouter.persistence.jpa.repository.ScenarioTemplateRepository;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 场景模板库管理：CRUD + 种子补种 + 审计 + 事务提交后广播（T3b，v2.1 方案）。
 *
 * @author Trunkline Team
 */
@Service
public class ScenarioTemplateAdminService implements ApplicationRunner {

    private static final Logger logger = LoggerFactory.getLogger(ScenarioTemplateAdminService.class);
    private static final TypeReference<List<String>> LIST_STRINGS = new TypeReference<>() { };
    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    private final ScenarioTemplateRepository repository;
    private final ObjectMapper objectMapper;
    private final CompositeTemplateProvider compositeProvider;
    private final SecurityAuditService auditService;

    public ScenarioTemplateAdminService(final ScenarioTemplateRepository repository,
                                        final ObjectMapper objectMapper,
                                        final CompositeTemplateProvider compositeProvider,
                                        final SecurityAuditService auditService) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.compositeProvider = compositeProvider;
        this.auditService = auditService;
    }

    @Override
    public void run(final ApplicationArguments args) {
        logger.info("模板种子启动补种完成：新增 {} 条", syncBuiltin());
    }

    public List<TemplateAdminView> listAllForAdmin() {
        final List<TemplateAdminView> list = new ArrayList<>();
        for (ScenarioTemplateEntity e : repository.findAllByOrderByIdAsc()) {
            list.add(toView(e));
        }
        return list;
    }

    /** 校验：selection.useCases 必须是字符串数组，rules 结构非空字段基本合法（防死规则）。 */
    private void validate(final TemplateUpsertRequest request) {
        if (request.getSelection() == null || request.getSelection().getUseCases() == null
                || request.getSelection().getUseCases().stream().anyMatch(s -> s == null || s.isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "selection.useCases 必须为非空字符串数组");
        }
        if (request.getRules() != null) {
            for (ScenarioTemplate.RuleSpec rule : request.getRules()) {
                if (rule == null || rule.getConditions() == null || rule.getActions() == null) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "rules[] 结构非法（conditions/actions 必填）");
                }
                for (ScenarioTemplate.ConditionSpec c : rule.getConditions()) {
                    if (c == null || c.getType() == null || c.getOperator() == null) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                                "rules[].conditions[] 结构非法（type/operator 必填）");
                    }
                }
                for (ScenarioTemplate.ActionSpec a : rule.getActions()) {
                    if (a == null || a.getType() == null) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                                "rules[].actions[] 结构非法（type 必填）");
                    }
                }
            }
        }
    }

    @Transactional
    public TemplateAdminView save(final TemplateUpsertRequest request, final String operator) {
        final String id = requireText(request.getId(), "id");
        validate(request);
        final Optional<ScenarioTemplateEntity> existing = repository.findByIdIgnoreCase(id);
        final ScenarioTemplateEntity entity = existing.orElseGet(ScenarioTemplateEntity::new);
        if (existing.isPresent() && request.getVersion() != null
                && !request.getVersion().equals(existing.get().getVersion())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "模板版本冲突，请刷新后重试: " + id);
        }
        final List<String> useCases = request.getSelection().getUseCases(); // 冗余列以 selection 为准
        entity.setId(id);
        entity.setName(request.getName());
        entity.setDescription(request.getDescription());
        entity.setUseCases(writeList(useCases));
        entity.setSelectionJson(writeJson(request.getSelection()));
        entity.setPoolJson(writeJson(request.getPool()));
        entity.setRulesJson(writeJson(request.getRules()));
        entity.setCacheJson(writeJson(request.getCache())); // V23：cache 段随三段同构入库
        entity.setSource("persisted"); // 服务端裁决
        entity.setReason(request.getReason());
        entity.setVersion(existing.map(e -> e.getVersion() == null ? 0L : e.getVersion() + 1).orElse(0L));
        entity.setEnabled(true);
        entity.setUpdatedAt(LocalDateTime.now());
        final ScenarioTemplateEntity saved = repository.saveAndFlush(entity);
        afterCommitRefresh("SCENARIO_TEMPLATE_SAVE", id, operator);
        return toView(saved);
    }

    @Transactional
    public void delete(final String id, final String reason, final String operator) {
        requireText(reason, "reason");
        final ScenarioTemplateEntity entity = repository.findByIdIgnoreCase(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "模板不存在: " + id));
        entity.setEnabled(false);
        entity.setReason(reason);
        entity.setVersion(entity.getVersion() == null ? 1L : entity.getVersion() + 1);
        entity.setUpdatedAt(LocalDateTime.now());
        repository.saveAndFlush(entity);
        afterCommitRefresh("SCENARIO_TEMPLATE_DELETE", id, operator);
    }

    @Transactional
    public int syncBuiltin() {
        int added = 0;
        for (ScenarioTemplate t : compositeProvider.builtinTemplates()) {
            if (repository.findByIdIgnoreCase(t.getId()).isPresent()) {
                continue;
            }
            final ScenarioTemplateEntity e = new ScenarioTemplateEntity();
            e.setId(t.getId());
            e.setName(t.getName());
            e.setDescription(t.getDescription());
            e.setUseCases(writeList(t.getSelection() == null ? List.of() : t.getSelection().getUseCases()));
            e.setSelectionJson(writeJson(t.getSelection()));
            e.setPoolJson(writeJson(t.getPool()));
            e.setRulesJson(writeJson(t.getRules()));
            e.setCacheJson(writeJson(t.getCache())); // V23：种子补种写入 cache 段
            e.setSource("builtin");
            e.setReason("内置模板种子补种");
            e.setVersion(0L);
            e.setEnabled(true);
            e.setUpdatedAt(LocalDateTime.now());
            repository.save(e);
            added++;
        }
        if (added > 0) {
            afterCommitRefresh("SCENARIO_TEMPLATE_SYNC", "builtin", "system");
        }
        return added;
    }

    public Map<String, Object> refresh() {
        compositeProvider.clearDbSnapshot();
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("count", compositeProvider.list().size());
        result.put("at", LocalDateTime.now().format(FORMATTER));
        audit("SCENARIO_TEMPLATE_REFRESH", "refresh", "system");
        return result;
    }

    private TemplateAdminView toView(final ScenarioTemplateEntity e) {
        final TemplateAdminView v = new TemplateAdminView();
        v.setId(e.getId());
        v.setName(e.getName());
        v.setDescription(e.getDescription());
        v.setUseCases(readList(e.getUseCases()));
        v.setSelection(read(e.getSelectionJson(), ScenarioTemplate.Selection.class, new ScenarioTemplate.Selection()));
        v.setPool(read(e.getPoolJson(), ScenarioTemplate.PoolSpec.class, null));
        v.setRules(readRules(e.getRulesJson()));
        v.setCache(read(e.getCacheJson(), ScenarioTemplate.CacheSpec.class, null)); // V23：读回 cache 段
        v.setSource(e.getSource());
        v.setReason(e.getReason());
        v.setVersion(e.getVersion());
        v.setEnabled(e.getEnabled());
        v.setUpdatedAt(e.getUpdatedAt());
        return v;
    }

    private <T> T read(final String json, final Class<T> type, final T fallback) {
        if (json == null || json.isBlank()) {
            return fallback;
        }
        try {
            return objectMapper.readValue(json, type);
        } catch (Exception e) {
            return fallback;
        }
    }

    private List<String> readList(final String json) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return objectMapper.readValue(json, LIST_STRINGS);
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private List<ScenarioTemplate.RuleSpec> readRules(final String json) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<ScenarioTemplate.RuleSpec>>() { });
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private String writeList(final List<String> list) {
        try {
            return objectMapper.writeValueAsString(list == null ? List.of() : list);
        } catch (JsonProcessingException e) {
            return "[]";
        }
    }

    private String writeJson(final Object value) {
        try {
            return objectMapper.writeValueAsString(value == null ? "" : value);
        } catch (JsonProcessingException e) {
            return "{}";
        }
    }

    private static String requireText(final String value, final String name) {
        if (value == null || value.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, name + " 不能为空");
        }
        return value.trim();
    }

    private void afterCommitRefresh(final String action, final String id, final String operator) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    compositeProvider.clearDbSnapshot();
                    compositeProvider.publishChanged();
                    audit(action, id, operator);
                }
            });
        } else {
            compositeProvider.clearDbSnapshot();
            compositeProvider.publishChanged();
            audit(action, id, operator);
        }
    }

    private void audit(final String action, final String id, final String operator) {
        final Map<String, Object> data = new LinkedHashMap<>();
        data.put("eventId", UUID.randomUUID().toString());
        data.put("operator", operator == null ? "system" : operator);
        data.put("at", LocalDateTime.now().format(FORMATTER));
        final SecurityAuditEvent event = SecurityAuditEvent.builder()
                .eventId(UUID.randomUUID().toString())
                .eventType(AuditEventType.SYSTEM_MAINTENANCE.name())
                .action(action)
                .details("模板管理变更: " + id)
                .success(true)
                .timestamp(LocalDateTime.now())
                .additionalData(data)
                .build();
        auditService.recordEvent(event)
                .onErrorResume(e -> {
                    logger.warn("模板审计留痕失败（不影响主流程）: {}", e.getMessage());
                    return Mono.empty();
                })
                .subscribe();
    }
}
