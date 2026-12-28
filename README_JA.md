<div align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="EraTW Pocket" width="120">

# EraTW Pocket

[简体中文](README.md) | [English](README_EN.md) | **日本語**

[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-263146?style=flat-square)](LICENSE)
[![CI](https://img.shields.io/github/actions/workflow/status/Poboking/eratw-pocket/ci.yml?branch=main&style=flat-square&label=CI)](https://github.com/Poboking/eratw-pocket/actions/workflows/ci.yml)
[![Platform](https://img.shields.io/badge/platform-Android_7.0%2B_API_24-3DDC84?style=flat-square)](docs/faq.md)
[![PRs Welcome](https://img.shields.io/badge/PRs-welcome-brightgreen?style=flat-square)](https://github.com/Poboking/eratw-pocket/pulls)
[![players](https://img.shields.io/endpoint?url=https%3A%2F%2Feratw-android.asia%2Fplayers&style=flat-square)](#統計とプライバシー)
[![active today](https://img.shields.io/endpoint?url=https%3A%2F%2Feratw-android.asia%2Fplayers%3Fmetric%3Dactive&style=flat-square)](#統計とプライバシー)
[![downloads](https://img.shields.io/github/downloads/Poboking/eratw-pocket/total?style=flat-square)](https://github.com/Poboking/eratw-pocket/releases)

**EraTW Android 移植版。**

<sub>エミュレータ不要。Android 上でネイティブに EraTW を動かし、スマホを開けばいつでも冒険を続けられます。</sub>


</div>

EraTW Pocket は、Android 向けの EraTW ネイティブ移植プロジェクトです。この古典的な文字ゲームを PC 環境やエミュレータへの依存から解放し、より多くのプレイヤーがスマホで EraTW を楽しめるようにすることを目指しています。

本プロジェクトは自主開発のエンジン [Kotera](https://github.com/Poboking/Kotera) を基盤としており、原作のゲーム体験の再現を目指しつつ、モバイル端末に適した使いやすさを追求しています。

## ダウンロードとインストール

現在の安定版：**v0.2.490**

- [**最新安定版 APK をダウンロード（GitHub Releases）**](https://github.com/Poboking/eratw-pocket/releases/latest) · [リリースノート](https://github.com/Poboking/eratw-pocket/releases/tag/v0.2.490) · [すべてのリリース](https://github.com/Poboking/eratw-pocket/releases)
- GitHub からのダウンロードが遅い地域では、[ミラー直リンク](https://eratw-android.asia/updates/eraTW4.981-261116-EAGLOV3-0.2.490+34-90e9cb2-full-8ff75141.apk)もご利用いただけます。

**インストール前の注意：**

- Android 7.0（API 24）以上が必要です。`arm64-v8a` および `armeabi-v7a` の端末に対応しています。
- 初回起動時に内蔵ゲームリソースの展開が行われます。約 **2 GB** の空きストレージを確保してください。
- 旧バージョンがインストールされている場合は、新しい APK をそのまま上書きインストールしてください。**先に旧バージョンをアンインストールしないでください**。アンインストールすると、ローカルのセーブデータと展開済みリソースが消去されます。
- よくある質問（セーブの PC 互換、素材・口上パックのインポートなど）は [FAQ トラブルシューティング](docs/faq.md)（中国語）をご覧ください。

## スクリーンショット

![Android 実機で動作する EraTW Pocket のタイトル画面](docs/images/screenshot-main.jpg)

## 特徴

- **Android ネイティブ動作**：エミュレータをインストールせずに、Android 端末上で直接 EraTW を実行します。
- **原作体験の再現**：ゲームスクリプト、立ち絵、背景、BGM・効果音、口上イベント、セーブ機能などの中核要素に対応しています。
- **拡張コンテンツ対応**：サードパーティ製の口上パック、Mod、創作工房（ワークショップ）リソースパックに対応し、ゲームの可能性を広げます。
- **便利なゲーム管理**：リソースのインポートやアプリ内アップデート確認などを備え、導入と管理の手間を減らします。
- **充実した実行環境**：クラッシュレポートとエラーログの仕組みを内蔵し、問題の特定と解決を助けます。
- **多言語 UI**：簡体字中国語・English・日本語に対応しています。

## プロジェクト構成

EraTW Pocket は、相互に連携する 2 つのオープンソースプロジェクトで構成されています。

| プロジェクト | 役割 |
|---|---|
| [EraTW Pocket](https://github.com/Poboking/eratw-pocket) | Android アプリ、画面と操作インターフェース、リソース管理、モバイルプラットフォームへの適合 |
| [Kotera](https://github.com/Poboking/Kotera) | ゲームスクリプトの実行とコアランタイムを担う ERA ゲームエンジン |

ゲームエンジンと Android アプリを分けて管理することで、エンジン自体の独立した発展と、将来の他プラットフォームや用途への展開を可能にしています。

## 開発とビルド

開発者からの貢献を歓迎しています。本プロジェクトは Kotlin で開発されており、Android ネイティブ技術を採用しています。

ローカルビルドには以下が必要です。

- JDK 17
- Android SDK

Kotera エンジンは Git サブモジュールとして含まれているため、サブモジュールごとクローンしてください。

```bash
git clone --recurse-submodules https://github.com/Poboking/eratw-pocket.git
```

すでにクローン済みの場合は、次を実行してください。

```bash
git submodule update --init --recursive
```

Debug 版をビルドします（`-PeratwSkipAssets` はゲームリソースを同梱しない開発・テスト用の指定です）。

```bash
./gradlew :app:assembleDebug -PeratwSkipAssets
```

GitHub の「Download ZIP」にはサブモジュールの内容が含まれず、そのままではエンジンソースが見つからず失敗します。上記のクローン方法をご利用ください。

不具合の報告は [Issue](https://github.com/Poboking/eratw-pocket/issues) へ、コードの貢献は [Pull Request](https://github.com/Poboking/eratw-pocket/pulls) へお寄せください。ゲーム内の挙動が原作と異なると思われる場合は、問題の特定を早めるため、PC 版（Emuera）での対照挙動もあわせてご記載ください。開発上の約束事・ビルドとテスト・協力のガイドラインは [CONTRIBUTING.md](CONTRIBUTING.md)、セキュリティ上の問題は [SECURITY.md](SECURITY.md) の手順で非公開にご報告ください。

## プロジェクトの状態

本プロジェクトは安定メンテナンス段階にあり、不具合の修正、互換性の改善、体験の最適化を継続的に行っています。

Android 環境での動作体験をさらに磨き上げるとともに、ゲームの拡張性を段階的に強化していく予定です。

## 統計とプライバシー

上部のバッジに表示される利用データは、アプリの稼働統計と配布チャネルの記録に基づくもので、プロジェクトの利用状況の把握と体験改善のためにのみ使用します。集計の定義は以下の通りです。

- **累計プレイヤー（`players`）**：活動記録を一度以上送信した**重複排除済みのインストールインスタンス数**であり、独立した自然人数ではありません。同一人物が複数台の端末を使ったり、アンインストール後の再インストールやアプリデータの消去を行ったりすると、別のインスタンスとして計上されます（バッジ名は従来のラベル `players` を使用しています）。
- **本日の活躍（`active today`）**：現在の **UTC 暦日**（日本時間では 09:00 から翌日 09:00、北京時間では 08:00 から翌日 08:00）内に少なくとも 1 回ハートビートの送信に成功した重複排除済みインスタンス数です。リアルタイムの同時接続人数ではありません。ゲーム素材の読み込み開始時とアプリのフォアグラウンド復帰時に送信を試みます（成功した送信間の最小間隔は 20 時間）。統計をオフにしている場合、その日に起動していない場合、送信に失敗した場合はカウントされません。
- **ダウンロード数（`downloads`）**：GitHub Releases 上の各 APK ファイルの累計ダウンロード回数です。同一ユーザーの繰り返しダウンロードも含まれ、ミラーサイト経由のダウンロードは含まれません。実際のインストール数やユニークユーザー数とは一致しません。

「匿名」について：クライアントは初回送信時に OS の安全な乱数から永続的なインストール ID（32 バイトの乱数を 16 進文字列化したもの）を生成します。この ID は Android ID、端末シリアル番号、アカウント、位置情報、セーブデータとは無関係です。送信リクエストの本文に含まれるのは固定の種別フィールド（`player-presence`）とこのランダム ID のみであり、サーバー側のアプリケーションコードは IP アドレス、User-Agent、端末側の時刻、アプリのバージョン番号を保存しません。この ID は同じインストールの寿命中に繰り返し使われるため、厳密には完全に識別子を持たない匿名統計ではなく、**擬名化されたインストール単位の統計**です。

- **ID とデータの保持**：インストール ID はアプリのローカル設定領域に保存され、アプリ内の「設定を初期化」でも二重計上を防ぐために保持されます。サーバー側では R2 の台帳と D1 の集計ビューで重複排除キーとして使われ、R2 の日次アクティブ台帳オブジェクト（`active/<UTC 日>/<id>`）はバケットのライフサイクル規則により **21 日後に期限切れで削除**されます。公開バッジと公開クエリ API が返すのは集計値のみで、個別の ID は一切含まれません。
- **オフにする方法**：統計は既定でオンです。**設定 → 情報 → 匿名プレイヤー数**からいつでもオフにできます。オフにすると統計リクエストの送信と新しい ID の生成は行われなくなり、ゲーム機能にも影響しません（過去に累計へ計上された重複排除キーは遡って削除されません）。レポート送信先が設定されていない自ビルド版では、統計リクエストは一切送信されません。

## 著作権について

本リポジトリのソースコードには、EraTW 本体（スクリプト、画像、音声、設定）や第三者のリソースは含まれていません。

ゲーム本体および第三者リソースの著作権は、それぞれの原作者に帰属します。本プロジェクトはこれらの著作権を主張するものではなく、既存のライセンスや利用条件を変更するものでもありません。

## コミュニティ派生プロジェクト

EraTW Pocket はオープンな開発形態を採用しています。コミュニティの開発者が本プロジェクトをもとに二次開発を行い、ゲーム体験の新たな可能性を探求してくれることを嬉しく思っています。

- **[eraTW-z](https://github.com/justfollow55/eraTW-z)** —— コミュニティ開発者 justfollow55（ziffun）が制作した非公式の改変版。

EraTW エコシステムの探求と貢献に感謝します！

## 謝辞

EraTW Pocket は、Era コミュニティが長年にわたって積み重ねてきた成果の上に成り立っています。

- **Kotera のコントリビューターの皆様**：ゲームエンジンとランタイムの提供。
- **MinorShift** 氏および **妊）|дﾟ)の中の人** 氏：Emuera の作者。ゲーム挙動の互換性を検証する基準となっています。
- **まだ名前は無い人** 氏：eraThe World（eraTW）の改変・製作者。
- **Era コミュニティの創作者の皆様**：口上、イベント、スクリプト、データ、ドキュメントを制作してくださったすべての方に感謝いたします。
- **すべてのプレイヤーと貢献者の皆様**：ご利用、フィードバック、テスト、そしてプロジェクトの改善にご参加いただいている皆様に感謝いたします。

## ライセンス

- 本リポジトリのコードは [GNU General Public License v3.0](LICENSE)（GPL-3.0）の下でライセンスされています。
- エンジンリポジトリ [Kotera](https://github.com/Poboking/Kotera) は [MIT ライセンス](https://github.com/Poboking/Kotera/blob/main/LICENSE)（GPL-3.0 と互換）です。
- 第三者のゲームデータ、素材および Mod コンテンツは、それぞれの作者が示す著作権・ライセンス条項に従います。
