/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

package org.unreal.modelrouter.persistence.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 发布基线 V1 + 受控增量 V2/V3 守卫（2026-11-17 v0.1.0 发布后冻结 V1）。
 *
 * <p>发布前按零存量决策把旧 V2–V18 折叠进 V1；v0.1.0 已打 tag 发布，V1 从此冻结，
 * 任何后续 schema 变更都必须走增量脚本，不能再改 V1 或同步改哈希。</p>
 *
 * <p>发布后受控增量：V2（2026-11-18）把 {@code uk_config_data_key_version} 由
 * (config_key, version) 扩为 (config_key, version, tenant_id)；V3（2026-11-28）
 * 把 {@code security_audit.event_type} 白名单由 17 项扩为 19 项；V4（2026-12-02，P19）
 * 建 {@code config_version_counter} 计数器表、给熔断/限速两表加 {@code version} 列、存量初始化。
 * V1 哈希必须与 v0.1.0 发布标签一致；除此之外不得再出现 V5+ 增量脚本。
 * V7（2026-12-04，P14 登录保护）建 security_login_guard_config 单行表并把审计白名单 19→22；
 * V9（2026-12-04，P16）给 exception_events 补归属两列；
 * V12（2026-12-04，P9-4）建 trace_archive 失败链路排障归档表；
 * V13（2026-12-04，P9-3）给 config_audit_log 加 trace_id 列与索引；
 * V14（2026-12-07，P13/P15/P17）扩审计白名单 22→31；
 * V15（2026-12-07，P17）建 SLA 机器身份三表；
 * V16（2026-12-11，T0.1/G1）给 token_usage / quota_ledger 加四个任务归因标签列。
 * V18（2026-12-12，T4.10/S8）给 token_usage 加五个省钱归因列（cache_hit_tokens 走 metadata 单口径不加）。
 * V19（2026-12-13，画像整合）建 model_capability_profile + scenario_template 两张全局配置表（各带 version/enabled）。
 * V22（2026-12-29，v0.5.0 守得更牢）扩审计白名单 31→34：INJECTION_DETECTION、RESPONSE_SANITIZATION、
 * OUTPUT_MODERATION_HIT——前两者修复既有字符串落库失真（回落 SYSTEM_MAINTENANCE），后者为输出扫描灰度新事件。
 * V23（2026-12-29，v0.5.0 W4.2）给 scenario_template 加 cache_json TEXT 列：模板 cache 段此前无持久化列，
 * 入库即丢、读库不回，apply 缓存配置从未真正落地。</p>
 *
 * <p>默认扫描目录 {@code db/migration/{h2,postgres}} 各有 V1 + V2 + V3 + V4 + V7 + V9 + V12 + V13 + V14 + V15 + V16 + V18 + V19 + V20 + V21 + V22 + V23 十七条，
 * 空库迁移历史为 {@code 1|SQL|true, 2|SQL|true, 3|SQL|true, 4|SQL|true, 7|SQL|true, 9|SQL|true,
 * 12|SQL|true, 13|SQL|true, 14|SQL|true, 15|SQL|true, 16|SQL|true, 18|SQL|true, 19|SQL|true,
 * 20|SQL|true, 21|SQL|true, 22|SQL|true, 23|SQL|true}。</p>
 *
 * <p>本用例替代 B4 的 {@code FlywayMigrationTest}（后者专门验存量库 V1→V4，前提已不存在）。
 * 迁移结果与实体模型的逐项一致性另由 {@code H2BaselineMatchesEntityModelTest} 与 PG 启动期
 * {@code ddl-auto: validate} 守护。</p>
 *
 * @author Trunkline Team
 */
@DisplayName("Flyway 发布基线 V1 + 受控增量 V2/V3/V4/V7/V9/V12/V13/V14/V15/V16/V18/V19/V20/V21/V22/V23")
class SingleBaselineMigrationTest {

    private static final String PARAMS = ";DB_CLOSE_DELAY=-1;MODE=MySQL;DATABASE_TO_UPPER=FALSE";
    private static final Pattern VERSION_PATTERN = Pattern.compile("V(\\d+)__");

