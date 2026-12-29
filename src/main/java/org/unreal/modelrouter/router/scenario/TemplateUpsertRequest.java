/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.router.scenario;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 场景模板新增/整条更新请求体（v2.0 管理侧载体，不含 source）。
 *
 * @author Trunkline Team
 */
@Data
public class TemplateUpsertRequest {

    private String id;
    private String name;
    private String description;
    private List<String> useCases = new ArrayList<>();
    private ScenarioTemplate.Selection selection = new ScenarioTemplate.Selection();
    private ScenarioTemplate.PoolSpec pool;
    private List<ScenarioTemplate.RuleSpec> rules = new ArrayList<>();
    /** 缓存段（V23，v0.5.0 W4.2）：exact 落地响应缓存配置，semantic 仅建议值。可空。 */
    private ScenarioTemplate.CacheSpec cache;
    /** 乐观锁版本；新增时忽略，更新时必须是读到的当前值。 */
    private Long version;
    private String reason;
}
