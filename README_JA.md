<div align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="EraTW Pocket" width="120">

# EraTW Pocket

[简体中文](README.md) | [English](README_EN.md) | **日本語**

[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-263146?style=flat-square)](LICENSE)
[![CI](https://github.com/Poboking/eratw-pocket/actions/workflows/ci.yml/badge.svg)](https://github.com/Poboking/eratw-pocket/actions/workflows/ci.yml)
![Platform](https://img.shields.io/badge/platform-Android_5.0%2B_API_21-3DDC84?style=flat-square)
![PRs Welcome](https://img.shields.io/badge/PRs-welcome-brightgreen?style=flat-square)
![players](https://img.shields.io/endpoint?url=https%3A%2F%2Feratw-android.asia%2Fplayers)
![active today](https://img.shields.io/endpoint?url=https%3A%2F%2Feratw-android.asia%2Fplayers%3Fmetric%3Dactive)
![downloads](https://img.shields.io/github/downloads/Poboking/eratw-pocket/total)

**EraTW の Android ネイティブ移植版 —— エミュレータ不要、インストールしてすぐ遊べます。**

<sup>本資料は学習および交流を目的としてのみ提供されています。ダウンロード後24時間以内に削除してください。営利目的での使用は禁止します。利用により生じたいかなる結果についても、利用者ご自身が責任を負うものとします。</sup>

</div>

## ダウンロード

現在の安定版：**v0.2.490**（Android 5.0 以上）。

[**最新安定版 APK をダウンロード**](https://github.com/Poboking/eratw-pocket/releases/latest) · [リリースノート](https://github.com/Poboking/eratw-pocket/releases/tag/v0.2.490)

GitHub からのダウンロードが遅い場合はミラーをご利用ください（同一ファイル・SHA-256 一致）：
<https://eratw-android.asia/updates/eraTW4.981-261116-EAGLOV3-0.2.490+34-90e9cb2-full-8ff75141.apk>

上書きインストールで更新できます。アンインストールはしないでください（セーブと展開済みアセットが消えます）。

## 特徴

- **ネイティブ実行**：エミュレータを使わず、EraTW をバイトコードのまま直接実行します。
- **完全な再現**：立ち絵、背景、BGM と効果音、口上イベント、セーブに対応。
- **拡張対応**：口上パック、Mod、ワークショップのリソースパック。
- **内蔵メンテナンス**：アプリ内アップデート確認、クラッシュレポート、ローカルエラーキュー。
- **多言語 UI**：簡体字中国語 / English / 日本語。

## 動作環境

- Android 5.0（API 21）以上。
- 初回起動時にゲーム素材を展開します。約 2 GB の空き容量を確保してください。

## プロジェクト構成

本リポジトリは Android シェル（Compose UI、素材展開、セーブ、音声、設定）です。
ゲームの意味論は [Kotera](https://github.com/Poboking/Kotera) エンジンが提供します。
ゲーム本体は含まれないため、適法に入手した EraTW データをご用意ください。

## ソースからのビルド

エンジンは `Kotera/` に Git サブモジュールとして入っているため、クローン時に一緒に取得します：

```bash
git clone --recurse-submodules https://github.com/Poboking/eratw-pocket.git
# 既存のクローン：
git submodule update --init --recursive
```

その後リポジトリ直下で `./gradlew :app:assembleDebug -PeratwSkipAssets` を実行します
（JDK 17 と Android SDK が必要）。GitHub の「Download ZIP」にはサブモジュールの内容が
含まれないため、そのままビルドするとエンジンが見つからず失敗します。上記のクローンをお使いください。

## ゲームデータとライセンス

本リポジトリは EraTW のゲームデータ（スクリプト、画像、音声、セーブ、設定）を
配布しません。適法に入手したデータをご用意ください。データはビルド時に変数経由で
取り込まれ、リポジトリには入りません。

## 状態とフィードバック

本プロジェクトは安定メンテナンス段階にあります。不具合修正と互換性改善を優先し、
破壊的変更はマイナーバージョンを上げて行います。Issue と Pull Request を歓迎します。
ゲーム内の挙動を報告する際は、オリジナル（Emuera / PC 版）での挙動も併記してください。
問題がシェル側かエンジン側かを切り分けやすくなります。

## 謝辞

- **Kotera のコントリビューター** —— ゲーム意味論の権威ある定義。
- **MinorShift** と **妊）|дﾟ)の中の人** —— Emuera の作者。互換性の参照先です。
- **まだ名前は無い人** ほか EraTW の創作者の皆様 —— 口上、イベント、データ、ドキュメント。
- era コミュニティのスクリプト作者、コンテンツ作者、ツールメンテナーの皆様。

上記の謝辞は、第三者の素材に関する著作権・ライセンス条件を変更するものではありません。

## ライセンス

[GPL-3.0](LICENSE)。エンジンリポジトリ Kotera は MIT ライセンスです（互換性があり、組み合わせは合法）。
Emuera の帰属表示は [NOTICE.md](https://github.com/Poboking/Kotera/NOTICE.md) を参照してください。
ゲーム本体の著作権は原作者に帰属し、本リポジトリとエンジンリポジトリのいずれも含みません。