    @Test
    @DisplayName("默认扫描目录只有 V1 + V2 + V3 + V4 + V7 + V9 + V12 + V13 + V14 + V15 + V16 + V18 + V19 + V20 + V21 + V22 + V23，其他增量与存量升级包均已移除")
    void onlyBaselineAndControlledIncrementsExist() throws IOException {
        for (String dialect : List.of("h2", "postgres")) {
            assertEquals(List.of(1, 2, 3, 4, 7, 9, 12, 13, 14, 15, 16, 18, 19, 20, 21, 22, 23), migrationVersions(dialect),
                    dialect + " 路径应只有 V1__baseline.sql、V2__config_data_tenant_unique_key.sql、"
                            + "V3__audit_event_type_whitelist.sql、V4__p19_config_version.sql、"
                            + "V7__login_guard_config.sql、V9__exception_ownership.sql、"
                            + "V12__trace_archive.sql、V13__config_audit_trace_id.sql、"
                            + "V14__audit_event_type_expansion.sql、V15__sla_access.sql "
                            + "V16__g1_task_attribution.sql 与 V18__s8_attribution_fields.sql、"
                            + "V19__capability_profile.sql、V20__runtime_config.sql、V21__oss_model_price.sql "
                            + "V22__security_event_type_expansion.sql 与 V23__scenario_template_cache.sql；"
                            + "V1 哈希须与 v0.1.0 发布标签一致，以上增量为发布后受控增量，"
                            + "不得再新增其他增量脚本（若本地构建目录有残留旧脚本，请先清理 target/classes）");
            assertNull(getClass().getResource("/db/migration/" + dialect
                            + "/V4__split_model_price_to_quota.sql"),
                    "存量升级脚本不得进入默认扫描目录");
            assertNull(getClass().getResource("/db/stock-upgrade/" + dialect + "/V1__baseline.sql"),
                    "零存量决策后不应再有存量升级包");
            assertNull(getClass().getResource("/db/stock-upgrade/" + dialect
                            + "/V4__split_model_price_to_quota.sql"),
                    "零存量决策后不应再有存量升级包");
        }
    }

