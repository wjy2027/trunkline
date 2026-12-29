-- V22：审计事件白名单扩容 + 注入/输出扫描可观测（v0.5.0 守得更牢）
--
-- 背景：三个安全事件此前不在库级白名单（V14 后为 31 项），落库链路
-- AuditEntityMapper.parseEventType 的 valueOf 失败后静默回落 SYSTEM_MAINTENANCE，
-- 造成审计口径失真：
--   1. INJECTION_DETECTION —— G10 注入检测命中（InjectionDetectionFilter），
--      自上线起一直以 SYSTEM_MAINTENANCE 类型失真落库；
--   2. RESPONSE_SANITIZATION —— 响应脱敏命中（ResponseSanitizationFilter），
--      同样回落失真；
--   3. OUTPUT_MODERATION_HIT —— 输出扫描命中（W3 新事件，默认关灰度）。
--
-- 本迁移把三者加入白名单，配合本版对两处失真链路的修复（字符串改枚举常量、
-- parseEventType 回落分支补 rawEventType 留痕），注入/脱敏/输出扫描命中从此
-- 以正确类型落 security_audit，并可在告警中心（/api/monitoring/alerts）按
-- alertType=INJECTION_DETECTION 等筛选。
--
-- 历史数据边界（诚实声明）：V22 前已落库的注入/脱敏命中已是 SYSTEM_MAINTENANCE
-- 类型，本迁移不回写不重标（哈希链 + 零存量纪律）；链上 metadata（rules /
-- resource 键）可回溯，库内查询面不可。
--
-- H2 ENUM 按 ordinal 存值：新值只能追加到 V14 那 31 项末尾，不得插在中间，
-- 否则存量行 ordinal 映射错位、读出的事件类型全乱（同 V3/V7/V14 注释）。
alter table security_audit alter column event_type set data type
    enum ('API_KEY_CREATED','API_KEY_EXPIRED','API_KEY_REVOKED','API_KEY_UPDATED','API_KEY_USED','AUTHENTICATION_FAILED','AUTHORIZATION_FAILED','DATA_SANITIZATION','JWT_TOKEN_EXPIRED','JWT_TOKEN_ISSUED','JWT_TOKEN_REFRESHED','JWT_TOKEN_REVOKED','JWT_TOKEN_VALIDATED','SECURITY_ALERT','SUSPICIOUS_ACTIVITY','SYSTEM_CLEANUP','SYSTEM_MAINTENANCE','PRICING_RULE_CHANGED','QUOTA_AMOUNT_CHANGED','BRUTE_FORCE_ATTEMPT','LOGIN_GUARD_CONFIG_CHANGED','LOGIN_GUARD_UNLOCKED','FULL_CONTENT_ACCESS','MONITORING_CONFIG_CHANGED','SLA_BOOTSTRAP_ISSUED','SLA_BOOTSTRAP_CONSUMED','SLA_REFRESH','SLA_CREDENTIAL_REVOKED','SLA_ACCOUNT_CREATED','SLA_ACCOUNT_DISABLED','SLA_ACCOUNT_ENABLED','INJECTION_DETECTION','RESPONSE_SANITIZATION','OUTPUT_MODERATION_HIT');
alter table security_audit alter column event_type set not null;
