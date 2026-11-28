package io.github.ryomeblog.coderoam.p0probe

import android.content.Context
import io.github.ryomeblog.coderoam.core.setup.Pairing
import io.github.ryomeblog.coderoam.core.setup.ProfileKind

/** 接続先プロファイル（接続先別に鍵・ホスト指紋・トークンを分離）。 */
data class Profile(
    val kind: ProfileKind,
    val host: String,
    val port: Int,
    /** null はバナーから自動取得 */
    val user: String?,
    val pinnedFingerprint: String?,
    /** ペアリング完了まで保持する使い捨てトークン（秘密。画面・ログに出さない） */
    val pairToken: String,
    val commandCopied: Boolean,
) {
    val id: String get() = kind.name.lowercase()
}

/**
 * P0用の保存（SharedPreferences。Auto Backup 無効）。
 * 製品版では DataStore + Keystore 暗号化へ移す（DESIGN.md §8）。進捗は保存するが、起動・復帰のたびに実状態を再検査する。
 */
class ProfileStore(context: Context) {
    private val prefs = context.getSharedPreferences("p0-profiles", Context.MODE_PRIVATE)

    var activeKind: ProfileKind
        get() = ProfileKind.valueOf(prefs.getString("active", ProfileKind.LOCAL.name)!!)
        set(v) = prefs.edit().putString("active", v.name).apply()

    fun load(kind: ProfileKind): Profile {
        val p = kind.name.lowercase() + "."
        val token = prefs.getString(p + "token", null)?.takeIf(Pairing::isValidToken)
            ?: Pairing.newToken().also { prefs.edit().putString(p + "token", it).apply() }
        return Profile(
            kind = kind,
            host = prefs.getString(p + "host", if (kind == ProfileKind.LOCAL) "127.0.0.1" else "")!!,
            port = prefs.getInt(p + "port", if (kind == ProfileKind.LOCAL) 2222 else 22),
            user = prefs.getString(p + "user", null),
            pinnedFingerprint = prefs.getString(p + "pin", null),
            pairToken = token,
            commandCopied = prefs.getBoolean(p + "copied", false),
        )
    }

    fun save(profile: Profile) {
        val p = profile.id + "."
        prefs.edit()
            .putString(p + "host", profile.host)
            .putInt(p + "port", profile.port)
            .putString(p + "user", profile.user)
            .putString(p + "pin", profile.pinnedFingerprint)
            .putString(p + "token", profile.pairToken)
            .putBoolean(p + "copied", profile.commandCopied)
            .apply()
    }

    /** 指紋・ユーザー・トークンを破棄し、ペアリングからやり直す（ホスト鍵変更時の復旧用）。 */
    fun reset(kind: ProfileKind) {
        val p = kind.name.lowercase() + "."
        prefs.edit().remove(p + "pin").remove(p + "user").remove(p + "token").remove(p + "copied").apply()
    }
}