    @Test
    @DisplayName("空库顺序执行全部增量：基线对象 + 版本计数器 + 登录保护 + 异常归属 + 追踪归档 + 审计 trace_id + V21 基础价表齐备")
    void freshInstallRunsV1V2V3AndV4() throws SQLException {
        final String url = "jdbc:h2:mem:single_baseline_" + System.nanoTime() + PARAMS;
        Flyway.configure()
                .dataSource(url, "sa", "")
                .locations("classpath:db/migration/h2")
                .baselineOnMigrate(true)
                .baselineVersion("1")
                .load()
                .migrate();

        assertEquals(List.of("1|SQL|true", "2|SQL|true", "3|SQL|true", "4|SQL|true",
                "7|SQL|true", "9|SQL|true", "12|SQL|true", "13|SQL|true",
                "14|SQL|true", "15|SQL|true", "16|SQL|true", "18|SQL|true", "19|SQL|true", "20|SQL|true",
                "21|SQL|true", "22|SQL|true", "23|SQL|true"), history(url),
                "发布基线 + 受控增量：Flyway 历史应顺序记录 V1、V2、V3、V4、V7、V9、V12、V13、V14、V15、V16、V18、V19、V20、V21、V22 与 V23 各一条");
        assertTrue(uniqueKeyContains(url, "UK_CONFIG_DATA_KEY_VERSION", "TENANT_ID"),
                "V2 必须把 tenant_id 纳入 config_data 唯一键");

        assertTrue(tableExists(url, "MODEL_QUOTA"), "开源额度表必须建在 V1 基线里");
        assertFalse(tableExists(url, "MODEL_PRICE"), "单价属商业能力，开源基线不得含 model_price");
        for (String column : List.of("PRICE_INPUT_SNAPSHOT", "PRICE_OUTPUT_SNAPSHOT",
                "PRICE_VERSION", "PRICE_MISSING")) {
            assertTrue(columnExists(url, "TOKEN_USAGE", column),
                    "成交价快照列 " + column + " 必须由 V1 直接建出（原 V3 已并入）");
        }
        assertTrue(indexExists(url, "IDX_CB_METRICS_ADJUSTMENT_APPLIED"),
                "#653 过滤索引必须由 V1 直接建出（原 V2 已并入）");
        assertTrue(enumContains(url, "PRICING_RULE_CHANGED")
                        && enumContains(url, "QUOTA_AMOUNT_CHANGED"),
                "V3 必须把计价/额度审计事件加入 security_audit.event_type 白名单");
        // V7（P14）：登录保护单行配置表 + 三个审计事件扩白名单（19→22）
        assertTrue(tableExists(url, "SECURITY_LOGIN_GUARD_CONFIG"),
                "V7 必须建 security_login_guard_config 单行配置表");
        for (String event : List.of("BRUTE_FORCE_ATTEMPT", "LOGIN_GUARD_CONFIG_CHANGED", "LOGIN_GUARD_UNLOCKED")) {
            assertTrue(enumContains(url, event),
                    "V7 必须把登录保护审计事件 " + event + " 加入 security_audit.event_type 白名单");
        }
        // V20（运行时配置 DB 兜底）：键值表 + 四列
        assertTrue(tableExists(url, "RUNTIME_CONFIG"), "V20 必须建 runtime_config 兜底表");
        for (String column : List.of("CONFIG_KEY", "CONFIG_VALUE", "UPDATED_BY", "UPDATED_AT")) {
            assertTrue(columnExists(url, "RUNTIME_CONFIG", column),
                    "V20 必须给 runtime_config 建列 " + column);
        }
        // V21（OSS 基础价表）：模型名主键 + 输入/输出/缓存三价 + 时间戳（nullable，Entity 手动 set）
        assertTrue(tableExists(url, "OSS_MODEL_PRICE"), "V21 必须建 oss_model_price 基础价表");
        for (String column : List.of("MODEL_NAME", "SERVICE_TYPE", "PRICE_INPUT", "PRICE_OUTPUT",
                "PRICE_CACHE", "CURRENCY", "ENABLED", "DESCRIPTION", "CREATED_AT", "UPDATED_AT")) {
            assertTrue(columnExists(url, "OSS_MODEL_PRICE", column),
                    "V21 必须给 oss_model_price 建列 " + column);
        }
        // V4（P19 方案 A）：计数器表 + 熔断/限速版本列
        assertTrue(tableExists(url, "CONFIG_VERSION_COUNTER"),
                "V4 必须建 config_version_counter 计数器表（版本分配与快照清理解耦）");
        assertTrue(columnExists(url, "INSTANCE_CIRCUIT_BREAKER", "VERSION")
                        && columnExists(url, "INSTANCE_RATE_LIMIT", "VERSION"),
                "V4 必须给熔断/限速两表加 version 列，否则无法纳入跨副本版本比较");
        // V9（P16）：异常事件归属两列 + 两个索引
        for (String column : List.of("USER_ID", "API_KEY_ID")) {
            assertTrue(columnExists(url, "EXCEPTION_EVENTS", column),
                    "V9 必须给 exception_events 加归属列 " + column);
        }
        assertTrue(indexExists(url, "IDX_EXCEPTION_USER") && indexExists(url, "IDX_EXCEPTION_API_KEY"),
                "V9 必须为归属两列建索引");
        // V12（P9-4）：失败链路排障归档表，只做 7 天留存，不得含哈希/签名字段
        assertTrue(tableExists(url, "TRACE_ARCHIVE"), "V12 必须建 trace_archive 归档表");
        for (String column : List.of("TRACE_ID", "CREATED_AT", "SERVICE", "OPERATION",
                "DURATION_MS", "STATUS_CODE", "ERROR_COUNT", "SPANS_JSON")) {
            assertTrue(columnExists(url, "TRACE_ARCHIVE", column),
                    "V12 归档表缺列 " + column);
        }
        assertTrue(indexExists(url, "IDX_TRACE_ARCHIVE_CREATED_AT"),
                "V12 必须为归档表建清理索引");
        // V13（P9-3）：只给 config_audit_log 加 trace_id，不动 config_change_audit_log
        assertTrue(columnExists(url, "CONFIG_AUDIT_LOG", "TRACE_ID"),
                "V13 必须给 config_audit_log 加 trace_id");
        assertTrue(indexExists(url, "IDX_CONFIG_AUDIT_TRACE_ID"),
                "V13 必须为 config_audit_log.trace_id 建反查索引");
        // V15（P17）：SLA 机器身份三表
        assertTrue(tableExists(url, "SLA_SERVICE_ACCOUNTS"), "V15 必须建 sla_service_accounts 表");
        assertTrue(tableExists(url, "SLA_BOOTSTRAP_TOKENS"), "V15 必须建 sla_bootstrap_tokens 表");
        assertTrue(tableExists(url, "SLA_REFRESH_TOKENS"), "V15 必须建 sla_refresh_tokens 表");
        for (String column : List.of("TOKEN_HASH", "EXPIRES_AT", "USED_AT", "REVOKED_AT", "ALLOWED_IP")) {
            assertTrue(columnExists(url, "SLA_BOOTSTRAP_TOKENS", column),
                    "V15 一次性令牌表缺列 " + column);
        }
        assertTrue(columnExists(url, "SLA_REFRESH_TOKENS", "ABSOLUTE_EXPIRES_AT"),
                "V15 refresh 表必须有绝对有效期列，防滚动续期等于永不过期");
        // V16（T0.1/G1）：两张账本表各加四个任务归因标签列（全 nullable）
        for (String table : List.of("TOKEN_USAGE", "QUOTA_LEDGER")) {
            for (String column : List.of("TASK_ID", "BUSINESS_LINE", "FEATURE", "COST_CENTER")) {
                assertTrue(columnExists(url, table, column),
                        "V16 必须给 " + table + " 加归因标签列 " + column);
            }
        }
        // V18（T4.10/S8）：token_usage 五个省钱归因列（cache_hit_tokens 走 metadata 单口径）
        for (String column : List.of("SAVING_APPLIED", "ORIGINAL_MODEL", "ROUTED_MODEL",
                "SAVED_AMOUNT", "PRICE_SOURCE")) {
            assertTrue(columnExists(url, "TOKEN_USAGE", column),
                    "V18 必须给 TOKEN_USAGE 加省钱归因列 " + column);
        }
        // V19（画像整合）：两张全局配置表（画像 + 场景模板），各带 source/version/enabled
        assertTrue(tableExists(url, "MODEL_CAPABILITY_PROFILE"), "V19 必须建 model_capability_profile 表");
        for (String column : List.of("CANONICAL_ID", "ALIASES", "STRENGTHS", "USE_CASES",
                "SOURCE", "VERSION", "ENABLED", "UPDATED_AT")) {
            assertTrue(columnExists(url, "MODEL_CAPABILITY_PROFILE", column),
                    "V19 画像表缺列 " + column);
        }
        assertTrue(tableExists(url, "SCENARIO_TEMPLATE"), "V19 必须建 scenario_template 表");
        for (String column : List.of("ID", "SELECTION_JSON", "POOL_JSON", "RULES_JSON",
                "CACHE_JSON", "SOURCE", "VERSION", "ENABLED", "UPDATED_AT")) {
            assertTrue(columnExists(url, "SCENARIO_TEMPLATE", column),
                    "V19/V23 模板表缺列 " + column);
        }
    }

