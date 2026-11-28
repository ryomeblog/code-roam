# 開発環境（Mac）

## 前提
- **ディスク空き 10GB 以上**（エミュレータ起動と Docker に必要。2026-11-28 時点で 1.7GB しかなく、エミュレータは「not enough disk space」で起動不可）
- JDK 17：`/opt/homebrew/opt/openjdk@17`
- Android SDK が2つある：
  - ビルド用 `~/Library/Android/sdk`（`local.properties` の `sdk.dir`、Platform 37.0 導入済み）
  - エミュレータ用 `/opt/homebrew/share/android-commandlinetools`（emulator・android-36 system image・AVD `Pixel_10_API_36`）
- Docker：Rancher Desktop（`~/.rd/bin/docker`）
- Node.js（web/ のバンドル用）：v26 導入済み

## ビルド・テスト
```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
./gradlew test                      # JVM単体テスト
./gradlew :p0probe:assembleDebug    # P0プローブ
```

## エミュレータ（Pixel 10 / API 36）
```sh
export ANDROID_SDK_ROOT=/opt/homebrew/share/android-commandlinetools
$ANDROID_SDK_ROOT/emulator/emulator -avd Pixel_10_API_36 -no-snapshot-save &   # 画面不要なら -no-window
adb wait-for-device && adb shell getprop sys.boot_completed
```
注意：エミュレータでは Android 標準ターミナル（AVF）は使えない前提。端末内開発の経路は「外部SSH」プロファイルで Mac の test sshd に向けて代替検証する（実機合格の代わりにはならない）。

## テスト用SSHサーバー（Docker）
アプリと同じ `scripts/coderoam-setup.sh` を Debian bookworm・ユーザー `droid` で実行する。
```sh
# 1. Rancher Desktop を起動（GUI か `~/.rd/bin/rdctl start`）
# 2. アプリ（またはテスト）が生成した公開鍵とペアリングトークンを渡して起動
export CODEROAM_PUBKEY='ssh-ed25519 AAAA... coderoam-test'
export CODEROAM_PAIR_TOKEN='<43文字>'
docker compose -f testenv/compose.yaml up --build -d
# Mac から: 127.0.0.1:2222 / エミュレータから: 10.0.2.2:2222 / ユーザー droid
docker compose -f testenv/compose.yaml down
```
JVM結合テスト（P1-2 以降で実装）はテスト側で鍵・トークンを生成し、この compose を起動して実接続する（`./gradlew integrationTest`）。

## E2E（エミュレータ → test sshd）
1. エミュレータにアプリを入れ、詳細設定で「外部SSH」、ホスト `10.0.2.2`、ポート `2222`、ユーザー `droid` を保存
2. 「外部用コマンドをコピー」の内容から公開鍵とトークンを取り出して compose を起動（または起動済みコンテナ内で外部用コマンドを実行：`docker compose -f testenv/compose.yaml exec sshd bash`）
3. アプリに戻り、自動判定で「開発を始められます」になることを確認
