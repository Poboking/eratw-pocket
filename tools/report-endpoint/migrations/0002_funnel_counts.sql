-- 更新漏斗计数（2026-12-18）：从 KV `funnel/` 键迁到独立 D1 `eratw-telemetry`。
-- 免费 KV 写额度 1,000 次/日；漏斗每批对当天各事件键读改写，日活 ~460 时
-- 每次冷启动/检查/下载结束各冲刷一次，单漏斗就能顶穿写闸。D1 免费 100,000 行写/日，
-- UPSERT 原子累加，且与错误报告用的 KV 额度彻底隔离。
-- 执行：wrangler d1 execute eratw-telemetry --remote --file=migrations/0002_funnel_counts.sql
-- 迁移旧键：tools/report-endpoint 的运维 Skill（cloud-ops）记录了从 KV `funnel/` 导入的步骤。
CREATE TABLE IF NOT EXISTS funnel_counts (
  day TEXT NOT NULL,
  name TEXT NOT NULL,
  count INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (day, name)
);