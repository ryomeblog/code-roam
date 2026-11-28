package io.github.ryomeblog.coderoam.core.setup

/** v0.5 状態判定型セットアップの判定結果。UNSUPPORTED は確実な根拠がある場合のみ。 */
enum class CheckState { READY, NEEDS_ACTION, UNKNOWN, UNSUPPORTED }

/** 標準ターミナルの検出結果（PackageManager/公開Intentの結果を抽象化。テストではDIで差し替える）。 */
data class TerminalProbeResult(
    /** 既知パッケージが可視かつ起動可能なIntentが解決できた */
    val launchable: Boolean,
    /** パッケージ自体は見つかった（無効化等で起動不可の可能性） */
    val packageVisible: Boolean,
    /** 64bit ABI が無い等、確実に非対応と言える根拠。 */
    val definitelyUnsupportedReason: String? = null,
)

/**
 * 端末側の状態を判定する。
 * - Settings.Global.DEVELOPMENT_SETTINGS_ENABLED は第三者アプリに常に0を返すため入力に含めない。
 * - 起動可能性だけでVM稼働・Linux初期化済みとは判断しない（それはSSH検査で判る）。
 */
object TerminalStateJudge {
    fun judge(probe: TerminalProbeResult): CheckState = when {
        probe.definitelyUnsupportedReason != null -> CheckState.UNSUPPORTED
        probe.launchable -> CheckState.READY
        probe.packageVisible -> CheckState.NEEDS_ACTION
        else -> CheckState.UNKNOWN
    }
}

enum class ProfileKind { LOCAL, EXTERNAL }

/** SSH検査の結果。ホスト鍵の扱いは Pairing を参照。 */
enum class SshOutcome {
    NOT_TRIED,
    /** 接続拒否・タイムアウト（sshd未起動、転送未許可、ホスト誤り等。区別できない） */
    UNREACHABLE,
    /** 固定済み指紋と不一致。自動再試行しない */
    HOST_KEY_MISMATCH,
    /** 公開鍵認証が拒否された。自動ループしない（復帰時のみ再試行） */
    AUTH_REJECTED,
    /** 認証は通ったがペアリング証明が無い（準備コマンド未実行・旧版） */
    PROOF_MISSING,
    /** 証明が一致しない。なりすましの可能性があるため停止 */
    PROOF_INVALID,
    CONNECTED,
}

enum class Tool(val label: String, val required: Boolean) {
    BASH("Bash", true),
    GIT("Git", true),
    TMUX("tmux", true),
    NODE("Node.js", false),
    CLAUDE("Claude Code", false),
    GH("GitHub CLI", false),
}

data class ToolResult(val installed: Boolean, val version: String?)

data class SetupObservation(
    val kind: ProfileKind,
    /** ローカル時のみ。null は判定中 */
    val terminal: CheckState?,
    val ssh: SshOutcome,
    val sshDetail: String = "",
    val tools: Map<Tool, ToolResult> = emptyMap(),
    /** 準備コマンドをコピーした（利用者操作の記録。成功の根拠にはしない） */
    val commandCopied: Boolean = false,
)

enum class ItemId { TERMINAL, SSH_SERVER, HOST_KEY, AUTH, TOOL_BASH, TOOL_GIT, TOOL_TMUX, TOOL_NODE, TOOL_CLAUDE, TOOL_GH }

data class CheckItem(val id: ItemId, val label: String, val state: CheckState?, val detail: String)

/** 画面に出す「次の操作」。利用者に方式を選ばせるボタンは持たない（v0.7）。 */
enum class NextAction {
    CHECKING,
    /** 開発者向けオプション・Linux開発環境の有効化（OS操作が必要） */
    ENABLE_LINUX,
    /** 準備コマンドをコピーしてターミナルで実行 */
    RUN_PREPARE_COMMAND,
    /** ターミナルが使えないため外部SSHを案内 */
    SETUP_EXTERNAL_SSH,
    /** 外部サーバーに届かない */
    CHECK_EXTERNAL_SERVER,
    /** ホスト鍵不一致・証明不一致。停止して詳細設定からのリセットを案内 */
    STOP_HOST_KEY,
    /** 必須ツール不足（準備コマンド再実行で解消） */
    INSTALL_REQUIRED_TOOLS,
    /** 利用可能（任意ツールの不足は案内のみ） */
    READY,
}

