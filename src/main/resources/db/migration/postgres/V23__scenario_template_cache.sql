-- V23：场景模板 cache 段持久化列（v0.5.0 W4.2 落地修复）
--
-- 背景与语义同 h2/V23__scenario_template_cache.sql：v0.5.0 模板市场 cache 段
-- 此前无持久化列，入库即丢、读库不回，apply 缓存配置从未真正落地。
--
-- 存量兼容：ADD COLUMN IF NOT EXISTS 对存量行填 NULL，读链按「无 cache 段」
-- 处理，不回写不补种。
alter table scenario_template add column if not exists cache_json text;
