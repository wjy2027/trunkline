/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.router.scenario;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.unreal.modelrouter.persistence.jpa.entity.ScenarioTemplateEntity;
import org.unreal.modelrouter.persistence.jpa.repository.ScenarioTemplateRepository;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link DbTemplateProvider} 的 DB → 模型往返守卫（V23，v0.5.0 实测回归）。
 *
 * <p>背景：W4.2 给模板新增 cache 段时只改了内存模型与种子 JSON，实体的
 * cache_json 列与读回链缺失——cache 段入库即丢、读库不回，apply 缓存配置
 * 从未真正落地，而既有单测全用内存模板对象、未覆盖 DB 往返。本用例钉死：
 * 带 cacheJson 的实体行读回后 cache 段必须完整；缺列/空值按「无 cache 段」。</p>
 *
 * @author Trunkline Team
 */
@DisplayName("场景模板 DB 往返：cache 段不丢（V23 实测回归守卫）")
class DbTemplateProviderTest {

    private ScenarioTemplateRepository repository;
    private DbTemplateProvider provider;

    @BeforeEach
    void setUp() {
        repository = mock(ScenarioTemplateRepository.class);
        provider = new DbTemplateProvider(repository, new ObjectMapper());
    }

    @Test
    @DisplayName("带 cacheJson 的实体读回后 cache 段完整（exact 两键都在）")
    void roundTripKeepsCacheSection() {
        final ScenarioTemplateEntity e = baseEntity("low-cost-chat");
        e.setCacheJson("{\"exact\":{\"enabled\":true,\"ttlSeconds\":300,\"skipStreaming\":true,"
                + "\"onlyDeterministic\":true},\"semantic\":{\"enabled\":false,\"note\":\"建议值\"}}");
        when(repository.findAllByEnabledTrue()).thenReturn(List.of(e));

        final List<ScenarioTemplate> templates = provider.load();

        assertThat(templates).hasSize(1);
        final ScenarioTemplate.CacheSpec cache = templates.get(0).getCache();
        assertThat(cache).as("cache 段必须从 cache_json 读回，不得丢失").isNotNull();
        assertThat(cache.getExact()).isNotNull();
        assertThat(cache.getExact().getEnabled()).isTrue();
        assertThat(cache.getExact().getTtlSeconds()).isEqualTo(300);
        assertThat(cache.getExact().getSkipStreaming()).isTrue();
        assertThat(cache.getExact().getOnlyDeterministic()).isTrue();
        assertThat(cache.getSemantic()).isNotNull();
        assertThat(cache.getSemantic().getNote()).isEqualTo("建议值");
    }

    @Test
    @DisplayName("cacheJson 为空/损坏的实体读回后 cache 段为 null（与修复前行为一致）")
    void nullOrBrokenCacheJsonYieldsNullCache() {
        final ScenarioTemplateEntity blank = baseEntity("no-cache");
        blank.setCacheJson("");
        final ScenarioTemplateEntity broken = baseEntity("broken-cache");
        broken.setCacheJson("not-a-json");
        when(repository.findAllByEnabledTrue()).thenReturn(List.of(blank, broken));

        final List<ScenarioTemplate> templates = provider.load();

        assertThat(templates).hasSize(2);
        assertThat(templates.get(0).getCache()).as("空 cache_json 按「无 cache 段」处理").isNull();
        assertThat(templates.get(1).getCache()).as("损坏 cache_json 按缺省处理，不得抛错").isNull();
    }

    private ScenarioTemplateEntity baseEntity(final String id) {
        final ScenarioTemplateEntity e = new ScenarioTemplateEntity();
        e.setId(id);
        e.setName(id);
        e.setDescription("desc");
        e.setUseCases("[\"" + id + "\"]");
        e.setSelectionJson("{\"useCases\":[\"" + id + "\"],\"serviceTypes\":[\"chat\"],\"prefer\":[],\"maxLatency\":\"\",\"fallback\":\"\"}");
        e.setPoolJson("{\"strategy\":\"weighted-random\",\"namePattern\":\"scenario-" + id + "-${serviceType}\"}");
        e.setRulesJson("[]");
        e.setSource("builtin");
        e.setVersion(0L);
        e.setEnabled(true);
        return e;
    }
}