data class SetupJudgement(
    val items: List<CheckItem>,
    val next: NextAction,
    /** 次の操作の説明に添える判定根拠 */
    val reason: String,
    /** この状態で自動ポーリングを続けてよいか（認証拒否・鍵不一致ではループしない） */
    val keepPolling: Boolean,
)

/**
 * 観測結果から「判定結果一覧」と「次の1手」を決める純粋関数。
 * 検査順序: 保存済み接続 → ローカル利用可否 → 必要時のみOS設定 → SSH準備 → ホスト鍵 → 認証 → 各ツール。
 * SSH接続に成功していれば Android 側の設定判定は省略する（v0.5 AC-SET-05）。外部SSHは端末判定を完全に迂回する。
 */
object SetupJudge {

    fun judge(o: SetupObservation): SetupJudgement {
        val connected = o.ssh == SshOutcome.CONNECTED
        val items = buildList {
            if (o.kind == ProfileKind.LOCAL) add(terminalItem(o, connected))
            addAll(sshItems(o))
            Tool.entries.forEach { add(toolItem(it, o, connected)) }
        }
        val (next, reason) = nextAction(o)
        val keepPolling = next in setOf(
            NextAction.CHECKING, NextAction.ENABLE_LINUX, NextAction.RUN_PREPARE_COMMAND,
            NextAction.CHECK_EXTERNAL_SERVER, NextAction.SETUP_EXTERNAL_SSH,
        ) && o.ssh !in setOf(SshOutcome.AUTH_REJECTED, SshOutcome.PROOF_MISSING)
        return SetupJudgement(items, next, reason, keepPolling)
    }

    private fun nextAction(o: SetupObservation): Pair<NextAction, String> = when (o.ssh) {
        SshOutcome.HOST_KEY_MISMATCH ->
            NextAction.STOP_HOST_KEY to "接続先のホスト鍵が以前と異なります。安全のため接続を止めました。${o.sshDetail}"
        SshOutcome.PROOF_INVALID ->
            NextAction.STOP_HOST_KEY to "ペアリング証明が一致しません。別のサーバーに接続している可能性があるため止めました。"
        SshOutcome.CONNECTED -> {
            val missingRequired = Tool.entries.filter { it.required && o.tools[it]?.installed == false }
            val missingOptional = Tool.entries.filter { !it.required && o.tools[it]?.installed == false }
            when {
                missingRequired.isNotEmpty() -> NextAction.INSTALL_REQUIRED_TOOLS to
                    "不足: ${missingRequired.joinToString { it.label }}"
                o.tools.size < Tool.entries.size -> NextAction.CHECKING to "ツールを確認しています"
                missingOptional.isNotEmpty() -> NextAction.READY to
                    "利用できます。未導入: ${missingOptional.joinToString { it.label }}（その機能のみ無効）"
                else -> NextAction.READY to "すべて利用できます"
            }
        }
        SshOutcome.AUTH_REJECTED, SshOutcome.PROOF_MISSING ->
            if (o.kind == ProfileKind.LOCAL) {
                NextAction.RUN_PREPARE_COMMAND to "SSHは応答しましたが、この端末の鍵が未登録です。準備コマンドを実行してください。"
            } else {
                NextAction.CHECK_EXTERNAL_SERVER to "サーバーは応答しましたが、鍵が未登録です。外部用コマンドをサーバーで実行してください。"
            }
        SshOutcome.NOT_TRIED -> NextAction.CHECKING to "確認しています"
        SshOutcome.UNREACHABLE -> if (o.kind == ProfileKind.EXTERNAL) {
            NextAction.CHECK_EXTERNAL_SERVER to "サーバーに接続できません。${o.sshDetail}"
        } else {
            when (o.terminal) {
                null -> NextAction.CHECKING to "端末を確認しています"
                CheckState.UNSUPPORTED -> NextAction.SETUP_EXTERNAL_SSH to
                    "この端末では標準ターミナルを使えません。外部SSHで開発できます。"
                CheckState.UNKNOWN, CheckState.NEEDS_ACTION -> NextAction.ENABLE_LINUX to
                    "標準ターミナルが見つからないか無効です（未有効化とは断定できません）。"
                CheckState.READY -> NextAction.RUN_PREPARE_COMMAND to if (o.commandCopied) {
                    "完了を待っています。ターミナルでコマンドが終わり、ポート転送の許可を求められたら許可してください。通知が出ない場合はターミナルの ⚙ →「ポート管理」で 2222 をオンにしてください。"
                } else {
                    "標準ターミナルを使えます。準備コマンドを実行してください。"
                }
            }
        }
    }

