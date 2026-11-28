# 開発ロードマップ・検証台帳
全タスク未着手／実機未検証。6週間、50〜90時間は先行案の概算で保証ではない。

| ID | 依存 | 作業 | 完了条件 |
|---|---|---|---|
| P0-01 | なし | 対応端末・VM調査 | OS/端末/ABI/VM版記録、起動成功 |
| P0-02 | P0-01 | SSH/転送/鍵認証 | Androidクライアント接続、ホスト鍵検証、SFTP往復、PTY resize |
| P0-03 | P0-02 | Claude Code | 公式導入、ログイン、承認、編集、再開、日本語複数行 |
| P0-04 | P0-02 | localhost | 静的HTMLとVite、Chrome/WebView、HMR、ポート競合 |
| P0-05 | P0-03/04 | VM寿命・容量 | バックグラウンド、画面消灯、停止、再接続、容量基準値記録 |
| P1 | P0合格 | Compose・接続管理 | 設定、鍵、プロジェクト選択、接続状態 |
| P2 | P1 | Terminal/IME | 4入力状態、特殊キー、4セッション、下書き保持 |
| P3 | P1 | Files/Editor | SFTP、保存、競合、検索、Claude連携 |
| P4 | P2/P3 | Git/Preview | clone、差分、履歴グラフ、commit/push、ブラウザ |
| P5 | P4 | QA/配布 | SPECIFICATIONのMVP条件を全て評価、release容量測定 |

P0失敗時は原因を切り分け、再現情報と代替案を提出。要求を勝手に変更しない。通知・添付・音声・横画面高度化はMVP後。

## 記録テンプレート（各検証で追記）
- タスクID／実施日／担当
- 端末・Androidビルド・VM・依存バージョン
- 再現手順／期待結果／実結果
- 証跡（秘密情報を除去）
- 判定：未実施／合格／不合格／ブロック
- 次の作業・仕様変更要否

## 容量の計測
APK、インストール後IDEコード・データ・キャッシュ、標準ターミナルVM、CLI、サンプルプロジェクトを別々に計測。VM内のduとAndroid側実占有を二重加算しない。RAMはIDEとWebViewのPSS、VM側メモリを区別。初回設定直後、clone後、開発サーバーとClaude同時稼働時を記録する。2GBの対象範囲は依頼者に確認する。


## v0.3 接続導線の改訂（旧記述と矛盾する場合はこちらを優先）

P1に初回ウィザード、認証・環境チェック、接続状態表示、操作ガード、切断復旧のUIテストを追加。P0の実機結果に基づいて案内手順を確定する。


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

Phase 0追加検証：開発者設定無効/有効、Linux未初期化/起動済み、パッケージ不可視、Intent失敗、設定復帰、SSH保存済み成功/失敗、外部SSH、Claude未導入。Phase 1で状態判定器の単体テストと画面遷移テストを追加。実機未確認は条件付きとして記録。


## v0.6 正式名称の確定

正式名称は Code Roam。v0.5 の機能・設計・検証条件を変更せず継承する。


## 作業記録

### P0-準備（2026-11-28 / Claude Code）
- 判定: **準備完了・実機未検証**（P0-01〜05 はすべて未実施）
- 変更内容:
  - Gradleプロジェクト雛形（Gradle 9.8.2 wrapper・SHA256固定、AGP 9.5.1、Kotlin 2.4.20、version catalog）
  - `core/setup`（純Kotlin）: `CODEROAM1` 結果行の厳格パーサ、Ed25519公開鍵の OpenSSH 形式化、`ssh-keygen -lf` 互換 SHA256 指紋、準備コマンド生成、POSIX引用、READY/NEEDS_ACTION/UNKNOWN/UNSUPPORTED 判定
  - `p0probe`: 実機検証用最小アプリ（v0.7で自動判定方式に改訂。下記参照）
  - `scripts/coderoam-setup.sh`: 専用sshd設定（`/etc/ssh/sshd_config.coderoam`、専用PID、公開鍵のみ、root禁止、AllowUsers）、冪等、`--start/--status/--uninstall`
  - `docs/P0-VERIFICATION.md`（依頼者向け実機手順）、README、CI（GitHub Actions）
- テストコマンドと結果（macOS / JDK 17.0.21）:
  - `./gradlew :core:setup:test` → 15件合格（指紋・公開鍵は ssh-keygen 生成ベクタと一致）
  - `./gradlew :p0probe:assembleDebug` → 成功（debug APK 約38MB、未縮小）
  - `bash -n scripts/coderoam-setup.sh` → 構文OK。**Debian上での実行は未確認**（コンテナ未起動）
