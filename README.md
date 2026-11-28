# Code Roam

Android端末だけで clone → Claude Code による実装 → ファイル・Git差分確認 → localhostプレビュー → commit/push まで行うための、縦持ち・日本語フリック入力優先の Android IDE。

**現在地: 実装着手可（v0.8）。** 製品UIは未実装、実機検証（P0）は並行中。ライセンス: MIT。

## 資料
作業は [AGENTS.md](AGENTS.md) から読み始める。

| 資料 | 役割 |
|---|---|
| [docs/SPECIFICATION.md](docs/SPECIFICATION.md) | 機能・画面・受入条件の正本 |
| [docs/DECISIONS.md](docs/DECISIONS.md) | 設計判断と変更制約 |
| [docs/DESIGN.md](docs/DESIGN.md) | 構成・通信・セキュリティ |
| [docs/SETUP.md](docs/SETUP.md) | 初回セットアップの実装契約 |
| [docs/ROADMAP.md](docs/ROADMAP.md) | 作業順序・検証記録 |
| [docs/IMPLEMENTATION-PLAN.md](docs/IMPLEMENTATION-PLAN.md) | 実装計画（タスク・画面別仕様・テスト） |
| [docs/P0-VERIFICATION.md](docs/P0-VERIFICATION.md) | Phase 0 実機検証の手順 |
| [docs/QA-CHECKLIST.md](docs/QA-CHECKLIST.md) | 受入条件と検証手段 |
| [docs/DEV-ENVIRONMENT.md](docs/DEV-ENVIRONMENT.md) | Mac の開発・テスト環境 |
| [docs/RELEASE.md](docs/RELEASE.md) | 署名鍵・リリース手順 |
| [docs/wireframes.html](docs/wireframes.html) | 操作モック（実装ではない） |
| [history.md](history.md) | 引き継ぎパッケージの版履歴 |

## リポジトリ構成
```
core/setup/   純Kotlin: 自動判定(SetupJudge)、ペアリング証明、公開鍵/指紋、準備コマンド生成（JUnit）
p0probe/      Phase 0 実機検証用の最小Androidアプリ（製品UIではない）
scripts/      VM側準備スクリプト coderoam-setup.sh（APKにアセットとして同梱）
testenv/      テスト用SSHサーバー（Docker, Debian bookworm, user droid）
docs/         設計資料
```
本格UI（`app/`、`core/ssh` など DESIGN.md §10 の残り）は P0 合格後に追加する。

## ビルド
前提: JDK 17、Android SDK（Platform 37.0）。

```sh
export JAVA_HOME=$(/usr/libexec/java_home -v 17 2>/dev/null || echo /opt/homebrew/opt/openjdk@17)
echo "sdk.dir=$HOME/Library/Android/sdk" > local.properties   # 初回のみ（コミットしない）
sdkmanager "platforms;android-37.0"                            # 未導入なら

./gradlew :core:setup:test          # 単体テスト
./gradlew :p0probe:assembleDebug    # p0probe/build/outputs/apk/debug/p0probe-debug.apk
```

## 守ること（抜粋）
code-server不使用／Termux・外部PCを勝手に必須化しない／SSHホスト鍵検証を省略しない／秘密鍵・トークンをコミット・出力しない／Claudeの承認を自動バイパスしない／IME変換途中の文字を送らない／モックを実機成功と報告しない。詳細は AGENTS.md。