    private fun terminalItem(o: SetupObservation, connected: Boolean) = when {
        connected -> CheckItem(ItemId.TERMINAL, "標準ターミナル", CheckState.READY, "SSH接続済みのため確認を省略")
        else -> CheckItem(
            ItemId.TERMINAL, "標準ターミナル", o.terminal,
            when (o.terminal) {
                CheckState.READY -> "起動可能（VMの稼働は SSH で確認）"
                CheckState.NEEDS_ACTION -> "インストール済み・起動不可"
                CheckState.UNKNOWN -> "見つかりません（判定不能）"
                CheckState.UNSUPPORTED -> "非対応"
                null -> "確認中"
            },
        )
    }

    private fun sshItems(o: SetupObservation): List<CheckItem> {
        val s = o.ssh
        fun st(ok: Boolean, bad: Boolean) = when {
            ok -> CheckState.READY
            bad -> CheckState.NEEDS_ACTION
            s == SshOutcome.NOT_TRIED -> null
            else -> CheckState.UNKNOWN
        }
        val reached = s != SshOutcome.NOT_TRIED && s != SshOutcome.UNREACHABLE
        val keyOk = s in setOf(SshOutcome.CONNECTED, SshOutcome.AUTH_REJECTED, SshOutcome.PROOF_MISSING)
        val authOk = s in setOf(SshOutcome.CONNECTED, SshOutcome.PROOF_MISSING, SshOutcome.PROOF_INVALID)
        return listOf(
            CheckItem(ItemId.SSH_SERVER, "SSHサーバー", st(reached, s == SshOutcome.UNREACHABLE),
                if (reached) "応答あり" else if (s == SshOutcome.UNREACHABLE) "応答なし" else "未確認"),
            CheckItem(ItemId.HOST_KEY, "ホスト鍵", st(s == SshOutcome.CONNECTED,
                s == SshOutcome.HOST_KEY_MISMATCH || s == SshOutcome.PROOF_INVALID),
                when (s) {
                    SshOutcome.CONNECTED -> "照合済み"
                    SshOutcome.HOST_KEY_MISMATCH, SshOutcome.PROOF_INVALID -> "不一致（停止）"
                    else -> if (keyOk) "未照合（鍵登録後に照合）" else "未確認"
                }),
            CheckItem(ItemId.AUTH, "鍵認証", st(authOk, s == SshOutcome.AUTH_REJECTED),
                when (s) {
                    SshOutcome.AUTH_REJECTED -> "未登録"
                    else -> if (authOk) "成功" else "未確認"
                }),
        )
    }

    private fun toolItem(t: Tool, o: SetupObservation, connected: Boolean): CheckItem {
        val id = ItemId.valueOf("TOOL_${t.name}")
        val r = o.tools[t]
        val label = if (t.required) t.label else "${t.label}（任意）"
        return when {
            !connected -> CheckItem(id, label, null, "SSH接続後に確認")
            r == null -> CheckItem(id, label, null, "確認中")
            r.installed -> CheckItem(id, label, CheckState.READY, r.version ?: "導入済み")
            else -> CheckItem(id, label, CheckState.NEEDS_ACTION,
                if (t == Tool.CLAUDE) "未導入（ログイン確認は導入後に別途）" else "未導入")
        }
    }
}
