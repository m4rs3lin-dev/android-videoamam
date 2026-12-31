package ru.highlight.studio.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/** Разбор чата, который пользователь импортировал сам. Возвращает секунды сообщений от начала видео. */
object ChatParser {
    private val clock = Regex("^\\s*\\[?(\\d{1,2}):(\\d{2})(?::(\\d{2}))?(?:[.,]\\d+)?\\]?")
    private val plain = Regex("^\\s*(\\d+(?:\\.\\d+)?)\\s*[,;\\t]")

    fun parse(text: String): List<Int> {
        val t = text.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        if (t.startsWith("{") || t.startsWith("[{")) {
            val root = runCatching { AppJson.parseToJsonElement(t) }.getOrNull()
            if (root != null) return fromJson(root).sorted()
        }
        return text.lineSequence().mapNotNull { line ->
            clock.find(line)?.let { m ->
                val a = m.groupValues[1].toInt()
                val b = m.groupValues[2].toInt()
                val c = m.groupValues[3]
                if (c.isEmpty()) a * 60 + b else a * 3600 + b * 60 + c.toInt()
            } ?: plain.find(line)?.groupValues?.get(1)?.toDoubleOrNull()?.toInt()
        }.sorted().toList()
    }

    private fun fromJson(root: JsonElement): List<Int> {
        val items = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["comments"] ?: root["messages"]) as? JsonArray ?: return emptyList()
            else -> return emptyList()
        }
        return items.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val v = o["content_offset_seconds"] ?: o["offset"] ?: o["time_in_seconds"] ?: o["time"]
            (v as? JsonPrimitive)?.doubleOrNull?.toInt()?.takeIf { it >= 0 }
        }
    }
}
