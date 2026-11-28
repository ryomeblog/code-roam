package io.github.ryomeblog.coderoam.core.storage

import io.github.ryomeblog.coderoam.core.setup.Pairing
import io.github.ryomeblog.coderoam.core.setup.ProfileKind
import kotlinx.serialization.Serializable

/** 接続先。接続先ごとに鍵・ホスト指紋・プロジェクト・下書きを分離する（v0.4）。 */
@Serializable
data class ConnectionProfile(
    val id: String,
    val kind: ProfileKind,
    val host: String,
    val port: Int,
    /** null はバナー／既定値から自動取得 */
    val user: String? = null,
    val pinnedFingerprint: String? = null,
    /** ペアリング完了まで使う使い捨てトークン（ファイルごと暗号化して保存） */
    val pairToken: String = Pairing.newToken(),
    val commandCopied: Boolean = false,
    val projectsDir: String = "projects",
) {
    companion object {
        fun local() = ConnectionProfile(id = "local", kind = ProfileKind.LOCAL, host = "127.0.0.1", port = 2222)
        fun external() = ConnectionProfile(id = "external", kind = ProfileKind.EXTERNAL, host = "", port = 22)
    }
}

@Serializable
data class ProfilesState(
    val activeId: String = "local",
    val profiles: List<ConnectionProfile> = listOf(ConnectionProfile.local(), ConnectionProfile.external()),
) {
    val active: ConnectionProfile get() = profiles.firstOrNull { it.id == activeId } ?: profiles.first()
    fun update(p: ConnectionProfile) = copy(profiles = profiles.map { if (it.id == p.id) p else it })
}

@Serializable
data class Project(
    val id: String,
    val profileId: String,
    /** 接続先上のパス（ホーム相対またはフルパス） */
    val rootPath: String,
    val name: String,
    val lastOpenedAt: Long = 0,
    val previewPorts: List<Int> = listOf(5173, 3000, 8000),
)

@Serializable
data class ProjectsState(val projects: List<Project> = emptyList(), val currentId: String? = null) {
    val current: Project? get() = projects.firstOrNull { it.id == currentId }
}

@Serializable
data class AppSettings(
    val fontScale: Float = 1.0f,
    val closeImeAfterSend: Boolean = true,
)

/** 下書き（キー＝セッションIDや "prompt:<projectId>"）。機密を含みうるため暗号化保存。 */
@Serializable
data class DraftsState(val drafts: Map<String, String> = emptyMap())