- 残課題:
  - 実機でのP0-01〜05（手順は P0-VERIFICATION.md）
  - 標準ターミナルのパッケージ名、ポート転送が到達する待受アドレス（`--listen` 既定 127.0.0.1 は仮説）
  - VM再起動後の sshd 起動方法、Debianイメージに sudo/systemd/apt が使えるか
  - SSHJ 0.41.2 + BouncyCastle 1.84 の Android 実機での Ed25519/鍵交換の互換性
  - CI（`.github/workflows/ci.yml`）は未実行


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

### v0.7 反映（2026-11-28 / Claude Code）
- 判定: **実装・単体テスト済み／実機未検証**
- 変更内容: 自動判定セットアップ（SetupJudge・判定一覧・次の1手・表示中ポーリング）、ペアリング方式（結果行の手動貼付を廃止）、バナーによるユーザー名取得、外部SSH（詳細設定・外部用コマンド）、表示名 Code Roam、資料の不整合6件の解消（DECISIONS参照）
- テスト: `./gradlew :core:setup:test` → 27件合格（証明値はシェルの sha256sum と一致を確認）／`./gradlew :p0probe:assembleDebug` 成功／`bash -n scripts/coderoam-setup.sh` OK
- 残課題: 実機P0一式、ADR-25（バナー）、待受アドレス、wireframes.html のセットアップ画面は v0.6 のまま（v0.7 未反映）

## v0.8 タスク表（現行。上の P1〜P5 は以下に詳細化）
P1-1〜P5-2 の内容・完了条件は docs/IMPLEMENTATION-PLAN.md §7。P0 は並行（ADR-26）。

### v0.8 実装準備（2026-11-28 / Claude Code）
- 判定: **実装着手可**（前提：Mac のディスク空き 10GB 以上。現状 1.7GB でエミュレータ起動不可）
- 変更: 依頼者決定（並行着手、Pixel実機、テスト環境、gh認証、GitHub Releases、MIT、アプリID、日本語、完成定義）の記録、調査結果の反映、IMPLEMENTATION-PLAN / DEV-ENVIRONMENT / RELEASE / QA-CHECKLIST 作成、パッケージ名変更、setup.sh の systemd 対応、Docker test sshd、LICENSE
- テスト: `./gradlew :core:setup:test` 27件合格、`:p0probe:assembleDebug` 成功、`bash -n` OK。Docker・エミュレータは**ディスク不足で未実行**
- 依頼者の残作業: ディスク空き確保、署名鍵作成と Secrets 登録（P5 までに）、実機 P0

### P1 実装（2026-11-28 / Claude Code、ブランチ feature/p1-foundation）
- 判定: **P1-1〜P1-5 実装済み・JVMテスト合格／UIテスト・エミュレータ・実機は未実施**
- 実装:
  - `core/ssh`：SshConnector（ペアリング・固定指紋・バナーでのユーザー名取得）、SshSession（PosixQuote exec・stdin・ストリーミング exec・PTY シェル・SFTP・ループバック限定ローカル転送）、ConnectionManager（監視・指数バックオフ再接続、認証拒否/鍵不一致は再試行しない）、ToolProbe（gh を任意ツールに追加）
  - `core/storage`：KeystoreCipher（AES-256-GCM）、EncryptedJsonSerializer、ClientKeyStore（接続先別 Ed25519・秘密鍵暗号化）、AppStore（profiles/projects/settings/drafts）
  - `app`：AppContainer（手動DI）、SetupCoordinator（自動判定＋ポーリング）、S01 自動判定画面、S02 プロジェクト（既存ディレクトリ登録・登録解除）、S11 設定（接続先編集・方式変更・ペアリングリセット・表示・下書き削除・環境診断・ライセンス）、ルーター（READY で自動遷移、Failed で復旧画面）、接続状態チップ、下部ナビの操作ガード、終了確認、前面サービス（specialUse）、通知権限要求、R8 設定
- テスト: `./gradlew :core:setup:test :core:ssh:test :core:storage:testDebugUnitTest` → 44件合格（core/ssh 14件は MINA SSHD に実接続）／`:app:assembleDebug` 成功
- 残課題: Compose UI テスト（エミュレータ要）、Docker test sshd での setup.sh 実行確認（要ディスク空き）、core/setup の判定文言を strings.xml へ移す、S03（clone）以降は P2〜P4

### P0 実機検証（2026-11-28 / 依頼者＋Claude Code、Pixel 8a / Android 16）
- 判定: **P0-01 合格、P0-02 一部合格**（ホスト鍵変更拒否・status/uninstall は未実施）、P0-03〜05 未実施
- 結果詳細: docs/P0-VERIFICATION.md「実機結果」、DECISIONS.md「P0 実機結果」
- 変更: プローブの gh 判定漏れ（ビルド不可）修正、PTY 検査をプロンプト待ちに修正・ロケール記録追加、転送許可が通知で出ない場合の「ポート管理」案内を追加、ADR-17/25 を確定
- 残課題: P0-02 手順6・7、P0-03（Claude Code 導入・ログイン）、P0-04（プレビュー）、P0-05（VM寿命・再接続）
