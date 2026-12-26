# 隐私与统计说明 / Privacy and Statistics

[简体中文](#统计说明与隐私) · [English](#statistics-and-privacy) · [日本語](#統計とプライバシー)

本文与三语 README 中的隐私说明同源同步；游戏内可随时在 **设置 → 关于 → 匿名玩家数统计** 关闭统计。

## 统计说明与隐私

顶部徽章展示的使用数据来自应用运行统计与分发渠道记录，仅用于了解项目使用情况和改善产品体验，具体口径如下：

- **累计玩家（`players`）**：统计的是累计上报过活跃记录的**去重安装实例数**，不代表独立自然人人数。同一玩家使用多台设备，或在卸载重装、清除应用数据后，会被计为新的安装实例（徽章名称沿用历史标签 `players`）。
- **今日活跃（`active today`）**：统计的是当前 **UTC 自然日**（北京时间 08:00 至次日 08:00）内成功上报过心跳的去重安装实例数，不是实时在线人数。应用在进入游戏装载与回到前台时尝试上报（两次成功上报间隔至少 20 小时）；关闭统计、当天未打开游戏或上报失败的实例不计入。
- **下载量（`downloads`）**：GitHub Releases 上各版本 APK 附件的累计下载次数，重复下载会重复计数，不含镜像站下载，也不等同于实际安装量或独立用户数。

关于「匿名」：客户端在首次上报时会用系统安全随机数生成一枚持久化的安装 ID（32 字节随机值的十六进制串），与 Android ID、设备序列号、账号、位置或存档无关。上报请求体仅包含固定类型字段（`player-presence`）和这枚随机 ID，服务端应用代码不写入 IP、UA、客户端时间或应用版本号。由于该 ID 在同一安装生命周期内持续复用，严格来说属于**去标识化的安装实例统计**，而非完全无标识的匿名统计。

- **标识符与数据保留**：安装 ID 保存在应用本地偏好中，应用内「恢复默认设置」会保留它以维持去重口径；服务端在 R2 账本与 D1 计数视图中以该 ID 作为去重键，其中 R2 按日记录的活跃账本对象（`active/<UTC 日>/<id>`）按存储桶生命周期规则在 **21 天后过期清理**。公开徽章与公开查询接口只返回汇总数字，不暴露任何单个 ID。
- **关闭方式**：统计默认开启，可在 **设置 → 关于 → 匿名玩家数统计** 随时关闭。关闭后不再发送统计请求，也不再触发新 ID 生成，不影响任何游戏功能（此前已计入累计集合的历史去重键不回溯删除）。未配置上报端点的自编译包不会发送任何统计请求。

---

## Statistics and Privacy

Usage figures shown in the top badges come from runtime statistics and distribution channel records, and are used only to understand adoption and improve the product:

- **Players (`players`)**: counts **deduplicated installation instances** that have reported presence at least once, not individual human beings. The same person using multiple devices, or uninstalling/reinstalling or clearing app data, produces new installation instances (the badge label keeps the historical name `players`).
- **Active today (`active today`)**: counts deduplicated installation instances that successfully sent a heartbeat during the current **UTC calendar day** (08:00 to 08:00 next day Beijing time, UTC+8) — not the number of users online right now. Heartbeats are attempted when game assets begin loading and when the app returns to the foreground (at least 20 hours between successful pings). Instances with statistics disabled, not opened that day, or failing to report are not counted.
- **Downloads (`downloads`)**: total download count of APK assets across GitHub Releases, including repeated downloads. It excludes downloads from our mirror and does not equal actual installs or unique users.

On "anonymous": on first report, the app generates a persistent installation ID from secure random bytes (32 bytes as 64 hex characters). It is unrelated to Android ID, hardware serials, accounts, location, or saves. The request body contains only a fixed type field (`player-presence`) and this random ID, and the server application code does not store IP addresses, user agents, client timestamps, or app versions. Because the ID is reused throughout the lifetime of an installation, this is strictly speaking **pseudonymous installation-instance telemetry**, not completely identifier-free anonymity.

- **Identifier and data retention**: the installation ID is kept in local app preferences, and in-app "reset to default settings" preserves it so resets do not inflate counts. On the server it serves as a deduplication key in the R2 ledger and D1 counter views; R2 daily ledger objects (`active/<UTC day>/<id>`) expire after **21 days** under the bucket lifecycle rule. Public badges and public endpoints return aggregate numbers only, never individual IDs.
- **Opting out**: statistics are on by default and can be switched off at any time in **Settings → About → Anonymous player count**. Once disabled, no statistics requests are sent and no new IDs are generated, with zero impact on gameplay (deduplication keys already recorded previously are not retroactively deleted). Self-built packages without a reporting endpoint configured send no statistics requests at all.

---

## 統計とプライバシー

上部のバッジに表示される利用データは、アプリの稼働統計と配布チャネルの記録に基づくもので、プロジェクトの利用状況の把握と体験改善のためにのみ使用します。集計の定義は以下の通りです。

- **累計プレイヤー（`players`）**：活動記録を一度以上送信した**重複排除済みのインストールインスタンス数**であり、独立した自然人数ではありません。同一人物が複数台の端末を使ったり、アンインストール後の再インストールやアプリデータの消去を行ったりすると、別のインスタンスとして計上されます（バッジ名は従来のラベル `players` を使用しています）。
- **本日の活躍（`active today`）**：現在の **UTC 暦日**（日本時間では 09:00 から翌日 09:00、北京時間では 08:00 から翌日 08:00）内に少なくとも 1 回ハートビートの送信に成功した重複排除済みインスタンス数です。リアルタイムの同時接続人数ではありません。ゲーム素材の読み込み開始時とアプリのフォアグラウンド復帰時に送信を試みます（成功した送信間の最小間隔は 20 時間）。統計をオフにしている場合、その日に起動していない場合、送信に失敗した場合はカウントされません。
- **ダウンロード数（`downloads`）**：GitHub Releases 上の各 APK ファイルの累計ダウンロード回数です。同一ユーザーの繰り返しダウンロードも含まれ、ミラーサイト経由のダウンロードは含まれません。実際のインストール数やユニークユーザー数とは一致しません。

「匿名」について：クライアントは初回送信時に OS の安全な乱数から永続的なインストール ID（32 バイトの乱数を 16 進文字列化したもの）を生成します。この ID は Android ID、端末シリアル番号、アカウント、位置情報、セーブデータとは無関係です。送信リクエストの本文に含まれるのは固定の種別フィールド（`player-presence`）とこのランダム ID のみであり、サーバー側のアプリケーションコードは IP アドレス、User-Agent、端末側の時刻、アプリのバージョン番号を保存しません。この ID は同じインストールの寿命中に繰り返し使われるため、厳密には完全に識別子を持たない匿名統計ではなく、**擬名化されたインストール単位の統計**です。

- **ID とデータの保持**：インストール ID はアプリのローカル設定領域に保存され、アプリ内の「設定を初期化」でも二重計上を防ぐために保持されます。サーバー側では R2 の台帳と D1 の集計ビューで重複排除キーとして使われ、R2 の日次アクティブ台帳オブジェクト（`active/<UTC 日>/<id>`）はバケットのライフサイクル規則により **21 日後に期限切れで削除**されます。公開バッジと公開クエリ API が返すのは集計値のみで、個別の ID は一切含まれません。
- **オフにする方法**：統計は既定でオンです。**設定 → 情報 → 匿名プレイヤー数**からいつでもオフにできます。オフにすると統計リクエストの送信と新しい ID の生成は行われなくなり、ゲーム機能にも影響しません（過去に累計へ計上された重複排除キーは遡って削除されません）。レポート送信先が設定されていない自ビルド版では、統計リクエストは一切送信されません。