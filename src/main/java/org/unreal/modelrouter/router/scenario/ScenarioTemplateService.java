/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.router.scenario;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.unreal.modelrouter.router.cache.ResponseCacheService;
import org.unreal.modelrouter.router.capability.ModelCapabilityProfile;
import org.unreal.modelrouter.router.capability.ModelCapabilityProfileService;
import org.unreal.modelrouter.router.model.ModelRouterProperties;
import org.unreal.modelrouter.router.model.ModelServiceRegistry;
import org.unreal.modelrouter.router.pool.PoolConfigService;
import org.unreal.modelrouter.router.pool.model.PoolDefinition;
import org.unreal.modelrouter.router.pool.model.PoolMember;
import org.unreal.modelrouter.router.rule.RuleConfigService;
import org.unreal.modelrouter.router.rule.model.RuleDefinition;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 一键虚拟模型：按用途从画像库选模，生成池 + 路由规则并落库（v0.2.0）。
 *
 * <p>模板数据源为 {@link CompositeTemplateProvider}（V19 DB 事实源 + 内置种子 + 30s TTL/广播），
 * 运行期可动态增删改；build() 每次取最新模板。落库复用 {@link PoolConfigService#createValidated(PoolDefinition)} 与
 * {@link RuleConfigService#createValidated(RuleDefinition)}，不走 HTTP 自调用；
 * 单项失败只记 warning 并继续，避免用户因部分成功而重复应用。</p>
 *
 * @author Trunkline Team
 */
@Service
public class ScenarioTemplateService {

    private static final Logger logger = LoggerFactory.getLogger(ScenarioTemplateService.class);
    private final ModelCapabilityProfileService profileService;
    private final ModelServiceRegistry modelServiceRegistry;
    private final PoolConfigService poolConfigService;
    private final RuleConfigService ruleConfigService;
    private final CompositeTemplateProvider templateProvider;
    /** 可选依赖：migrate-only 等受限 profile 下响应缓存服务缺席时缓存段只记 warning */
    private final ObjectProvider<ResponseCacheService> cacheServiceProvider;

    public ScenarioTemplateService(final ModelCapabilityProfileService profileService,
                                   final ModelServiceRegistry modelServiceRegistry,
                                   final PoolConfigService poolConfigService,
                                   final RuleConfigService ruleConfigService,
                                   final CompositeTemplateProvider templateProvider,
                                   final ObjectProvider<ResponseCacheService> cacheServiceProvider) {
        this.profileService = profileService;
        this.modelServiceRegistry = modelServiceRegistry;
        this.poolConfigService = poolConfigService;
        this.ruleConfigService = ruleConfigService;
        this.templateProvider = templateProvider;
        this.cacheServiceProvider = cacheServiceProvider;
    }

    /** 全部场景模板（稳定顺序，来自 DB + 缓存 + 广播失效）。 */
    public List<ScenarioTemplate> list() {
        return templateProvider.list();
    }

    public Optional<ScenarioTemplate> findById(final String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return templateProvider.list().stream().filter(t -> id.equals(t.getId())).findFirst();
    }

    /** 只生成草稿，不写任何配置。 */
    public ScenarioApplyResult preview(final String id) {
        return build(requireTemplate(id), false);
    }

    /** 一键应用：建池 + 建规则并热生效。 */
    public ScenarioApplyResult apply(final String id) {
        return build(requireTemplate(id), true);
    }

    private ScenarioTemplate requireTemplate(final String id) {
        return findById(id).orElseThrow(() -> new ResponseStatusException(
                HttpStatus.NOT_FOUND, "Scenario template not found: " + id));
    }

    private ScenarioApplyResult build(final ScenarioTemplate template, final boolean applied) {
        final ScenarioApplyResult result = new ScenarioApplyResult();
        result.setScenarioId(template.getId());
        result.setScenarioName(template.getName());
        result.setApplied(applied);

        // 用 LinkedHashMap 保持模板里的 serviceType 顺序，占位符 ${poolName} 取第一个池
        // （首轮尚无已选池时回落为 serviceType 本身，见下方 replace 链）。
        final Map<String, Selected> selected = new LinkedHashMap<>();
        if (template.getPool() != null) {
            for (String serviceType : template.getSelection().getServiceTypes()) {
                final List<ModelRouterProperties.ModelInstance> instances = instancesOf(serviceType);
                if (instances.isEmpty()) {
                    result.getWarnings().add("服务类型 " + serviceType + " 暂无已接入实例，跳过建池");
                    continue;
                }
                final Selected one = selectOne(serviceType, instances, template.getSelection(), result);
                final String poolName = resolve(template.getPool().getNamePattern(), selected, template)
                        .replace("${serviceType}", serviceType)
                        // 首个池尚未选出时 ${poolName} 无引用可解析（resolve 不动它），此前直接判为
                        // 未识别占位符跳过，导致自定义模板首个 serviceType 必失败。回落为当前
                        // serviceType 本身作为池名，语义与第二轮起的「引用第一池」兼容。
                        // replace("${poolName}") 不会误伤 ${poolName.xxx}（子串不匹配）。
                        .replace("${poolName}", serviceType);
                if (poolName.contains("${")) {
                    result.getWarnings().add("池名模板仍含未识别占位符，跳过：" + template.getPool().getNamePattern());
                    continue;
                }
                one.poolName = poolName;
                selected.put(serviceType, one);

                final PoolDefinition pool = new PoolDefinition();
                pool.setPoolName(poolName);
                pool.setName(template.getName() + " · " + serviceType);
                pool.setServiceType(serviceType);
                pool.setStrategy(template.getPool().getStrategy());
                pool.setDescription("由场景模板 " + template.getId() + " 一键创建"
                        + (one.profileMatched ? "（画像命中 " + one.profile.getCanonicalId() + "）" : "（未命中画像，使用默认实例）"));
                final PoolMember member = new PoolMember();
                member.setInstanceId(one.instance.getInstanceId() != null
                        ? one.instance.getInstanceId() : one.instance.getName());
                member.setModelName(one.instance.getName());
                pool.setMembers(new ArrayList<>(List.of(member)));

                final ScenarioApplyResult.PoolSummary summary = new ScenarioApplyResult.PoolSummary();
                summary.setPoolName(poolName);
                summary.setServiceType(serviceType);
                summary.setStrategy(pool.getStrategy());
                summary.setInstanceName(one.instance.getName());
                summary.setCanonicalId(one.profile != null ? one.profile.getCanonicalId() : null);
                summary.setProfileMatched(one.profileMatched);
                if (applied) {
                    try {
                        poolConfigService.createValidated(pool);
                        summary.setCreated(true);
                    } catch (RuntimeException e) {
                        summary.setCreated(false);
                        result.getWarnings().add("创建池 " + poolName + " 失败：" + e.getMessage());
                    }
                }
                result.getPools().add(summary);
            }
        }

        for (ScenarioTemplate.RuleSpec spec : template.getRules()) {
            final RuleDefinition rule = buildRule(spec, selected, template, result);
            if (rule == null) {
                continue;
            }
            final ScenarioApplyResult.RuleSummary summary = new ScenarioApplyResult.RuleSummary();
            summary.setName(rule.getName());
            summary.setTargetModel(rule.getAction().getModelName());
            if (applied) {
                try {
                    ruleConfigService.createValidated(rule);
                    summary.setCreated(true);
                } catch (RuntimeException e) {
                    summary.setCreated(false);
                    result.getWarnings().add("创建规则 " + rule.getName() + " 失败：" + e.getMessage());
                }
            }
            result.getRules().add(summary);
        }

        applyCacheSection(template, applied, result);
        return result;
    }

    /**
     * 缓存段落地（W4.2，v0.5.0）：exact 子键走 {@link ResponseCacheService#updateRuntimeConfig}
     * 既有热改写链（部分更新，null 字段不动）；semantic 子键仅建议值不落地（社区版无后端恒未命中）。
     * 写失败不回滚已建池/规则，只记 warning（部分成功语义与池/规则一致）。
     */
    private void applyCacheSection(final ScenarioTemplate template, final boolean applied,
                                   final ScenarioApplyResult result) {
        final ScenarioTemplate.CacheSpec cache = template.getCache();
        if (cache == null) {
            return;
        }
        final ScenarioTemplate.ExactCache exact = cache.getExact();
        final ScenarioTemplate.SemanticHint semantic = cache.getSemantic();
        if (exact == null && semantic == null) {
            return;
        }
        final ScenarioApplyResult.CacheSummary summary = new ScenarioApplyResult.CacheSummary();
        if (semantic != null) {
            summary.setSemanticSuggested(semantic.getEnabled());
            summary.setSemanticNote(semantic.getNote());
            result.getWarnings().add("语义缓存为建议值不落地（社区版无后端恒未命中，是否有行为取决于部署）");
        }
        if (exact != null) {
            summary.setResponseCacheEnabled(exact.getEnabled());
            summary.setTtlSeconds(exact.getTtlSeconds());
            final ResponseCacheService cacheService = cacheServiceProvider.getIfAvailable();
            if (cacheService == null) {
                result.getWarnings().add("响应缓存服务不可用（受限 profile），缓存段未落地");
            } else if (exact.getEnabled() == null && exact.getSkipStreaming() == null
                    && exact.getOnlyDeterministic() == null && exact.getTtlSeconds() == null) {
                result.getWarnings().add("cache.exact 全为 null，跳过缓存配置落地");
            } else {
                try {
                    if (applied) {
                        cacheService.updateRuntimeConfig(exact.getEnabled(), exact.getSkipStreaming(),
                                exact.getOnlyDeterministic(), exact.getTtlSeconds());
                        logger.info("场景模板 {} 落地响应缓存配置: enabled={}, ttl={}",
                                template.getId(), exact.getEnabled(), exact.getTtlSeconds());
                    }
                    summary.setApplied(applied);
                } catch (RuntimeException e) {
                    summary.setApplied(false);
                    result.getWarnings().add("响应缓存配置落地失败：" + e.getMessage());
                }
            }
        }
        result.setCache(summary);
    }

    private RuleDefinition buildRule(final ScenarioTemplate.RuleSpec spec,
                                     final Map<String, Selected> selected,
                                     final ScenarioTemplate template,
                                     final ScenarioApplyResult result) {
        try {
            final RuleDefinition rule = new RuleDefinition();
            rule.setName(resolve(spec.getName(), selected, template));
            rule.setDescription(resolve(spec.getDescription(), selected, template));
            rule.setPriority(spec.getPriority());
            rule.setEnabled(true);
            final List<RuleDefinition.Condition> conditions = new ArrayList<>();
            for (ScenarioTemplate.ConditionSpec c : spec.getConditions()) {
                conditions.add(new RuleDefinition.Condition(
                        RuleDefinition.ConditionType.valueOf(c.getType()),
                        RuleDefinition.Operator.valueOf(c.getOperator()),
                        resolve(c.getValue(), selected, template)));
            }
            // 条件值同样不允许残留未解析占位符（如 RATE_LIMIT 规则在对应池被跳过后，
            // 条件 MODEL_NAME CONTAINS ${poolName} 会成为永不匹配的死规则），绝不落库。
            final List<String> unresolvedConds = conditions.stream()
                    .filter(c -> c.getValue() != null && c.getValue().contains("${"))
                    .map(c -> c.getType() + " " + c.getValue())
                    .toList();
            if (!unresolvedConds.isEmpty()) {
                result.getWarnings().add("规则 " + rule.getName() + " 的条件仍含未解析占位符 "
                        + unresolvedConds + "，跳过");
                return null;
            }
            rule.setConditions(conditions);
            if (spec.getActions().size() != 1) {
                result.getWarnings().add("规则 " + rule.getName() + " 动作数量不是 1，跳过："
                        + spec.getActions().size());
                return null;
            }
            final ScenarioTemplate.ActionSpec a = spec.getActions().get(0);
            final RuleDefinition.ActionType type = RuleDefinition.ActionType.valueOf(a.getType());
            final RuleDefinition.Action action = new RuleDefinition.Action(type, null);
            switch (type) {
                case TARGET_MODEL -> action.setModelName(resolve(a.getModelName(), selected, template));
                case TARGET_INSTANCE -> action.setInstanceId(resolve(a.getInstanceId(), selected, template));
                case TARGET_ADAPTER -> action.setAdapterName(resolve(a.getAdapterName(), selected, template));
                case LB_STRATEGY -> action.setLbStrategy(resolve(a.getLbStrategy(), selected, template));
                case RATE_LIMIT -> {
                    action.setCapacity(a.getCapacity());
                    action.setRate(a.getRate());
                    action.setAlgorithm(a.getAlgorithm());
                    action.setScope(a.getScope());
                    action.setWarmUpPeriod(a.getWarmUpPeriod());
                }
                case TARGET_TAGS -> {
                    result.getWarnings().add("规则 " + rule.getName() + " 使用了暂不支持的场景动作 TARGET_TAGS，跳过");
                    return null;
                }
            }
            // 占位符未解析（例如对应 serviceType 无实例被跳过）时绝不落库，否则会创建无效路由。
            final String target = action.getModelName() != null ? action.getModelName()
                    : action.getInstanceId() != null ? action.getInstanceId()
                    : action.getAdapterName() != null ? action.getAdapterName()
                    : action.getLbStrategy();
            if (target != null && target.contains("${")) {
                result.getWarnings().add("规则 " + rule.getName() + " 的目标仍含未解析占位符 " + target + "，跳过");
                return null;
            }
            rule.setAction(action);
            return rule;
        } catch (IllegalArgumentException e) {
            result.getWarnings().add("规则 " + spec.getName() + " 模板非法，跳过：" + e.getMessage());
            return null;
        }
    }

    private Selected selectOne(final String serviceType,
                               final List<ModelRouterProperties.ModelInstance> instances,
                               final ScenarioTemplate.Selection selection,
                               final ScenarioApplyResult result) {
        final String useCase = firstNonBlank(selection.getUseCases());
        final String prefer = firstNonBlank(selection.getPrefer());
        if (useCase != null) {
            final List<ModelCapabilityProfile> profiles =
                    profileService.filter(useCase, serviceType, null, prefer, selection.getMaxLatency());
            // SPI 覆盖实现可能返回 null，按空画像降级到 first-available，绝不 NPE。
            for (ModelCapabilityProfile profile : profiles != null ? profiles : List.<ModelCapabilityProfile>of()) {
                for (ModelRouterProperties.ModelInstance instance : instances) {
                    if (profile.matchesName(instance.getName())) {
                        return new Selected(instance, profile, true);
                    }
                }
            }
        }
        // 画像未命中时降级到第一个可用实例，并明确标注（不伪造画像）。
        result.getWarnings().add("服务类型 " + serviceType + " 未命中画像，使用默认实例 "
                + instances.get(0).getName());
        return new Selected(instances.get(0), null, false);
    }

    private List<ModelRouterProperties.ModelInstance> instancesOf(final String serviceType) {
        if (serviceType == null || serviceType.isBlank()) {
            return List.of();
        }
        try {
            final ModelServiceRegistry.ServiceType type =
                    ModelServiceRegistry.ServiceType.valueOf(serviceType.trim());
            final Map<ModelServiceRegistry.ServiceType,
                    List<ModelRouterProperties.ModelInstance>> all = modelServiceRegistry.getAllInstances();
            final List<ModelRouterProperties.ModelInstance> found = all == null ? null : all.get(type);
            return found != null ? found : List.of();
        } catch (IllegalArgumentException e) {
            return List.of();
        }
    }

    private static String resolve(final String text, final Map<String, Selected> selected,
                                  final ScenarioTemplate template) {
        if (text == null) {
            return null;
        }
        String out = text;
        for (Map.Entry<String, Selected> entry : selected.entrySet()) {
            out = out.replace("${poolName." + entry.getKey() + "}", entry.getValue().poolName);
            out = out.replace("${modelName." + entry.getKey() + "}", entry.getValue().instance.getName());
        }
        final Selected first = selected.values().stream().findFirst().orElse(null);
        if (first != null) {
            out = out.replace("${poolName}", first.poolName);
            out = out.replace("${modelName}", first.instance.getName());
        }
        return out.replace("${id}", template.getId());
    }

    private static String firstNonBlank(final List<String> values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private static final class Selected {
        private final ModelRouterProperties.ModelInstance instance;
        private final ModelCapabilityProfile profile;
        private final boolean profileMatched;
        private String poolName;

        private Selected(final ModelRouterProperties.ModelInstance instance,
                         final ModelCapabilityProfile profile,
                         final boolean profileMatched) {
            this.instance = instance;
            this.profile = profile;
            this.profileMatched = profileMatched;
        }
    }
}
