# 引き継ぎメモ（2026-11-29 時点・Claude Code → 次の担当）

作業ブランチ：`feature/p2-p4-app`（main 未マージ）。まず AGENTS.md・docs/IMPLEMENTATION-PLAN.md を読むこと。

## 状態
- P1（接続・自動判定セットアップ・プロジェクト・設定）：main に反映済み。
- P2〜P4（ターミナル・長文入力・ファイル/エディタ・clone・Git/差分・プレビュー）：実装済み、JVM テスト 72 件合格、`:app:assembleDebug` 成功。
  - core：`core/terminal`（tmux 専用ソケット `-L coderoam`、入力エンコード、UTF-8 分割復号）、`core/files`（atomic 保存・競合検知・検索）、`core/git`（porcelain v2・log グラフ・diff）、`core/preview`（SSH ローカル転送）。
  - web：`web/`（xterm.js 6.0.0 / CodeMirror 6、esbuild）。`cd web && npm ci && npm run build` で `app/src/main/assets/{terminal,editor}` を再生成（生成物はコミット済み）。
  - app：`ui/terminal`・`ui/files`・`ui/git`・`ui/preview`、`work/Workspace.kt`、`ui/web/BridgeWebView.kt`。
- P5：`.github/workflows/release.yml`（`vX.Y.Z` タグで署名済み APK を Releases へ）と `app/build.gradle.kts` の環境変数署名を追加。**未実行**（署名鍵と Secrets は依頼者が docs/RELEASE.md の手順で登録）。

## 実機（Pixel 8a / Android 16）で確認済み
- 準備コマンド → 自動接続 → プロジェクト一覧へ自動遷移。
- `ryomeblog/code-roam` の clone → ファイルツリー表示。
- ターミナル入力欄：IME 変換中は送信ボタンが無効（未確定文字を送らない）。

## 直前に直した不具合（実機での再確認が必要）
1. **ターミナル送信失敗（`dstPos=-4`）**：xterm.js の端末応答と resize を UI スレッドからソケットへ書いていたため NetworkOnMainThreadException → SSHJ の送信バッファ破損。`TerminalSession` に専用 I/O スレッド（`writeAsync`/`write`/`resize`）を導入。Workspace の detach、clone 中止も IO へ移動。→ **端末で Terminal タブから `echo` を送って表示されることを確認する**。
2. tmux 設定の相対パス：`Tmux.ensureConf` でホームの絶対パスを解決し、既存サーバーには `source-file` で反映。古い tmux サーバー（設定未読込で起動済み）が残っている場合、表示が崩れていれば VM で `tmux -L coderoam kill-server` 後に再接続。
3. setup.sh の関数定義順（Claude 導入部）を修正済み。
4. URL・パス欄は英字キーボード（Gboard が Uri/FORCE_ASCII を無視したため Password 種別、表示は伏せない）。
5. 下部ナビをアイコン＋小ラベルに変更（Material Icons の vector drawable、依存追加なし）。

## 残タスク
- 実機確認：Terminal（日本語送信・Claude ▶/continue/resume・直接入力・特殊キー・長文 S07・添付）、Editor（保存・外部変更時の競合ダイアログ）、Git（stage/commit/push/pull・履歴グラフ・ブランチ）、Diff、Preview（`python3 -m http.server 8000 --bind 127.0.0.1` → 表示・Chrome で開く）。
- DECISIONS.md へ追記：ADR-38（英字入力欄に Password 種別）、ADR-39（web 依存：xterm.js 6.0.0・addon-fit 0.11.0・addon-web-links 0.12.0・CodeMirror 群・esbuild 0.28.2、すべて MIT、14 日以上前の版に固定、`overrides` で @codemirror/view 6.43.15 等）、ADR-40（下部ナビのアイコン化）、ADR-41（エディタ用メッセージ上限 8MiB）。
- ROADMAP.md に P2〜P4 の作業記録、QA-CHECKLIST.md 更新、容量・PSS 計測（P5-2）。
- `feature/p2-p4-app` を main へマージ（依頼者の指示に従う）。

## 実機操作のメモ
- adb は USB。接続が頻繁に切れるため、コマンドは `adb wait-for-device` を挟んで再試行する。
- `adb shell input text` は日本語 IME（12 キー）だとローマ字かな変換されるので、キーボードを英字に切り替えてから使う。
- 標準ターミナルアプリが「ターミナルを準備しています」で止まることがある → `adb shell am force-stop com.android.virtualization.terminal` 後に再起動（VM 再起動、約 20 秒で coderoam-sshd が自動起動）。
