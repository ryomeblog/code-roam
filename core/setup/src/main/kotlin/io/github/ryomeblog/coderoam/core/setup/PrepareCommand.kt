package io.github.ryomeblog.coderoam.core.setup

/**
 * 標準ターミナルへ利用者が貼り付ける準備コマンドを組み立てる。
 *
 * - 同梱スクリプト本文をヒアドキュメントで ~/.coderoam/setup.sh に書き出してから実行する
 *   （`bash -s` だとスクリプト内のコマンドが標準入力を読み、本文を消費するため）。
 * - 埋め込むのは公開鍵と使い捨てペアリングトークンのみ。形式検査を通らない値は拒否する。
 * - 利用者はこのコマンドを貼り付けて実行するだけ。ターミナルからアプリへのコピーは不要（v0.7）。
 * - `curl | bash` は使わない（SETUP.md）。
 */
object PrepareCommand {
    const val HEREDOC_MARKER = "CODEROAM_SETUP_EOF"

    enum class Mode { LOCAL, EXTERNAL }

    fun build(
        scriptBody: String,
        authorizedKey: String,
        pairToken: String,
        port: Int = 2222,
        mode: Mode = Mode.LOCAL,
    ): String {
        require(SshKeys.isValidEd25519AuthorizedKey(authorizedKey)) { "公開鍵の形式が不正です" }
        require(Pairing.isValidToken(pairToken)) { "トークン形式が不正です" }
        require(port in 1024..65535 || mode == Mode.EXTERNAL) { "非特権ポートを指定してください" }
        require(scriptBody.lines().none { it.trim() == HEREDOC_MARKER }) { "スクリプト本文に終端記号が含まれています" }
        return buildString {
            append("mkdir -p ~/.coderoam && cat > ~/.coderoam/setup.sh <<'").append(HEREDOC_MARKER).append("'\n")
            append(scriptBody.trimEnd('\n')).append('\n')
            append(HEREDOC_MARKER).append('\n')
            append("bash ~/.coderoam/setup.sh")
            if (mode == Mode.EXTERNAL) append(" --external") else append(" --port ").append(port)
            append(" --pubkey ").append(PosixQuote.quote(authorizedKey))
            append(" --pair-token ").append(pairToken).append('\n')
        }
    }
}

/** SSH exec はリモートシェルで解釈されるため、引数は必ずこれで引用する（DESIGN.md §6）。 */
object PosixQuote {
    fun quote(arg: String): String {
        require('\u0000' !in arg) { "NUL文字は渡せません" }
        if (arg.isNotEmpty() && arg.all { it.isLetterOrDigit() && it.code < 128 || it in "@%+=:,./_-" }) return arg
        return "'" + arg.replace("'", "'\\''") + "'"
    }

    fun join(args: List<String>): String = args.joinToString(" ") { quote(it) }
}
