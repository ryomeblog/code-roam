# 実装計画（v0.8）

版 0.8 / 2026-11-28。実装者はこの文書と AGENTS.md・SPECIFICATION.md（v0.7優先）・SETUP.md・DECISIONS.md を正とする。ここに無い細部は「判断基準」（§10）に従って実装者が決め、DECISIONS.md に追記する。依頼者確認が必要なのは要求そのものの変更のみ。

## 0. 前提と完成の定義
- **完成**＝SPECIFICATION §7 の MVP受入条件すべて＋AC-SET-05/07 を満たし、GitHub Releases に署名済みAPKを出せる状態（ADR-29）。
- 実機（依頼者の Pixel・Android 16 以降）でしか確認できない項目は、手順を docs/P0-VERIFICATION.md・docs/QA-CHECKLIST.md に用意し「実機未検証」と記録する。エミュレータ・Docker の結果を実機合格と書かない。
- P0（実機検証）は実装と並行（ADR-26）。P0 の結果で仮説（ADR-17 待受、ADR-25 バナー、転送、VM寿命）が崩れたら該当箇所だけ直す。
- 配布：GitHub Releases（Actions で署名）。ライセンス MIT。アプリID `io.github.ryomeblog.coderoam`。UI は日本語のみ・文字列は `strings.xml` に外出し。

## 1. モジュールと依存
| モジュール | 種別 | 責務 | 主な依存 |
|---|---|---|---|
| `core/setup` | JVM | 状態判定・ペアリング・準備コマンド（実装済み） | なし |
| `core/ssh` | JVM | 接続・認証・ホスト鍵・exec・PTYチャネル・ローカル転送・SFTPクライアント | SSHJ, BC |
| `core/terminal` | JVM | セッション管理、tmux名、入力エンコード（bracketed paste、特殊キー）、出力リングバッファ | core/ssh |
| `core/files` | JVM | ワークスペース境界、atomic保存、競合検知、ツリー遅延読込 | core/ssh |
| `core/git` | JVM | Gitコマンド生成（PosixQuote）、porcelain v2/-z・log解析、DAGレーン計算、書込直列化 | core/ssh |
| `core/preview` | JVM | ポート登録、ローカル転送の開閉、URL検証 | core/ssh |
| `core/storage` | Android lib | DataStore(JSON)、Keystore鍵暗号化、下書き | DataStore, kotlinx-serialization |
| `app` | Android app | Compose UI、Navigation、ViewModel、前面サービス、WebView | 上記すべて |
| `web` | npm | xterm.js / CodeMirror の esbuild バンドル → `app/src/main/assets/{terminal,editor}` | xterm, codemirror, esbuild |
| `p0probe` | Android app | P0専用（製品に含めない） | core/setup |

DESIGN.md の Hilt/Room は不採用（ADR-30）：手動DI（`AppContainer`）＋ DataStore。理由：KSP と AGP9/Kotlin2.4 の組合せリスク回避、データ量が小さい、APK縮小。`core/sftp` は `core/ssh` に統合（SFTPはSSH接続のサブシステムで分ける利点が無い）。

