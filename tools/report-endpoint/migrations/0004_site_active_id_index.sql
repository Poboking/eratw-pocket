-- 2026-12-21 事故修复：site_active 主键为 (day, id)，原先没有 id 单列索引。
-- 审计用的 `SELECT ... FROM site_players p WHERE NOT EXISTS (SELECT 1 FROM site_active a WHERE a.id = p.id)`
-- 会退化为「玩家数 × 活跃行数」全表扫描（实测单次 rows_read = 23,315,939，打穿 D1 免费 5M/日额度）。
-- 补 id 索引后同类按玩家查活跃的查询走索引查找，不再随历史活跃总量线性膨胀。
-- 执行：wrangler d1 execute eratw-telemetry --remote --file=migrations/0004_site_active_id_index.sql
CREATE INDEX IF NOT EXISTS idx_site_active_id ON site_active(id);