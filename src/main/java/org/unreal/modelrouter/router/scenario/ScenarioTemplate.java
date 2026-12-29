/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.router.scenario;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 一键虚拟模型场景模板（v0.2.0）。
 *
 * <p>每个模板 = 用途（useCases）+ 选模策略（selection）+ 池策略（pool）+
 * 规则条件/动作（rules）。条件与动作里的占位符（如 {@code ${poolName.chat}}、
 * {@code ${modelName.chat}}）由 {@link ScenarioTemplateService} 在 apply 时注入
 * 真实池名/实例名——规则模板里的硬编码示例值绝不能原样落库。</p>
 *
 * @author Trunkline Team
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public final class ScenarioTemplate {

    private String id;
    private String name;
    private String description;
    private List<String> useCases = new ArrayList<>();
    private Selection selection = new Selection();
    private PoolSpec pool;
    private List<RuleSpec> rules = new ArrayList<>();
    /** 可选缓存段（W4.2，v0.5.0）：JSON 加字段向后兼容，缺段不动任何缓存配置。 */
    private CacheSpec cache;

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class Selection {
        private List<String> useCases = new ArrayList<>();
        private List<String> serviceTypes = new ArrayList<>();
        private List<String> prefer = new ArrayList<>();
        private String maxLatency = "";
        private String fallback = "first-available";

        public List<String> getUseCases() {
            return useCases;
        }

        public void setUseCases(final List<String> useCases) {
            this.useCases = useCases != null ? useCases : new ArrayList<>();
        }

        public List<String> getServiceTypes() {
            return serviceTypes;
        }

        public void setServiceTypes(final List<String> serviceTypes) {
            this.serviceTypes = serviceTypes != null ? serviceTypes : new ArrayList<>();
        }

        public List<String> getPrefer() {
            return prefer;
        }

        public void setPrefer(final List<String> prefer) {
            this.prefer = prefer != null ? prefer : new ArrayList<>();
        }

        public String getMaxLatency() {
            return maxLatency;
        }

        public void setMaxLatency(final String maxLatency) {
            this.maxLatency = maxLatency != null ? maxLatency : "";
        }

        public String getFallback() {
            return fallback;
        }

        public void setFallback(final String fallback) {
            this.fallback = fallback != null && !fallback.isBlank() ? fallback : "first-available";
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class PoolSpec {
        private String strategy = "weighted-random";
        private String namePattern = "scenario-${id}-${serviceType}";

        public String getStrategy() {
            return strategy;
        }

        public void setStrategy(final String strategy) {
            this.strategy = strategy != null && !strategy.isBlank() ? strategy : "weighted-random";
        }

        public String getNamePattern() {
            return namePattern;
        }

        public void setNamePattern(final String namePattern) {
            this.namePattern = namePattern != null && !namePattern.isBlank()
                    ? namePattern : "scenario-${id}-${serviceType}";
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class RuleSpec {
        private String name;
        private String description;
        private int priority;
        private List<ConditionSpec> conditions = new ArrayList<>();
        private List<ActionSpec> actions = new ArrayList<>();

        public String getName() {
            return name;
        }

        public void setName(final String name) {
            this.name = name;
        }

        public String getDescription() {
            return description;
        }

        public void setDescription(final String description) {
            this.description = description;
        }

        public int getPriority() {
            return priority;
        }

        public void setPriority(final int priority) {
            this.priority = priority;
        }

        public List<ConditionSpec> getConditions() {
            return conditions;
        }

        public void setConditions(final List<ConditionSpec> conditions) {
            this.conditions = conditions != null ? conditions : new ArrayList<>();
        }

        public List<ActionSpec> getActions() {
            return actions;
        }

        public void setActions(final List<ActionSpec> actions) {
            this.actions = actions != null ? actions : new ArrayList<>();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class ConditionSpec {
        private String type;
        private String operator;
        private String value;

        public String getType() {
            return type;
        }

        public void setType(final String type) {
            this.type = type;
        }

        public String getOperator() {
            return operator;
        }

        public void setOperator(final String operator) {
            this.operator = operator;
        }

        public String getValue() {
            return value;
        }

        public void setValue(final String value) {
            this.value = value;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class ActionSpec {
        private String type;
        private String modelName;
        private String instanceId;
        private String adapterName;
        private String lbStrategy;
        private Long capacity;
        private Long rate;
        private String algorithm;
        private String scope;
        private Long warmUpPeriod;

        public String getType() {
            return type;
        }

        public void setType(final String type) {
            this.type = type;
        }

        public String getModelName() {
            return modelName;
        }

        public void setModelName(final String modelName) {
            this.modelName = modelName;
        }

        public String getInstanceId() {
            return instanceId;
        }

        public void setInstanceId(final String instanceId) {
            this.instanceId = instanceId;
        }

        public String getAdapterName() {
            return adapterName;
        }

        public void setAdapterName(final String adapterName) {
            this.adapterName = adapterName;
        }

        public String getLbStrategy() {
            return lbStrategy;
        }

        public void setLbStrategy(final String lbStrategy) {
            this.lbStrategy = lbStrategy;
        }

        public Long getCapacity() {
            return capacity;
        }

        public void setCapacity(final Long capacity) {
            this.capacity = capacity;
        }

        public Long getRate() {
            return rate;
        }

        public void setRate(final Long rate) {
            this.rate = rate;
        }

        public String getAlgorithm() {
            return algorithm;
        }

        public void setAlgorithm(final String algorithm) {
            this.algorithm = algorithm;
        }

        public String getScope() {
            return scope;
        }

        public void setScope(final String scope) {
            this.scope = scope;
        }

        public Long getWarmUpPeriod() {
            return warmUpPeriod;
        }

        public void setWarmUpPeriod(final Long warmUpPeriod) {
            this.warmUpPeriod = warmUpPeriod;
        }
    }

    public String getId() {
        return id;
    }

    public void setId(final String id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(final String name) {
        this.name = name;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(final String description) {
        this.description = description;
    }

    public List<String> getUseCases() {
        return useCases;
    }

    public void setUseCases(final List<String> useCases) {
        this.useCases = useCases != null ? useCases : new ArrayList<>();
    }

    public Selection getSelection() {
        return selection;
    }

    public void setSelection(final Selection selection) {
        this.selection = selection != null ? selection : new Selection();
    }

    public PoolSpec getPool() {
        return pool;
    }

    public void setPool(final PoolSpec pool) {
        this.pool = pool;
    }

    public List<RuleSpec> getRules() {
        return rules;
    }

    public void setRules(final List<RuleSpec> rules) {
        this.rules = rules != null ? rules : new ArrayList<>();
    }

    public CacheSpec getCache() {
        return cache;
    }

    public void setCache(final CacheSpec cache) {
        this.cache = cache;
    }

    /**
     * 缓存段（W4.2，v0.5.0）。
     *
     * <p>{@code exact} 走 {@code ResponseCacheService#updateRuntimeConfig} 既有热改写链，
     * apply 时部分更新（仅非 null 字段落地）；{@code semantic} 仅作展示建议值——
     * 语义缓存是 C 类节降键（社区版无后端恒未命中），OSS 无运行时写链，套用不落地，
     * 模板描述须注明「语义缓存是否有行为取决于部署」。</p>
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class CacheSpec {
        private ExactCache exact;
        private SemanticHint semantic;

        public ExactCache getExact() {
            return exact;
        }

        public void setExact(final ExactCache exact) {
            this.exact = exact;
        }

        public SemanticHint getSemantic() {
            return semantic;
        }

        public void setSemantic(final SemanticHint semantic) {
            this.semantic = semantic;
        }
    }

    /** 精确响应缓存建议（apply 时经既有热改写链落地，null 字段不动）。 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class ExactCache {
        private Boolean enabled;
        private Boolean skipStreaming;
        private Boolean onlyDeterministic;
        private Long ttlSeconds;

        public Boolean getEnabled() {
            return enabled;
        }

        public void setEnabled(final Boolean enabled) {
            this.enabled = enabled;
        }

        public Boolean getSkipStreaming() {
            return skipStreaming;
        }

        public void setSkipStreaming(final Boolean skipStreaming) {
            this.skipStreaming = skipStreaming;
        }

        public Boolean getOnlyDeterministic() {
            return onlyDeterministic;
        }

        public void setOnlyDeterministic(final Boolean onlyDeterministic) {
            this.onlyDeterministic = onlyDeterministic;
        }

        public Long getTtlSeconds() {
            return ttlSeconds;
        }

        public void setTtlSeconds(final Long ttlSeconds) {
            this.ttlSeconds = ttlSeconds;
        }
    }

    /** 语义缓存建议（仅展示：社区版无后端恒未命中，无写链不落地）。 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class SemanticHint {
        private Boolean enabled;
        private String note;

        public Boolean getEnabled() {
            return enabled;
        }

        public void setEnabled(final Boolean enabled) {
            this.enabled = enabled;
        }

        public String getNote() {
            return note;
        }

        public void setNote(final String note) {
            this.note = note;
        }
    }
}
