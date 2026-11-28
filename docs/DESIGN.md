# Code Roam — システム設計書
版: 0.8 / 実機検証前


## 開発背景と引き継ぎ上の位置付け
本資料は依頼者との企画検討を、会話履歴なしで実装できるよう整理したもの。現状は設計のみで、実装・実機検証は未着手として扱う。依頼者はスマホだけで Git clone、Bash/Claude Code、ファイル確認、Gitツリー、localhost起動とブラウザ確認を行いたい。PC向けUIの縮小ではなく、縦持ち・日本語フリック入力で快適に作業できるAndroid専用アプリを希望している。特に入力時にログが見えなくなる問題を明示的に解決する。容量2GB以内は希望として提示された。既存案ではIDE単体100MB目標・2GB未満を設計上の予算としたが、VM込みの上限を希望するかは未確認。総容量も測定し報告する。

要求の根拠・代替案は DECISIONS.md、実装順序と作業規約は AGENTS.md、画面操作の参考は wireframes.html を参照する。ワイヤーフレームのサンプル値や模擬動作は実装済み機能ではない。仕様の矛盾は勝手に解消せず記録し、依頼者へ確認する。

## 1. 構成・採用理由
Kotlin / Jetpack Compose / Material 3 / Navigation Compose / MVVM / Coroutines・Flow / Hilt / Room / DataStore / Gradle Kotlin DSL。SSHJをSSH/SFTP候補、CodeMirror 6とxterm.jsをローカルWebViewアセットとして採用。Git CLI、OpenSSH、tmux、Debian VMを再利用。GitグラフはCompose Canvas。独自HTTPバックエンド不要。

```mermaid
flowchart TD
 UI[Compose UI] --> VM[ViewModel / Repository]
 UI --> E[CodeMirror WebView]
 UI --> T[xterm.js WebView]
 VM --> SSH[SSHJ / SSH・SFTP]
 T --> SSH
 E --> VM
 SSH --> D[Android標準ターミナル内 Debian VM]
 D --> G[Git / Workspace]
 D --> C[Bash / tmux / Claude Code]
 D --> S[Node / Vite]
 S --> P[ポート転送]
 P --> B[独立Preview WebView / Chrome]
```

## 2. Phase 0: 技術成立条件
標準ターミナルのサポート端末に限定。VMの起動は手動。一般アプリからの起動制御・ポート公開・バックグラウンド維持を前提にしない。標準ターミナルの転送機能は端末・OS実装ごとに確認する。失敗時は開発を止め、要件変更を相談する（勝手にTermuxへ変更しない）。

Debian内で `sudo apt update`、`sudo apt install git curl openssh-server tmux python3` を実行。Nodeは対象プロジェクトとCLIの対応版を選ぶ。Claude Codeは公式手順でインストールし、バージョン・ログイン・承認・編集・再開をテスト。SSH公開鍵を登録し、root/password認証を無効化してからsshdを2222番等で起動、標準ターミナルのポート許可を設定する。ホスト鍵指紋をVM側で取得して照合する。SSH接続先127.0.0.1:2222は候補であり実機で確認する。Python HTTPサーバーとViteの起動を試し、Android Chromeで確認する。VM再起動、バックグラウンド、メモリ圧迫も試す。

## 3. コンポーネント設計
| モジュール | 責務 |
|---|---|
| app/ui | Compose画面、IMEインセット、ナビ、状態表現 |
| core/ssh | 接続、認証、ホスト鍵、タイムアウト、接続監視 |
| core/setup | 状態判定（SetupJudge）、ペアリング証明、準備コマンド生成、POSIX引用 |
| core/sftp | list/stat/read/write/rename/delete、転送進捗 |
| core/terminal | PTY、UTF-8ストリーム、resize、tmux attach、セッション状態 |
| core/git | CLI実行、NUL区切り解析、履歴DAG、競合検知 |
| core/preview | ポート登録・転送・URL検証、ブラウザ起動 |
| core/storage | Room、DataStore、鍵暗号化、下書き |
| assets/editor | CodeMirrorのローカルバンドル |
| assets/terminal | xterm.jsのローカルバンドル |
| scripts | Debianセットアップ、診断、任意の監視補助 |

