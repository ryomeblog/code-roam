package io.github.ryomeblog.coderoam.data

import io.github.ryomeblog.coderoam.AppContainer
import io.github.ryomeblog.coderoam.core.storage.Project
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

class ProjectRepository(private val c: AppContainer) {

    /** 接続先上のパスを正規化（~/ と末尾 / を除去）。ホーム相対 or 絶対パス。 */
    fun normalize(path: String): String {
        var p = path.trim()
        if (p == "~") return "."
        if (p.startsWith("~/")) p = p.removePrefix("~/")
        return p.trimEnd('/').ifEmpty { "/" }
    }

    suspend fun addExisting(rawPath: String): Result<Project> = withContext(Dispatchers.IO) {
        runCatching {
            val session = c.connection.session ?: error("接続されていません")
            val path = normalize(rawPath)
            require(path.isNotEmpty() && !path.startsWith("-")) { "パスが不正です" }
            val r = session.exec(listOf("test", "-d", path))
            check(r.ok) { "ディレクトリが見つかりません" }
            add(path)
        }
    }

    suspend fun add(path: String): Project {
        val profileId = c.store.profilesNow().activeId
        val name = path.trimEnd('/').substringAfterLast('/').ifEmpty { path }
        var result: Project? = null
        c.store.updateProjects { s ->
            val existing = s.projects.firstOrNull { it.profileId == profileId && it.rootPath == path }
            val p = existing ?: Project(UUID.randomUUID().toString().take(8), profileId, path, name)
            result = p
            if (existing != null) s else s.copy(projects = s.projects + p)
        }
        return result!!
    }

    suspend fun open(p: Project) = c.store.updateProjects { s ->
        s.copy(
            currentId = p.id,
            projects = s.projects.map { if (it.id == p.id) it.copy(lastOpenedAt = System.currentTimeMillis()) else it },
        )
    }

    suspend fun remove(p: Project) = c.store.updateProjects { s ->
        s.copy(projects = s.projects.filterNot { it.id == p.id }, currentId = s.currentId.takeIf { it != p.id })
    }
}