### 依存バージョン（2026-11-28 時点。公開14日以上の安定版。実装時に再確認して固定）
既存：AGP 9.5.1 / Gradle 9.8.2 / Kotlin 2.4.20 / Compose BOM 2026.09.00 / SSHJ 0.41.2 / BC 1.84 / coroutines 1.11.0。
追加候補：navigation-compose 2.10.x、datastore 1.2.1、kotlinx-serialization-json 1.12.0、webkit 1.17.1、ui-test-junit4（BOM）、androidx.test.ext:junit 1.2.1、turbine 1.2.1、coroutines-test 1.11.0。
npm：@xterm/xterm 6.0.0、@xterm/addon-fit 0.11.0、@xterm/addon-web-links（6.0系）、codemirror 6.0.2＋@codemirror/*（14日以上前の版）、esbuild 0.28.x。`package-lock.json` をコミット。

## 2. 共通設計
- **接続管理**：`ConnectionManager`（app スコープ）がプロファイル1件につき SSHClient を1本保持。状態 `Disconnected/Connecting/HostKeyCheck/Auth/Connected/Reconnecting/Failed(reason)` を StateFlow で公開。切断検知→指数バックオフ（1,2,4,…最大30秒）で再接続。認証拒否・鍵不一致は再試行しない。**再接続でコマンドを再送しない**（tmux attach のみ）。
- **前面サービス**：接続が1本以上ある間 `ConnectionService`（`foregroundServiceType="specialUse"`, subtype="ssh-dev-session"）を起動し通知を出す。`POST_NOTIFICATIONS` を Android 13+ で要求（拒否されても動作）。全切断で停止。
- **セットアップ**：p0probe の判定ロジック（`SetupJudge`/`Pairing`/`SshChecker` 相当）を `app` の S01 に移植し、`TerminalDetector`・`SshChecker` はインターフェース化して DI で差し替え（テスト用フェイク）。
- **鍵保管**：Ed25519 秘密鍵（PKCS8）を Android Keystore の AES-256-GCM 鍵（非エクスポート）で暗号化し `noBackupFilesDir` に保存。Auto Backup 無効。プロファイル別に鍵を分離。
- **永続化**：DataStore(JSON) — `profiles.json`（接続先・固定指紋・トークン）、`projects.json`、`sessions.json`、`settings.json`。下書きは別ファイルで500msデバウンス書込、アプリ内暗号化（同Keystore鍵）。
- **リモート実行**：`RemoteExec.run(args: List<String>, cwd)` は必ず `PosixQuote.join` で組み立て、`cd -- <cwd> && ...` 形式。利用者入力をシェル文字列に連結しない。タイムアウト・キャンセル対応。
- **WebView**：`WebViewAssetLoader`（`https://appassets.androidplatform.net/assets/...`）＋ `WebViewCompat.addWebMessageListener`（許可オリジンは同ドメインのみ）。メッセージは JSON `{type, ...}`、型とサイズ（1MiB上限、出力は分割）を検証。`evaluateJavascript` に文字列連結しない（`postWebMessage` のみ）。ファイルアクセス無効。
- **Preview WebView**：別インスタンス、JSブリッジなし、`allowFileAccess=false`、`http://127.0.0.1:<port>` 以外への遷移は外部ブラウザ確認。
- **接続方式の統一（ADR-31）**：プレビューはローカル・外部とも **SSHローカル転送**（Android 127.0.0.1:任意空きポート → 接続先 127.0.0.1:devPort）。標準ターミナルのポート転送は 2222 のみに依存し、開発サーバーごとの転送許可を不要にする。

## 3. 画面別仕様（SPECIFICATION §2 の詳細化）
- **ルーター**：起動→保存済みプロファイルあり→S01の判定（接続成功で S02）。なし→S01。未接続時は下部ナビ（Project/Files/Terminal/Git/Preview）を無効表示。全画面上部に接続状態チップ（タップで再接続・詳細）。
- **S01 初期設定**：p0probe と同じ自動判定（次の1手＋判定一覧）。ツール不足時の案内：Node（`curl -fsSL` 等ではなく Debian の `apt install nodejs npm` か公式 nodesource の手順を表示のみ）、Claude Code（公式 `https://code.claude.com/docs/en/setup` の手順、`claude` 初回起動でログイン）、gh（`sudo apt install gh` → `gh auth login`、ADR-28）。案内のコマンドはコピーボタンで渡す。アプリから自動実行しない。
- **S02 Project**：最近順リスト（名前・パス・ブランチ）。追加＝「clone」「既存ディレクトリ」（S04と同じピッカー）。削除は登録解除のみ（ファイルは消さない、確認ダイアログ）。
- **S03 Clone**：URL（https/ssh/`owner/repo` 短縮→`https://github.com/owner/repo.git`）、保存先（既定 `~/projects/<repo>`、既存なら拒否）。`git clone --progress -- <url> <dir>` を PTY なし exec で実行し stderr の進捗を表示。キャンセル＝チャネル close＋部分ディレクトリ削除確認。認証失敗の文言（`Authentication failed`/`could not read Username`）を検知したら gh 案内。
- **S04 Files**：SFTP `readdir` の遅延展開、`.git`・`node_modules` は初期折りたたみ、Git状態記号（M/A/D/?/U）を `git status` 結果から付与。検索＝ファイル名（`git ls-files` + 未追跡、上限5000件をクライアント側フィルタ）と内容（`git grep -n -I --` 上限200件）。長押し：名前変更・削除（確認）・パスをコピー・Claudeに渡す。新規ファイル/フォルダ。プルで更新。
- **S05 Editor**：CodeMirror（行番号、言語：js/ts/json/md/html/css/py/kt/sh を拡張子で）。2MiB 超は読み取り専用で先頭表示。保存＝§4の atomic 手順。未保存マーク、戻る時に破棄確認。外部変更検知（画面復帰・Claude送信完了・手動）→ 未保存なし：自動再読込／未保存あり：差分表示して「再読込」「上書き」「別名保存」。検索（CodeMirror search）。「Claudeに渡す」＝ `@相対パス` をプロンプト下書きへ追記。
- **S06 Terminal**：上部タブ＝セッション（Claude/Bash/Server、最大4、追加・終了確認）。xterm.js 表示（フォント倍率、5000行）。下部＝入力モード：
  - 通常：1行入力欄＋送信ボタン＋特殊キー列（Esc, Tab, Shift+Tab, Ctrl, Alt, ↑↓←→, Enter, Ctrl+C, |, ~, /, -）。Ctrl/Alt は次の1キーで解除。
  - 短文：IME表示中。`WindowInsets.ime` でコンソール縮小、追従中は最終行固定、遡り中は位置維持。
  - 長文：S07 へ。
  - 直接入力（raw）：入力欄を介さず確定文字を即送信（vim・対話選択用）。トグルで切替。
  - **送信規則**：IMEの変換中（`TextFieldValue.composition != null`）は送信ボタン無効。送信時、端末が bracketed paste モード（xterm.js `modes.bracketedPasteMode`）なら `ESC[200~` 本文 `ESC[201~` の後に `\r`、そうでなければ本文の改行を `\r` にして送る。送信失敗は再送しない（エラー表示＋下書き保持）。
  - Claude ボタン：起動（`claude`）、continue（`claude --continue`）、resume（`claude --resume`）。セッションのフォアグラウンドプロセスが shell の時だけ有効（`tmux display -p '#{pane_current_command}'` で判定）。
  - リンクタップ（web-links addon）→確認ダイアログ→外部ブラウザ（Claude/gh ログイン用）。
  - tmux：セッション名 `cr-<projectId短縮>-<n>`、接続時 `tmux new-session -A -s <name> -c <root>`。再接続は attach のみ。
- **S07 Prompt**：全画面複数行入力（下書き自動保存）、「ログを見る」でS06へ戻っても保持、送信・取消、添付（フォトピッカー/SAF → SFTP で `<root>/.coderoam/attachments/<日時>-<名前>` に転送しパスを挿入）、音声入力はIMEに任せる。送信後IMEを閉じる（設定で変更可）。
- **S08 Git**：タブ＝変更（未ステージ/ステージ済み/未追跡、ファイル単位 stage/unstage/破棄(確認)）、履歴（100件ずつ、グラフ）、ブランチ（一覧・切替・新規。未コミット変更があれば警告）。操作：commit（メッセージ必須、`git commit -F -` に stdin）、push/pull(--ff-only)/fetch。出力は全文表示。force push・reset --hard は無し。競合時はファイルに U 表示し「ターミナルで解決」導線。
- **S09 Diff**：`git diff [--cached] -- <path>` を行単位で色分け（追加緑・削除赤・hunk見出し）。ステージ/アンステージ/破棄（確認）。
- **S10 Preview**：ポート登録（プロジェクト別、既定 5173/3000/8000）、開始＝ローカル転送を開き WebView 表示、URLバー、戻る・更新・外部ブラウザ。接続失敗の区別：転送不可（SSH切断）／接続拒否（サーバー未起動→Serverセッション案内）／ローカルポート競合（自動で別ポート）。
- **S11 Settings**：接続先（詳細設定＝p0probe と同等＋ペアリングリセット）、フォント倍率、送信後IMEを閉じる、キャッシュ削除、下書き全削除、環境診断（S01判定一覧の再表示・ログコピー）、OSSライセンス表示、バージョン。

## 4. ファイル保存（atomic）と競合
1. 開いた時点の `size`・`mtime`・`sha256`（`sha256sum -- <path>`）を保持。
2. 保存時に再取得し、異なれば競合ダイアログ（無断上書き禁止）。
3. 同ディレクトリに `.<name>.coderoam-<rand>.tmp` を SFTP で書き、元ファイルの権限を `chmod` で複製。
4. `mv -f -- <tmp> <path>`（同一FS上の rename(2) で原子的）を exec。失敗時は tmp を削除してエラー表示。
5. 保存後に新しい size/mtime/sha256 を保持。
シンボリックリンクは `realpath` でワークスペース内か確認し、外ならば読み取り専用。

## 5. Git 解析
- 状態：`git status --porcelain=v2 -z --branch --untracked-files=all`。
- 履歴：`git log --all --topo-order -n 100 --skip=N -z --format=%H%x1f%P%x1f%an%x1f%at%x1f%D%x1f%s`。レーン割当は親ハッシュから貪欲法（Compose Canvas 描画）。
- 差分：`git diff --no-color --no-ext-diff -U3 [--cached] -- <path>`。
- 書込系（stage/commit/push/pull/fetch/checkout/clone）はリポジトリ単位の Mutex で直列化。
- ブランチ名・URL は `git check-ref-format --branch` とスキーム検証（https/ssh/git@ のみ）。`-` 始まりは拒否、引数の前に `--`。

## 6. テスト戦略
| 層 | 対象 | 実行 |
|---|---|---|
| JVM単体 | core/* の解析・状態機械・引用・入力エンコード | `./gradlew test`（CI） |
| JVM結合 | core/ssh・files・git・terminal を Docker の test sshd に実接続 | `./gradlew integrationTest`（Docker必須。CI でも services で実行） |
| Compose UI | 画面遷移・戻る順序・IME状態・下書き保持（フェイクのリモート） | `./gradlew connectedDebugAndroidTest`（エミュレータ Pixel_10_API_36） |
| E2E | エミュレータ→Mac の test sshd（`10.0.2.2:2222`、外部SSHプロファイル） | 手順は docs/DEV-ENVIRONMENT.md「E2E」 |
| 実機 | P0・IME・標準ターミナル・転送・VM寿命・容量 | 依頼者（QA-CHECKLIST.md） |
IMEの「変換中は送らない」はUIテストで `composition` を持つ `TextFieldValue` を注入して検証、実機 Gboard で最終確認。

## 7. タスク分解と完了条件
| ID | 作業 | 完了条件 |
|---|---|---|
| P1-1 | `app` モジュール雛形、テーマ（ダーク）、Navigation、AppContainer、strings.xml | ビルド・起動・下部ナビ無効表示 |
| P1-2 | `core/ssh`：接続管理・ホスト鍵固定・ペアリング・exec・再接続 | 結合テスト：接続/鍵不一致拒否/再接続/認証拒否で再試行なし |
| P1-3 | `core/storage`：Keystore暗号化鍵、DataStore、下書き | 単体＋計装テスト（暗号化往復） |
| P1-4 | S01 自動判定（p0probe移植）＋ S11 接続設定＋前面サービス | UIテスト：READY/UNKNOWN/鍵不一致/外部SSHの表示切替 |
| P1-5 | S02 Project・ルーター・接続状態チップ・操作ガード | 未接続時に送信/保存/Gitが無効 |
| P2-1 | `web/terminal` バンドル＋ブリッジ | ready/resize/input/output の往復、オリジン制限テスト |
| P2-2 | `core/terminal`：PTY・tmux attach・UTF-8境界・リングバッファ・bracketed paste | 結合テスト：日本語・resize・再接続で再送なし |
| P2-3 | S06/S07 入力4状態・特殊キー・Claudeボタン・下書き | UIテスト＋実機手順 |
| P3-1 | `core/files`：SFTPツリー・atomic保存・競合 | 結合テスト：外部変更で上書きされない |
| P3-2 | `web/editor` バンドル＋ S04/S05 | 編集保存・検索・Claudeに渡す |
| P4-1 | `core/git`＋ S03/S08/S09 | 結合テスト：clone/status/diff/stage/commit/log（ローカルbareリポジトリ） |
| P4-2 | `core/preview`＋ S10 | 結合テスト：転送経由HTTP取得。Chrome起動 |
| P5-1 | release ビルド（R8・shrinkResources・署名設定）＋ `release.yml` | タグ push で署名済みAPKが Releases に出る |
| P5-2 | QA：§7 全項目、容量（APK/インストール後）、PSS 計測、QA-CHECKLIST 更新 | 結果を ROADMAP に記録、未検証項目を明示 |

## 8. リリース
`docs/RELEASE.md` の手順で依頼者が署名鍵を作り GitHub Secrets（`CODEROAM_KEYSTORE_BASE64` / `CODEROAM_KEYSTORE_PASSWORD` / `CODEROAM_KEY_ALIAS` / `CODEROAM_KEY_PASSWORD`）に登録。`v*` タグで `release.yml` が `:app:assembleRelease` を署名し Releases へ添付。versionCode はタグから算出（`vX.Y.Z` → X*10000+Y*100+Z）。

## 9. セキュリティ確認項目（実装時チェック）
ホスト鍵の固定は証明照合後のみ／秘密鍵・トークン・下書きをログに出さない／`Log` はリリースで無効化／WebView ブリッジのオリジン制限／Preview はブリッジなし／exec はすべて PosixQuote／Claude の承認を自動送信しない（「y」等の自動入力禁止）／外部URLは確認後のみ。

## 10. 判断基準（文書に無い細部）
1. AGENTS.md の禁止事項を破らない。2. 利用者の手入力・選択を増やさない。3. コンソールの視認性と日本語入力を優先。4. 迷ったら安全側（送らない・上書きしない・信用しない）。5. 新規依存はライセンス・容量・Android互換を確認して DECISIONS に記録。