## 4. SSH・PTY設計
接続状態: Disconnected → Connecting → HostKeyCheck/Auth → Connected → Reconnecting/Failed。SFTPとPTY/execは別チャネル。IO dispatcherでブロッキング処理、キャンセル・タイムアウト。接続復帰は指数バックオフ、認証拒否は自動ループしない。
PTYは xterm-256color を候補とし、cols/rowsとresizeを伝える。xterm FitAddonによる測定をデバウンスしてSSH window-changeへ。出力は順序を保ちUTF-8境界を扱い、バッファ上限とバックプレッシャーを設ける。tmuxセッション名は内部IDから生成。再接続時に既存セッションをattachし、開始済み処理の再実行を避ける。tmuxでもVM停止は乗り越えられない。

## 5. IME・WebView設計
Compose TextFieldの入力状態と変換範囲を保持。明示送信時のみ確定文字をUTF-8で送る。通常・短文・長文・rawのモード状態を管理。WindowInsets.ime / imePadding を重複適用しない。入力中は下部ナビを隠す。IMEが小さくても操作領域48dpを優先し、コンソールが極端に狭くなる場合は長文画面へ。スクロール位置と下書きはセッション別に管理。
Editor/TerminalはWebViewAssetLoaderの固定オリジンで読み込み、WebMessageListenerの許可オリジンを限定。メッセージ型: ready, resize, input, editorChanged, setDocument, terminalOutput。JSON型・サイズを検証し、任意JS文字列連結は禁止。Previewは別WebView・ブリッジなし・ファイルアクセス無効。ローカルHTTPは限定許可し外部URLは明示確認。

## 6. ファイル/Git設計
WorkspaceルートをSFTP canonical pathで確認。シンボリックリンク逸脱を拒否するが競合によるTOCTOUは完全隔離ではない。CLIは自由実行のためワークスペース境界を保証しない。ファイル保存は同一ディレクトリ一時ファイル→対応するatomic renameを検証（非対応時は安全な失敗処理）。元の権限を維持し、mtime/size/hash再確認。監視初期版は画面復帰・送信完了・手動更新でstat/status、必要ならinotify補助を追加。未保存時は外部変更を通知。
Git status --porcelain=v2 -z、git diff / --cached、git log --all --formatで親ハッシュを取得。パスの NUL 区切り、安全な引数エスケープ、`--`利用。SSH execはシェル解釈されるため、固定コマンド＋厳密なPOSIX引用または固定補助スクリプトを使用。URL/ブランチ等の入力検証、危険なオプション注入を拒否。リポジトリ単位で書き込み系Git操作を直列化する。

## 7. プレビュー設計
VMポートを標準ターミナルで転送、またはSSH local forwardingを使う。後者はAndroid側127.0.0.1にバインドし、接続中のみ有効。転送先をVMのlocalhostに限定。ポート競合時は別ポートを選択。HMR/WebSocketも実機検証。外部ブラウザへ渡すのはAndroid側の転送URL。プレビューのJSログはWebChromeClientから取得し秘密情報に注意。

## 8. データモデル
| Entity | 主な項目 |
|---|---|
| ConnectionProfile | id, host, port, username, keyRef, pinnedHostKey |
| Project | id, profileId, rootPath, name, lastOpenedAt, devCommand, previewPort |
| TerminalSession | id, projectId, type, tmuxName, lastState |
| Draft | sessionId, text, updatedAt |
| EditorState | projectId, path, cursor, scroll, dirtyDraft |
| PortMapping | projectId, guestPort, localPort, mode |

鍵はKeystore鍵で暗号化した秘密鍵、または対応署名方式を検証。Git/Claude認証はVM内の公式CLIに委ねる。秘密の平文保存・ログ出力を避ける。下書きに機密が含まれる可能性を考慮し暗号化/削除機能を検討。Auto Backupから秘密と機密データを除外。

## 9. 容量・性能予算
release R8/shrinkResources、不要ABI・依存・画像を削減。WebViewエンジンはOS提供。IDE本体100MB以下目標、2GB未満必須。APK、インストール後コード/データ/キャッシュ、VM、プロジェクトを別集計。PSSはadb dumpsys meminfoでIDEとWebView関連プロセスを計測。VM・Claude等を二重計上しない。非表示Previewを解放、端末メモリ圧迫時にキャッシュ削減。履歴5000行、Git100件、ファイル2MiB初期上限。数値は未計測の設計値。