    // ==================== helpers ====================

    private static List<Integer> migrationVersions(final String dialect) throws IOException {
        Resource[] resources = new PathMatchingResourcePatternResolver()
                .getResources("classpath*:db/migration/" + dialect + "/V*.sql");
        List<Integer> versions = new ArrayList<>();
        for (Resource resource : resources) {
            Matcher matcher = VERSION_PATTERN.matcher(String.valueOf(resource.getFilename()));
            if (matcher.find()) {
                versions.add(Integer.parseInt(matcher.group(1)));
            }
        }
        versions.sort(Integer::compareTo);
        return versions;
    }

    private static List<String> history(final String url) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Connection c = DriverManager.getConnection(url, "sa", "");
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT version || '|' || type || '|' "
                     + "|| lower(CAST(success AS VARCHAR)) FROM flyway_schema_history "
                     + "WHERE version IS NOT NULL ORDER BY installed_rank")) {
            while (rs.next()) {
                rows.add(rs.getString(1));
            }
        }
        return rows;
    }

    private static boolean enumContains(final String url, final String value) throws SQLException {
        try (Connection c = DriverManager.getConnection(url, "sa", "");
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM INFORMATION_SCHEMA.ENUM_VALUES "
                             + "WHERE ENUM_IDENTIFIER = (SELECT CAST(DTD_IDENTIFIER AS INT) "
                             + "FROM INFORMATION_SCHEMA.COLUMNS "
                             + "WHERE TABLE_NAME = 'security_audit' AND COLUMN_NAME = 'event_type') "
                             + "AND VALUE_NAME = ?")) {
            ps.setString(1, value);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getLong(1) > 0;
            }
        }
    }

    private static long count(final String url, final String sql, final String... args)
            throws SQLException {
        try (Connection c = DriverManager.getConnection(url, "sa", "");
             var prepared = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                prepared.setString(i + 1, args[i]);
            }
            try (ResultSet rs = prepared.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static boolean tableExists(final String url, final String table) throws SQLException {
        return count(url, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES "
                + "WHERE UPPER(TABLE_SCHEMA) = 'PUBLIC' AND UPPER(TABLE_NAME) = ?", table) > 0;
    }

    private static boolean columnExists(final String url, final String table,
                                        final String column) throws SQLException {
        return count(url, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
                + "WHERE UPPER(TABLE_NAME) = ? AND UPPER(COLUMN_NAME) = ?", table, column) > 0;
    }

    private static boolean indexExists(final String url, final String index) throws SQLException {
        return count(url, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.INDEXES "
                + "WHERE UPPER(INDEX_NAME) = ?", index) > 0;
    }

    private static boolean uniqueKeyContains(final String url, final String constraint,
                                             final String column) throws SQLException {
        return count(url, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.KEY_COLUMN_USAGE "
                + "WHERE UPPER(TABLE_SCHEMA) = 'PUBLIC' AND UPPER(CONSTRAINT_NAME) = ? "
                + "AND UPPER(COLUMN_NAME) = ?", constraint, column) > 0;
    }
}
