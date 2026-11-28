package io.github.ryomeblog.coderoam.core.storage

import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import java.io.File

/** アプリの永続状態（すべて暗号化 JSON）。DataStore はファイルごとに1インスタンスのみ作ること。 */
class AppStore(private val dir: File, private val cipher: SecretCipher, private val scope: CoroutineScope) {
    private fun <T> store(name: String, s: kotlinx.serialization.KSerializer<T>, default: T): DataStore<T> =
        DataStoreFactory.create(EncryptedJsonSerializer(s, default, cipher), scope = scope) { File(dir, "$name.json.enc") }

    private val profilesStore = store("profiles", ProfilesState.serializer(), ProfilesState())
    private val projectsStore = store("projects", ProjectsState.serializer(), ProjectsState())
    private val settingsStore = store("settings", AppSettings.serializer(), AppSettings())
    private val draftsStore = store("drafts", DraftsState.serializer(), DraftsState())

    val profiles: Flow<ProfilesState> = profilesStore.data
    val projects: Flow<ProjectsState> = projectsStore.data
    val settings: Flow<AppSettings> = settingsStore.data
    val drafts: Flow<DraftsState> = draftsStore.data

    suspend fun profilesNow() = profiles.first()
    suspend fun updateProfiles(f: (ProfilesState) -> ProfilesState) = profilesStore.updateData(f)
    suspend fun updateProjects(f: (ProjectsState) -> ProjectsState) = projectsStore.updateData(f)
    suspend fun updateSettings(f: (AppSettings) -> AppSettings) = settingsStore.updateData(f)

    suspend fun saveDraft(key: String, text: String) = draftsStore.updateData {
        DraftsState(if (text.isEmpty()) it.drafts - key else it.drafts + (key to text))
    }

    suspend fun clearDrafts() = draftsStore.updateData { DraftsState() }
}