## 10. リポジトリ構成
```
coderoam/
  app/                   # Compose + Navigation（app/ui）  ※P0合格後に追加
  core/setup/            # 純Kotlin: 状態判定・ペアリング・準備コマンド（実装済み）
  core/ssh/              # SSHJ: 接続・認証・ホスト鍵・監視
  core/sftp/             # SFTP: list/stat/read/write/rename/delete
  core/terminal/         # PTY・tmux・セッション
  core/git/              # Git CLI 実行と解析
  core/preview/          # ポート転送・Preview
  core/storage/          # Room・DataStore・鍵暗号化・下書き
  web/editor/            # TypeScript + CodeMirror（assets/editor へ同梱）
  web/terminal/          # TypeScript + xterm.js（assets/terminal へ同梱）
  p0probe/               # Phase 0 実機検証用（製品に含めない）
  scripts/               # VM setup & diagnostics
  docs/
  .github/workflows/
```
テストは各モジュールの src/test（JUnit）と app の src/androidTest（Compose UI）に置く。
GradleでWebアセットのビルド成果物を同梱。依存は検証済みバージョン固定、CIでlint/unit/release build。秘密はCIにコミットしない。

## 11. ロードマップ
| 週 | 作業 | 完了基準 |
|---|---|---|
| 1 | Phase 0 技術検証 | 標準VM/SSH/Claude/localhost実機成功 |
| 2 | Compose/接続基盤 | 鍵検証、設定、プロジェクト、再接続 |
| 3 | Terminal/IME | PTY、複数セッション、フリック/長文/特殊キー |
| 4 | Files/Editor | SFTP、編集保存、外部変更競合 |
| 5 | Git/Preview | clone/diff/graph/commit/push、WebView/Chrome |
| 6 | QA/容量 | 切断・VM停止・IME・セキュリティ・容量測定 |
概算50〜90時間、Phase 0成立前提。通知・添付・音声・横画面高度化は後続。

## 12. テストと未確定事項
JUnit: Gitパーサ、引用処理、パス、状態機械。Compose UI: IME、戻る、下書き、タブ。実機: ARM64標準ターミナル対応端末、Gboard日本語12キー、別IME、画面回転、バックグラウンド、SSH切断、VM停止、容量不足、ホスト鍵変更、悪意あるPreview、Git競合。SSHJの暗号方式・Android互換性、Claude CodeのVM互換性、port forwardingの仕様、ストレージ/RAM実測は未確認。一般公開時はOSSライセンス、配布条件、Google Play要件を確認する。


## v0.3 接続導線の改訂（旧記述と矛盾する場合はこちらを優先）

起動ルーターは接続状態を監視し、初回はSetup、認証・環境確認成功後はProjectsへ遷移する。保存済みプロファイルは再接続し、失敗時は復旧画面へ。接続状態とClaude利用可否を別々に管理。ホスト鍵の未確認・変更時は接続を止める。全画面の接続表示を操作可能とする。実行中の切断では処理の再送をせずtmux再接続、下書きを保持する。


## v0.4 設計経緯：初回セットアップ簡略化・外部SSH対応（v0.5の状態判定仕様が優先）
ユーザー要求：手入力を最小化し、Android標準ターミナルの有効化からSSH準備までアプリが案内する。外部SSHも任意で選択可能とし、接続情報は後から編集可能にする。端末内開発を既定とし、外部環境を必須化しない。
- 初回は「この端末で開発（推奨）」と「外部SSH」の選択。ローカルは127.0.0.1:2222を既定、ユーザー名はセットアップ結果から取得。詳細設定でホスト・ポート・ユーザー・鍵・プロジェクトルートを編集可能。外部はホストとユーザー必須、ポート22既定、公開鍵認証。接続先別に鍵・ホスト指紋・プロジェクト・下書きを分離する。
- ローカル案内の候補は端末設定、Linux有効化とターミナル起動、準備コマンド実行、結果取込・指紋照合、接続・機能チェック。必要な項目のみ表示する。各段階に戻る・再試行・ヘルプを配置。途中終了後も進捗を保持する。
- Android Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS を解決可能な場合に起動。無効/非対応時は ACTION_DEVICE_INFO_SETTINGS または ACTION_SETTINGS へフォールバック。ビルド番号7回タップ・端末認証・Linux開発環境有効化はユーザー操作。機種別に画像付き案内（実機確認後に実スクリーンショットを採取、モックは模式図と明示）。標準ターミナル起動Intentは公開・解決可能なものだけ使用し、不可なら手動起動を案内。権限昇格やアクセシビリティによる設定代行は禁止。
- アプリ内で接続専用鍵を生成し、公開鍵だけを含む準備コマンドを組み立て、ワンタップコピー。標準ターミナルへの任意コマンド注入を仮定しない。初回はユーザーが貼り付け・実行し、sudo等を承認する。スクリプトは管理対象のsshd設定のみ操作し既存設定を破壊しない。自動実行は公開APIと実機検証が成立した場合のみ追加。
- 準備結果は公開情報のみの結果文字列（ユーザー名、ポート、ホスト鍵SHA256指紋）として表示し、アプリに貼り付けて取り込む。結果の厳格な構文検証、接続時の実ホスト鍵との照合が必須。秘密鍵やパスワードを結果に含めない。転送許可はAndroid側のUIで手動案内。SSHは公開鍵のみ、rootログイン禁止。ゲスト側の待受アドレスは転送方式を実機確認し最小範囲に限定。LANへの無制限公開は禁止。
- SSH/SFTP/Bash/Git/Claude Code/Node/プレビューの能力を個別判定。SSH成功だけでClaude動作確認済みとしない。Claude導入とログインは専用案内、利用者の明示操作。未導入の機能だけ無効化し、Bash等利用可能機能は開放する。
- 外部SSHのプレビューは端末localhostとリモートlocalhostが別であるため、認証済みSSHのローカルポート転送（端末loopback限定、接続先の127.0.0.1:指定ポート）を使用。切断時に閉じる。外部ホスト鍵は独立に確認し変更時は停止。自動再接続でコマンドを再送しない。
- 受入条件：ローカル通常フローはホスト/ポート/ユーザーの個別入力不要（準備コマンド・結果の貼付とOS操作は残る）。外部接続設定を保存・編集できる。非対応、スクリプト失敗、転送未許可、指紋不一致、切断から復旧できる。実機未検証の自動化を成功扱いしない。


