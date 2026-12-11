package together

import androidx.compose.runtime.Composable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal data class IdeaFolder(val id: Long, val name: String, val ideas: List<String>)

internal interface IdeaFolderStorage {
    fun read(accountKey: String): String?
    fun write(accountKey: String, value: String)
}

@Composable
internal expect fun rememberIdeaFolderStorage(): IdeaFolderStorage

internal fun IdeaFolderStorage.load(accountKey: String): List<IdeaFolder> {
    val saved = read(accountKey)
    if (saved == null) {
        return listOf(IdeaFolder(1, "Фильмы", listOf("Интерстеллар", "Отель «Гранд Будапешт»")))
    }

    val folders = runCatching { Json.parseToJsonElement(saved) as? JsonArray }.getOrNull()
    return folders.orEmpty().mapNotNull { item ->
        val folder = item as? JsonObject ?: return@mapNotNull null
        val id = (folder["id"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
        val name = (folder["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        val ideas = (folder["ideas"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        IdeaFolder(id, name, ideas)
    }.distinctBy { it.id }
}

internal fun IdeaFolderStorage.save(accountKey: String, folders: List<IdeaFolder>) {
    val json = buildJsonArray {
        for (folder in folders) {
            add(buildJsonObject {
                put("id", folder.id)
                put("name", folder.name)
                put("ideas", JsonArray(folder.ideas.map(::JsonPrimitive)))
            })
        }
    }
    write(accountKey, json.toString())
}
