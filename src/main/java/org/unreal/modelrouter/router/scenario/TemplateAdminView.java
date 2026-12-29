/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
package org.unreal.modelrouter.router.scenario;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 场景模板管理端只读视图（v2.0 管理侧载体）：领域模型字段 + 管理元数据。
 *
 * @author Trunkline Team
 */
@Data
public class TemplateAdminView {

    private String id;
    private String name;
    private String description;
    private List<String> useCases = new ArrayList<>();
    private ScenarioTemplate.Selection selection = new ScenarioTemplate.Selection();
    private ScenarioTemplate.PoolSpec pool;
    private List<ScenarioTemplate.RuleSpec> rules = new ArrayList<>();
    /** 缓存段（V23，v0.5.0 W4.2）：管理视图可见；存量行/未配置为 null。 */
    private ScenarioTemplate.CacheSpec cache;
    private String source;
    private String reason;
    private Long version;
    private Boolean enabled;
    private LocalDateTime updatedAt;
}