## v0.5 状態判定型セットアップ（現行仕様）
背景：ユーザーは手入力と不要な案内を最小化したい。設定済み端末に開発者モード有効化を繰り返し要求しない。固定5ステップは廃止し、下記の状態遷移を優先する。
- 保存済みプロファイルがある場合は認証済みSSH/SFTPを先に確認。成功なら利用可能な機能を開放し、Android設定案内を省略。外部SSHはAndroid設定判定を完全に迂回する。
- ローカル未接続時は標準ターミナルの起動可能性を PackageManager / 公開Intent で確認（必要な限定的 package visibility 宣言）。存在や起動可能性だけでVM稼働やLinux初期化済みとは判断しない。
- Settings.Global.DEVELOPMENT_SETTINGS_ENABLED は第三者アプリには常に0を返すと公式APIに記載されるため、有効/無効の確定に使用しない。0を未設定の根拠にしない。USBデバッグ不要。公式参照：https://developer.android.com/reference/android/provider/Settings.Global#DEVELOPMENT_SETTINGS_ENABLED
- 状態は READY / NEEDS_ACTION / UNKNOWN / UNSUPPORTED（非対応は確実な根拠がある場合のみ）。ターミナル利用可能なら開発者モード案内を省略しSSH準備へ。不明なら開発者向け設定を開く、端末情報を開く、すでに有効として次へ、再確認、外部SSHを選択できる。手動申告は検証成功と区別する。
- ACTION_APPLICATION_DEVELOPMENT_SETTINGS / ACTION_DEVICE_INFO_SETTINGS / ACTION_SETTINGS を利用し、ActivityNotFoundException / SecurityException 時は手動案内。onResumeで非同期再判定、重複処理を抑制し、設定画面を開いたこと自体は成功としない。設定画面の自動反復起動は禁止。
- SSH未準備なら既存の鍵入り準備コマンドをコピーして実行、結果取込とホスト鍵照合、ポート許可へ。SSH成功後は不足ツールだけ案内し、Claude未導入でもBash/Git等の利用を可能にする。ログイン確認はバージョン確認と分離。
- 進捗はプロファイル別に保存するが、再接続時には実状態を再検査する。戻る操作、再試行、詳細編集、接続方式変更を用意。未検証や模擬結果を実成功扱いしない。

SetupCoordinator は接続プロファイル、SSH検査、TerminalCapabilityProbe、ToolProbe の結果から次画面を決定する。StateFlowでUIへ通知。onResumeは検査要求のみ、タイムアウト・キャンセル・世代番号で古い結果の反映を防止。資格情報は既存の暗号化保管を利用し、端末状態と分離する。


## v0.6 正式名称の確定

正式名称は Code Roam。v0.5 の機能・設計・検証条件を変更せず継承する。


