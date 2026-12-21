-- 站点/玩家精确计数器（2026-12-18）：解决 /players 与 /site/stats 依赖 R2 list 分页上限
-- （玩家 10k、今日活跃 5k、访客/下载各 5k）与 50 子请求挤压的静默截断。
-- 写入面仍先写 R2（兼容旧读法与回退），再 best-effort INSERT OR IGNORE 进下表；
-- 触发器原子累加 site_daily / site_totals。D1 免费 100,000 行写/日，心跳 ~460/日量级充裕。
-- 执行：wrangler d1 execute eratw-telemetry --remote --file=migrations/0003_site_counters.sql
CREATE TABLE IF NOT EXISTS site_players (
  id TEXT PRIMARY KEY,
  first_day TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS site_active (
  day TEXT NOT NULL,
  id TEXT NOT NULL,
  PRIMARY KEY (day, id)
);

CREATE TABLE IF NOT EXISTS site_visitors (
  id TEXT PRIMARY KEY,
  first_day TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS site_downloaders (
  id TEXT PRIMARY KEY,
  first_day TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS site_daily (
  day TEXT PRIMARY KEY,
  new_players INTEGER NOT NULL DEFAULT 0,
  dau INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS site_totals (
  key TEXT PRIMARY KEY,
  value INTEGER NOT NULL DEFAULT 0
);

INSERT OR IGNORE INTO site_totals (key, value) VALUES ('players', 0);
INSERT OR IGNORE INTO site_totals (key, value) VALUES ('visitors', 0);
INSERT OR IGNORE INTO site_totals (key, value) VALUES ('downloaders', 0);

CREATE TRIGGER IF NOT EXISTS trg_site_players_ins AFTER INSERT ON site_players BEGIN
  INSERT INTO site_daily (day, new_players, dau) VALUES (NEW.first_day, 1, 0)
    ON CONFLICT(day) DO UPDATE SET new_players = new_players + 1;
  INSERT INTO site_totals (key, value) VALUES ('players', 1)
    ON CONFLICT(key) DO UPDATE SET value = value + 1;
END;

CREATE TRIGGER IF NOT EXISTS trg_site_active_ins AFTER INSERT ON site_active BEGIN
  INSERT INTO site_daily (day, new_players, dau) VALUES (NEW.day, 0, 1)
    ON CONFLICT(day) DO UPDATE SET dau = dau + 1;
END;

CREATE TRIGGER IF NOT EXISTS trg_site_visitors_ins AFTER INSERT ON site_visitors BEGIN
  INSERT INTO site_totals (key, value) VALUES ('visitors', 1)
    ON CONFLICT(key) DO UPDATE SET value = value + 1;
END;

CREATE TRIGGER IF NOT EXISTS trg_site_downloaders_ins AFTER INSERT ON site_downloaders BEGIN
  INSERT INTO site_totals (key, value) VALUES ('downloaders', 1)
    ON CONFLICT(key) DO UPDATE SET value = value + 1;
END;

CREATE INDEX IF NOT EXISTS idx_site_active_day ON site_active(day);
CREATE INDEX IF NOT EXISTS idx_site_players_first_day ON site_players(first_day);