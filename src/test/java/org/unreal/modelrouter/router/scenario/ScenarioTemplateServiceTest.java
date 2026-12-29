/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.router.scenario;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.unreal.modelrouter.common.cluster.ClusterEventBus;
import org.unreal.modelrouter.persistence.jpa.repository.ScenarioTemplateRepository;
import org.unreal.modelrouter.router.cache.ResponseCacheService;
import org.unreal.modelrouter.router.capability.ModelCapabilityProfile;
import org.unreal.modelrouter.router.capability.ModelCapabilityProfileService;
import org.unreal.modelrouter.router.model.ModelRouterProperties;
import org.unreal.modelrouter.router.model.ModelServiceRegistry;
import org.unreal.modelrouter.router.pool.PoolConfigService;
import org.unreal.modelrouter.router.pool.model.PoolDefinition;
import org.unreal.modelrouter.router.rule.RuleConfigService;
import org.unreal.modelrouter.router.rule.model.RuleDefinition;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 一键虚拟模型：模板加载、选模、池/规则生成与部分失败的回归测试。
 *
 * @author Trunkline Team
 */
@DisplayName("一键虚拟模型场景服务")
class ScenarioTemplateServiceTest {

    private final ModelCapabilityProfileService profileService = mock(ModelCapabilityProfileService.class);
    private final ModelServiceRegistry registry = mock(ModelServiceRegistry.class);
    private final PoolConfigService poolService = mock(PoolConfigService.class);
    private final RuleConfigService ruleService = mock(RuleConfigService.class);
    private final ClusterEventBus eventBus = mock(ClusterEventBus.class);
    private final ScenarioTemplateRepository templateRepository = mock(ScenarioTemplateRepository.class);
    private final CompositeTemplateProvider templateProvider = new CompositeTemplateProvider(
            new ObjectMapper(), templateRepository, eventBus);
    private final ResponseCacheService responseCacheService = mock(ResponseCacheService.class);
    @SuppressWarnings("unchecked")
    private final org.springframework.beans.factory.ObjectProvider<ResponseCacheService> cacheServiceProvider =
            mock(org.springframework.beans.factory.ObjectProvider.class);
    private final ScenarioTemplateService service = new ScenarioTemplateService(
            profileService, registry, poolService, ruleService, templateProvider,
            org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class));

    @BeforeEach
    void stubDbUnavailableUseBuiltinSeed() {
        // 单测无 DB：让 DB 读抛异常 → Composite 按方案回落内置 4 条种子
        when(templateRepository.findAllByEnabledTrue()).thenThrow(new IllegalStateException("test: no db"));
        when(cacheServiceProvider.getIfAvailable()).thenReturn(responseCacheService);
    }

    @Test
    @DisplayName("内置 8 个场景模板加载成功并可按 id 查询（v0.5.0 种子 4→8）")
    void loadsBuiltinTemplates() {
        assertEquals(8, service.list().size());
        assertTrue(service.findById("customer-support").isPresent());
        assertTrue(service.findById("doc-retrieval").isPresent());
        assertTrue(service.findById("code-assistant").isPresent());
        assertTrue(service.findById("cost-guardrail").isPresent());
        assertTrue(service.findById("low-cost-chat").isPresent());
        assertTrue(service.findById("reasoning-assistant").isPresent());
        assertTrue(service.findById("internal-compliance").isPresent());
        assertTrue(service.findById("high-availability").isPresent());
        assertEquals(Optional.empty(), service.findById(""));
    }

    @Test
    @DisplayName("预览只生成草稿，不调用池/规则创建服务")
    void previewDoesNotPersist() {
        when(registry.getAllInstances()).thenReturn(Map.of(
                ModelServiceRegistry.ServiceType.chat, List.of(instance("gpt-4o", "inst-chat"))));

        ScenarioApplyResult result = service.preview("customer-support");

        assertFalse(result.isApplied());
        assertEquals("customer-support", result.getScenarioId());
        assertEquals(1, result.getPools().size());
        assertEquals("scenario-customer-support-chat", result.getPools().get(0).getPoolName());
        assertEquals(1, result.getRules().size());
        verify(poolService, never()).createValidated(any(PoolDefinition.class));
        verify(ruleService, never()).createValidated(any(RuleDefinition.class));
    }

    @Test
    @DisplayName("画像命中时摘要标注 canonicalId，未命中时标注并降级到第一个实例")
    void profileHitAndFallback() {
        when(registry.getAllInstances()).thenReturn(Map.of(
                ModelServiceRegistry.ServiceType.chat,
                List.of(instance("gpt-4o", "inst-chat"), instance("other-model", "inst-other"))));
        ModelCapabilityProfile profile = new ModelCapabilityProfile();
        profile.setCanonicalId("gpt-4o");
        profile.setModelId("gpt-4o");
        when(profileService.filter(eq("客服问答"), eq("chat"), nullable(String.class),
                eq("chinese"), eq("mid"))).thenReturn(List.of(profile));

        ScenarioApplyResult hit = service.preview("customer-support");
        assertTrue(hit.getPools().get(0).isProfileMatched());
        assertEquals("gpt-4o", hit.getPools().get(0).getCanonicalId());
        assertEquals("gpt-4o", hit.getPools().get(0).getInstanceName());

        when(profileService.filter(anyString(), anyString(), nullable(String.class),
                nullable(String.class), nullable(String.class))).thenReturn(List.of());
        ScenarioApplyResult fallback = service.preview("customer-support");
        assertFalse(fallback.getPools().get(0).isProfileMatched());
        assertTrue(fallback.getWarnings().stream().anyMatch(w -> w.contains("未命中画像")));
    }

    @Test
    @DisplayName("一键应用多池场景：三个池 + 三条规则，动作值是注入的真实池名")
    void applyMultiPoolScenario() {
        when(registry.getAllInstances()).thenReturn(Map.of(
                ModelServiceRegistry.ServiceType.chat, List.of(instance("chat-model", "id-chat")),
                ModelServiceRegistry.ServiceType.embedding, List.of(instance("embed-model", "id-embed")),
                ModelServiceRegistry.ServiceType.rerank, List.of(instance("rerank-model", "id-rerank"))));
        when(profileService.filter(anyString(), anyString(), nullable(String.class),
                nullable(String.class), nullable(String.class))).thenReturn(List.of());

        ScenarioApplyResult result = service.apply("doc-retrieval");

        assertTrue(result.isApplied());
        assertEquals(3, result.getPools().size());
        assertEquals(3, result.getRules().size());
        verify(poolService, times(3)).createValidated(any(PoolDefinition.class));
        ArgumentCaptor<RuleDefinition> captor = ArgumentCaptor.forClass(RuleDefinition.class);
        verify(ruleService, times(3)).createValidated(captor.capture());
        assertTrue(captor.getAllValues().stream().anyMatch(rule ->
                "scenario-doc-retrieval-embedding".equals(rule.getAction().getModelName())));
        assertTrue(result.getRules().stream().allMatch(ScenarioApplyResult.RuleSummary::isCreated));
    }

    @Test
    @DisplayName("成本护栏场景不建池只建规则")
    void costGuardrailCreatesRulesOnly() {
        ScenarioApplyResult result = service.apply("cost-guardrail");

        assertEquals(0, result.getPools().size());
        assertEquals(1, result.getRules().size());
        verify(poolService, never()).createValidated(any(PoolDefinition.class));
        verify(ruleService).createValidated(any(RuleDefinition.class));
    }

    @Test
    @DisplayName("单个池重名冲突时记为 warning 并继续创建规则，不抛 5xx")
    void partialFailureContinues() {
        when(registry.getAllInstances()).thenReturn(Map.of(
                ModelServiceRegistry.ServiceType.chat, List.of(instance("gpt-4o", "inst-chat"))));
        doThrow(new ResponseStatusException(HttpStatus.CONFLICT, "Pool already exists"))
                .when(poolService).createValidated(any(PoolDefinition.class));

        ScenarioApplyResult result = service.apply("customer-support");

        assertFalse(result.getPools().get(0).isCreated());
        assertTrue(result.getWarnings().stream().anyMatch(w -> w.contains("创建池") && w.contains("失败")));
        verify(ruleService).createValidated(any(RuleDefinition.class));
        assertTrue(result.getRules().get(0).isCreated());
    }

    @Test
    @DisplayName("未知场景 id 返回 404")
    void unknownScenarioReturns404() {
        assertThrows(ResponseStatusException.class, () -> service.apply("not-exist"));
    }

    @Test
    @DisplayName("没有已接入实例时不建池，并给出明确跳过说明")
    void noInstancesSkipsPool() {
        when(registry.getAllInstances()).thenReturn(Map.of());

        ScenarioApplyResult result = service.preview("customer-support");

        assertEquals(0, result.getPools().size());
        assertNotNull(result.getWarnings());
        assertTrue(result.getWarnings().stream().anyMatch(w -> w.contains("暂无已接入实例")));
    }

    @Test
    @DisplayName("依赖已跳过池的限流规则不落库：条件值残留 ${poolName} 占位符时跳过（行为级验收发现的回归）")
    void rateLimitRuleWithUnresolvedPlaceholderIsSkipped() {
        // 空注册表：customer-support 的池被跳过，其限流规则条件 MODEL_NAME CONTAINS ${poolName}
        // 无法解析——修复前该死规则会被照常落库。
        when(registry.getAllInstances()).thenReturn(Map.of());

        ScenarioApplyResult result = service.apply("customer-support");

        assertEquals(0, result.getPools().size());
        assertEquals(0, result.getRules().size());
        verify(ruleService, never()).createValidated(any(RuleDefinition.class));
        assertTrue(result.getWarnings().stream().anyMatch(w -> w.contains("条件仍含未解析占位符")));
    }

    @Test
    @DisplayName("自定义模板 namePattern 含裸 ${poolName} 时首个 serviceType 不再被跳过（首轮无引用池，回落为 serviceType 本身）")
    void customTemplateBarePoolNameResolvesOnFirstServiceType() throws Exception {
        // 修复前：首个 serviceType 时 selected 为空，resolve 不替换 ${poolName}，
        // 判为"未识别占位符"跳过——自定义模板首个池必然建不出来。
        ScenarioTemplate custom = new ScenarioTemplate();
        custom.setId("custom-shared");
        custom.setName("自定义共享池名");
        ScenarioTemplate.PoolSpec poolSpec = new ScenarioTemplate.PoolSpec();
        poolSpec.setNamePattern("${poolName}");
        custom.setPool(poolSpec);
        custom.getSelection().setServiceTypes(List.of("chat", "embedding"));
        ScenarioTemplateService customService = serviceWithTemplates(custom);

        when(registry.getAllInstances()).thenReturn(Map.of(
                ModelServiceRegistry.ServiceType.chat, List.of(instance("chat-model", "id-chat")),
                ModelServiceRegistry.ServiceType.embedding, List.of(instance("embed-model", "id-embed"))));

        ScenarioApplyResult result = customService.preview("custom-shared");

        assertEquals(2, result.getPools().size(), "首个池不应被占位符检查跳过");
        assertEquals("chat", result.getPools().get(0).getPoolName());
        assertTrue(result.getWarnings().stream().noneMatch(w -> w.contains("未识别占位符")));
    }

    @Test
    @DisplayName("自定义模板 namePattern=${poolName}-${serviceType}：首轮回落 + 次轮引用第一池名均正常解析")
    void customTemplateMixedPatternResolvesAcrossRounds() throws Exception {
        ScenarioTemplate custom = new ScenarioTemplate();
        custom.setId("custom-mixed");
        custom.setName("自定义混合池名");
        ScenarioTemplate.PoolSpec poolSpec = new ScenarioTemplate.PoolSpec();
        poolSpec.setNamePattern("${poolName}-${serviceType}");
        custom.setPool(poolSpec);
        custom.getSelection().setServiceTypes(List.of("chat", "embedding"));
        ScenarioTemplateService customService = serviceWithTemplates(custom);

        when(registry.getAllInstances()).thenReturn(Map.of(
                ModelServiceRegistry.ServiceType.chat, List.of(instance("chat-model", "id-chat")),
                ModelServiceRegistry.ServiceType.embedding, List.of(instance("embed-model", "id-embed"))));

        ScenarioApplyResult result = customService.preview("custom-mixed");

        assertEquals(2, result.getPools().size());
        // 首轮：${poolName} 无引用回落为 chat，${serviceType} 亦为 chat → "chat-chat"
        assertEquals("chat-chat", result.getPools().get(0).getPoolName());
        // 次轮：${poolName} 引用第一池名 "chat-chat" → "chat-chat-embedding"
        assertEquals("chat-chat-embedding", result.getPools().get(1).getPoolName());
    }

    /** 用 mock TemplateProvider 返回自定义模板（v2.0 构造签名改造后无需反射注入）。 */
    private ScenarioTemplateService serviceWithTemplates(ScenarioTemplate... templates) {
        final CompositeTemplateProvider provider = mock(CompositeTemplateProvider.class);
        when(provider.list()).thenReturn(List.of(templates));
        return new ScenarioTemplateService(profileService, registry, poolService, ruleService, provider,
                cacheServiceProvider);
    }

    @Test
    @DisplayName("cache.exact 段经既有热改写链部分落地，semantic 段只出建议 warning 不落地（W4.2）")
    void cacheSectionAppliesViaRuntimeWriteChain() {
        when(registry.getAllInstances()).thenReturn(Map.of(
                ModelServiceRegistry.ServiceType.chat, List.of(instance("gpt-4o", "inst-chat"))));
        final CompositeTemplateProvider provider = mock(CompositeTemplateProvider.class);
        when(provider.list()).thenReturn(List.of(templateWithCache()));
        final ResponseCacheService responseCacheService = mock(ResponseCacheService.class);
        when(responseCacheService.updateRuntimeConfig(any(), any(), any(), any()))
                .thenReturn(Map.of("enabled", true));
        final org.springframework.beans.factory.ObjectProvider<ResponseCacheService> provider2 =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider2.getIfAvailable()).thenReturn(responseCacheService);
        final ScenarioTemplateService cacheService = new ScenarioTemplateService(
                profileService, registry, poolService, ruleService, provider, provider2);

        final ScenarioApplyResult result = cacheService.apply("cache-template");

        verify(responseCacheService).updateRuntimeConfig(true, null, true, 600L);
        assertNotNull(result.getCache());
        assertTrue(result.getCache().isApplied());
        assertEquals(Boolean.TRUE, result.getCache().getResponseCacheEnabled());
        // semantic 段只出建议 warning，不触碰任何写链
        assertTrue(result.getWarnings().stream().anyMatch(w -> w.contains("语义缓存")));
    }

    @Test
    @DisplayName("cache 段写失败只记 warning 不回滚已建池（部分成功语义）")
    void cacheSectionFailureRecordsWarningOnly() {
        when(registry.getAllInstances()).thenReturn(Map.of(
                ModelServiceRegistry.ServiceType.chat, List.of(instance("gpt-4o", "inst-chat"))));
        final CompositeTemplateProvider provider = mock(CompositeTemplateProvider.class);
        when(provider.list()).thenReturn(List.of(templateWithCache()));
        doThrow(new IllegalArgumentException("ttl out of range")).when(responseCacheService)
                .updateRuntimeConfig(any(), any(), any(), any());
        final org.springframework.beans.factory.ObjectProvider<ResponseCacheService> provider2 =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider2.getIfAvailable()).thenReturn(responseCacheService);
        final ScenarioTemplateService cacheService = new ScenarioTemplateService(
                profileService, registry, poolService, ruleService, provider, provider2);

        final ScenarioApplyResult result = cacheService.apply("cache-template");

        verify(poolService).createValidated(any(PoolDefinition.class));
        assertTrue(result.getPools().get(0).isCreated());
        assertFalse(result.getCache().isApplied());
        assertTrue(result.getWarnings().stream().anyMatch(w -> w.contains("响应缓存配置落地失败")));
    }

    private static ScenarioTemplate templateWithCache() {
        final ScenarioTemplate template = new ScenarioTemplate();
        template.setId("cache-template");
        template.setName("缓存模板");
        template.setSelection(new ScenarioTemplate.Selection());
        template.getSelection().setUseCases(List.of("低成本对话"));
        template.getSelection().setServiceTypes(List.of("chat"));
        final ScenarioTemplate.PoolSpec pool = new ScenarioTemplate.PoolSpec();
        pool.setNamePattern("scenario-cache-${serviceType}");
        template.setPool(pool);
        final ScenarioTemplate.CacheSpec cache = new ScenarioTemplate.CacheSpec();
        final ScenarioTemplate.ExactCache exact = new ScenarioTemplate.ExactCache();
        exact.setEnabled(true);
        exact.setOnlyDeterministic(true);
        exact.setTtlSeconds(600L);
        cache.setExact(exact);
        final ScenarioTemplate.SemanticHint semantic = new ScenarioTemplate.SemanticHint();
        semantic.setEnabled(false);
        cache.setSemantic(semantic);
        template.setCache(cache);
        return template;
    }

    private static ModelRouterProperties.ModelInstance instance(String name, String instanceId) {
        ModelRouterProperties.ModelInstance instance = new ModelRouterProperties.ModelInstance();
        instance.setName(name);
        instance.setInstanceId(instanceId);
        return instance;
    }
}
