/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.router.scenario;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.unreal.modelrouter.persistence.jpa.entity.ScenarioTemplateEntity;
import org.unreal.modelrouter.persistence.jpa.repository.ScenarioTemplateRepository;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * DB 场景模板数据源（V19 表为事实源）：普通类、非 bean，由 CompositeTemplateProvider 构造持有。
 *
 * @author Trunkline Team
 */
public class DbTemplateProvider {

    private static final Logger logger = LoggerFactory.getLogger(DbTemplateProvider.class);
    private static final long TTL_MS = 30_000L;

    private final ScenarioTemplateRepository repository;
    private final ObjectMapper objectMapper;
    private volatile List<ScenarioTemplate> snapshot;
    private volatile long snapshotAt;
    private volatile boolean lastLoadFailed;

    public DbTemplateProvider(final ScenarioTemplateRepository repository, final ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.snapshot = Collections.emptyList();
        this.snapshotAt = 0L;
    }

    public List<ScenarioTemplate> load() {
        final long now = System.currentTimeMillis();
        List<ScenarioTemplate> current = snapshot;
        if (current != null && now - snapshotAt < TTL_MS) {
            return current;
        }
        synchronized (this) {
            if (current != null && System.currentTimeMillis() - snapshotAt < TTL_MS) {
                return current;
            }
            try {
                final List<ScenarioTemplate> loaded = new ArrayList<>();
                for (ScenarioTemplateEntity e : repository.findAllByEnabledTrue()) {
                    loaded.add(toModel(e));
                }
                current = Collections.unmodifiableList(loaded);
                snapshot = current;
                snapshotAt = System.currentTimeMillis();
                lastLoadFailed = false;
            } catch (Exception e) {
                lastLoadFailed = true;
                logger.warn("场景模板库读取失败，沿用最后快照（{} 条）: {}",
                        current == null ? 0 : current.size(), e.getMessage());
            }
        }
        return current == null ? Collections.emptyList() : current;
    }

    public void clearSnapshot() {
        snapshotAt = 0L;
    }

    public boolean isLastLoadFailed() {
        return lastLoadFailed;
    }

    private ScenarioTemplate toModel(final ScenarioTemplateEntity e) {
        final ScenarioTemplate t = new ScenarioTemplate();
        t.setId(e.getId());
        t.setName(e.getName());
        t.setDescription(e.getDescription());
        t.setSelection(read(e.getSelectionJson(), ScenarioTemplate.Selection.class, new ScenarioTemplate.Selection()));
        t.setPool(read(e.getPoolJson(), ScenarioTemplate.PoolSpec.class, null));
        final List<ScenarioTemplate.RuleSpec> rules = readList(e.getRulesJson());
        t.setRules(rules);
        // V23（v0.5.0 W4.2）：cache 段随库往返，缺列/空值按「无 cache 段」处理
        t.setCache(read(e.getCacheJson(), ScenarioTemplate.CacheSpec.class, null));
        // use_cases 列为 selection.useCases 的冗余索引：以 selection 为准回填，防双份漂移
        final List<String> useCases = t.getSelection().getUseCases();
        t.setUseCases(useCases == null ? Collections.emptyList() : useCases);
        return t;
    }

    private <T> T read(final String json, final Class<T> type, final T fallback) {
        if (json == null || json.isBlank()) {
            return fallback;
        }
        try {
            return objectMapper.readValue(json, type);
        } catch (Exception e) {
            logger.warn("模板 JSON 列解析失败（按缺省处理）: {}", e.getMessage());
            return fallback;
        }
    }

    private List<ScenarioTemplate.RuleSpec> readList(final String json) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<ScenarioTemplate.RuleSpec>>() { });
        } catch (Exception e) {
            logger.warn("模板 rules_json 解析失败（按空规则处理）: {}", e.getMessage());
            return new ArrayList<>();
        }
    }
}
