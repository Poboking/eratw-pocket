# attic —— 暂不参与编译的过期测试（2026-12-12 迁移同步）

这 7 个 market 测试断言的是**上游已重构掉的 API**：MarketContract.DEFAULT_INDEX_URL 整个类在
当前 main 已不存在，MarketCopy.subtitle / installedEmptyHint / workshopEntrySummaryFormat 三个
文案字段也已并入新的形状表。上游在 92e0c54a（测试面 3965→129 的删减）里已一并移除同类用例。

保留原文件而不是直接删除，是为了后续「market 子系统测试重写」那一波能照着旧断言逐条改写成
新 API（比从零想断言更省）；本目录不在 sourceSets 里，不参与编译与 CI。

复归条件：market 测试重写落地后，逐个文件改写到新 API 并移回 src/test/kotlin/.../market/。