## v0.7 自動判定セットアップ・ペアリング（現行仕様。旧記述と矛盾する場合はこちらを優先）
依頼者決定（2026-11-28）：開発環境のセットアップは自動で判定し、判定結果によって表示内容を変える。利用者がボタンで方式や段階を選ぶ形にはしない。ターミナルからアプリへ何かをコピーさせない。
- 起動時・アプリ復帰時・画面表示中（ポーリング。間隔3→最大10秒）に自動判定する。「再確認」「すでに有効として次へ」「この端末／外部SSHの初回選択」ボタンは廃止。表示中の操作は「設定を開く」「コピーしてターミナルを開く」など、OSや利用者にしかできない操作そのものに限る。
- 画面は「次の1手」（1件）と「判定結果一覧」（標準ターミナル／SSHサーバー／ホスト鍵／鍵認証／Bash・Git・tmux／Node・Claude（任意））を常に表示する。SSH接続済みならAndroid設定判定は省略表示。
- 接続方式は自動：標準ターミナルが使えれば端末内開発。非対応と判定した場合のみ外部SSHを自動案内。外部SSHはいつでも詳細設定から追加・編集できる（方式変更・詳細編集は v0.5 どおり維持）。
- 結果行（CODEROAM1|user|port|SHA256:…）の手動貼り付けは廃止。代わりにペアリング方式：アプリが使い捨てトークンを準備コマンドに埋め込み、VMはホスト鍵指紋とトークンから証明（SHA-256）を ~/.coderoam/hostkey-proof に保存。アプリは公開鍵認証後に証明を照合できた場合のみ指紋を固定する。照合前は公開鍵署名と証明読み出し以外を送らない。不一致・固定指紋との不一致は停止し、自動再試行しない。
- ユーザー名は専用sshdの認証前バナー（CODEROAM1|user|port）から自動取得（既定候補 droid、仮説）。外部SSHはホスト・ユーザーを詳細設定で入力し、外部用コマンド（sudo不要、鍵登録と全ホスト鍵の証明作成のみ）をサーバーで実行する。
- 認証拒否・証明なしでは自動ループしない（次の復帰時に1回再判定）。到達不能（sshd未起動／転送未許可）は区別できないため両方を案内しポーリングを続ける。
- 表示名は Code Roam。容量2GBの対象はアプリ本体のみ。openssh-server導入で起動しうる標準sshd（22番）には触れない。
受入条件 AC-SET-07：通常フローで利用者が入力・選択・ターミナルからのコピーを一切しない（準備コマンドの貼り付け実行・sudo承認・転送許可・OS設定は残る）。設定やターミナルから戻ると自動で次の表示に切り替わる。ホスト鍵は証明照合なしに固定されない。

設計（v0.7）：`core/setup` の `SetupJudge` が観測（端末検出・SSH結果・ツール結果・コピー記録）から判定一覧・次の1手・ポーリング可否を返す純粋関数。Activity は `repeatOnLifecycle(RESUMED)` で判定ループを回し、Mutex で重複実行を抑止。`Pairing` が証明計算・照合、`SetupBanner` がバナー解析。SSHJ の HostKeyVerifier は固定指紋がある場合は完全一致のみ許可、未固定時は観測指紋を記録して証明照合まで信頼しない。ペアリング成立時に使用済みトークンを新しいものへ置き換える。


## v0.8 実装準備完了（現行。旧記述と矛盾する場合はこちらを優先）
- 実装は docs/IMPLEMENTATION-PLAN.md のタスク P1-1〜P5-2 の順に進める。P0（実機検証）は並行し、結果は後から反映する（ADR-26）。
- 完成＝SPECIFICATION §7 MVP 全項目＋AC-SET-05/07、GitHub Releases に署名済み APK（ADR-29）。実機でしか確認できない項目は docs/QA-CHECKLIST.md に沿って依頼者へ依頼し、未検証と明記する。
- アプリID `io.github.ryomeblog.coderoam`、UI は日本語のみ（strings.xml）、ライセンス MIT、Git 認証は VM 内 `gh auth login`。
- 技術方針の変更：Hilt/Room → 手動DI＋DataStore（ADR-30）、プレビューは SSH ローカル転送に統一（ADR-31）、sshd は systemd ユニットで自動起動（ADR-32）、接続中は前面サービス（ADR-33）。
- 開発・テスト環境は docs/DEV-ENVIRONMENT.md（エミュレータ Pixel_10_API_36、Docker の test sshd）。ディスク空き 10GB 以上が前提。
詳細設計は docs/IMPLEMENTATION-PLAN.md（モジュール、画面別仕様、保存・Git・テスト・リリース）を正とする。
