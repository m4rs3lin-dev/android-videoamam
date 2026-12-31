package ru.highlight.studio.twitch

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import ru.highlight.studio.core.AppJson
import ru.highlight.studio.data.Prefs
import ru.highlight.studio.data.TwitchTokens
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.coroutines.coroutineContext

data class Channel(val id: String, val login: String, val name: String, val avatar: String, val live: Boolean, val game: String)
data class Vod(
    val id: String, val title: String, val createdAt: String, val durationSec: Int, val thumbnail: String,
    val url: String, val views: Long, val type: String, val userName: String, val userId: String,
)
data class TwitchClip(
    val id: String, val title: String, val durationSec: Float, val thumbnail: String, val videoId: String,
    val vodOffset: Int?, val createdAt: String, val url: String,
)
data class DeviceCode(val deviceCode: String, val userCode: String, val uri: String, val expiresIn: Int, val interval: Int)

enum class VodSort(val title: String) { NEWEST("Сначала новые"), OLDEST("Сначала старые"), LONGEST("Длинные"), VIEWS("Популярные") }

object TwitchParse {
    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.content?.takeIf { it != "null" }.orEmpty()
    private fun data(body: String): JsonArray = AppJson.parseToJsonElement(body).jsonObject["data"]?.jsonArray ?: JsonArray(emptyList())

    /** «3h8m33s» → секунды. */
    fun duration(s: String): Int = Regex("(\\d+)([hms])").findAll(s).sumOf {
        it.groupValues[1].toInt() * when (it.groupValues[2]) { "h" -> 3600; "m" -> 60; else -> 1 }
    }

    fun channels(body: String) = data(body).map {
        val o = it.jsonObject
        Channel(o.s("id"), o.s("broadcaster_login"), o.s("display_name"), o.s("thumbnail_url"), o.s("is_live") == "true", o.s("game_name"))
    }

    fun vods(body: String) = data(body).map {
        val o = it.jsonObject
        Vod(
            o.s("id"), o.s("title"), o.s("created_at"), duration(o.s("duration")),
            o.s("thumbnail_url").replace("%{width}", "320").replace("%{height}", "180"),
            o.s("url"), o.s("view_count").toLongOrNull() ?: 0, o.s("type"), o.s("user_name"), o.s("user_id"),
        )
    }

    fun clips(body: String) = data(body).map {
        val o = it.jsonObject
        TwitchClip(
            o.s("id"), o.s("title"), o.s("duration").toFloatOrNull() ?: 0f, o.s("thumbnail_url"), o.s("video_id"),
            o.s("vod_offset").toIntOrNull(), o.s("created_at"), o.s("url"),
        )
    }

    fun cursor(body: String): String? =
        (AppJson.parseToJsonElement(body).jsonObject["pagination"] as? JsonObject)?.get("cursor")?.jsonPrimitive?.content

    fun filterSort(list: List<Vod>, query: String, type: String?, sort: VodSort): List<Vod> {
        val f = list.filter { (type == null || it.type == type) && (query.isBlank() || it.title.contains(query.trim(), true)) }
        return when (sort) {
            VodSort.NEWEST -> f.sortedByDescending { it.createdAt }
            VodSort.OLDEST -> f.sortedBy { it.createdAt }
            VodSort.LONGEST -> f.sortedByDescending { it.durationSec }
            VodSort.VIEWS -> f.sortedByDescending { it.views }
        }
    }
}

class TwitchError(val code: Int, message: String) : IOException(message)

/**
 * Только официальные методы Twitch API (dev.twitch.tv/docs/api/reference).
 * Авторизация — Device Code Grant Flow для публичного клиента: секрет приложению не нужен.
 */
class TwitchClient(private val context: Context) {
    private val prefs = Prefs(context)
    private val refreshLock = Mutex()

    companion object {
        const val CLIP_SCOPES = "channel:manage:clips editor:manage:clips"
        private const val ID = "https://id.twitch.tv/oauth2"
        private const val API = "https://api.twitch.tv/helix"
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun http(method: String, url: String, headers: Map<String, String> = emptyMap(), form: Map<String, String>? = null): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (form != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                c.outputStream.use { it.write(form.entries.joinToString("&") { e -> "${e.key}=${enc(e.value)}" }.toByteArray()) }
            }
            val code = c.responseCode
            val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            return code to body
        } catch (e: IOException) {
            throw TwitchError(0, "Нет соединения с Twitch. Проверьте интернет и повторите.")
        } finally {
            c.disconnect()
        }
    }

    private fun json(body: String): JsonObject = AppJson.parseToJsonElement(body).jsonObject
    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.content.orEmpty()

    private suspend fun clientId(): String =
        prefs.current().twitchClientId.ifBlank { throw TwitchError(-1, "Не задан Twitch Client ID. Добавьте его в настройках.") }

    suspend fun startDevice(withClipScopes: Boolean): DeviceCode = withContext(Dispatchers.IO) {
        val (code, body) = http("POST", "$ID/device", form = mapOf("client_id" to clientId(), "scopes" to if (withClipScopes) CLIP_SCOPES else ""))
        if (code != 200) throw TwitchError(code, "Twitch отклонил запрос: ${runCatching { json(body).s("message") }.getOrDefault(body)}. Проверьте Client ID и тип приложения (Public).")
        val o = json(body)
        DeviceCode(o.s("device_code"), o.s("user_code"), o.s("verification_uri"), o.s("expires_in").toIntOrNull() ?: 600, o.s("interval").toIntOrNull() ?: 5)
    }

    /** Ждёт подтверждения пользователя на twitch.tv/activate. Отменяется вместе с корутиной. */
    suspend fun awaitDevice(d: DeviceCode, withClipScopes: Boolean) = withContext(Dispatchers.IO) {
        val deadline = System.currentTimeMillis() + d.expiresIn * 1000L
        val id = clientId()
        while (System.currentTimeMillis() < deadline) {
            delay(d.interval.coerceAtLeast(3) * 1000L)
            coroutineContext.ensureActive()
            val (code, body) = http("POST", "$ID/token", form = mapOf(
                "client_id" to id, "scopes" to if (withClipScopes) CLIP_SCOPES else "",
                "device_code" to d.deviceCode, "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
            ))
            if (code == 200) {
                val o = json(body)
                store(o.s("access_token"), o.s("refresh_token"))
                return@withContext
            }
            val msg = runCatching { json(body).s("message") }.getOrDefault("")
            if (msg != "authorization_pending" && msg != "slow_down") throw TwitchError(code, "Авторизация не удалась: $msg")
        }
        throw TwitchError(408, "Код истёк. Начните вход заново.")
    }

    /** Проверка токена (требование Twitch) и получение логина. */
    private suspend fun store(access: String, refresh: String) {
        val (code, body) = http("GET", "$ID/validate", mapOf("Authorization" to "OAuth $access"))
        if (code != 200) throw TwitchError(code, "Токен не прошёл проверку")
        val o = json(body)
        val scopes = (o["scopes"] as? JsonArray)?.joinToString(" ") { it.jsonPrimitive.content }.orEmpty()
        prefs.saveTokens(TwitchTokens(access, refresh, scopes, o.s("user_id"), o.s("login")))
    }

    suspend fun validate() = withContext(Dispatchers.IO) {
        val t = prefs.tokens.first() ?: return@withContext
        val (code, _) = http("GET", "$ID/validate", mapOf("Authorization" to "OAuth ${t.access}"))
        if (code == 401) refresh(t.access)
    }

    /** Refresh-токен публичного клиента одноразовый, поэтому обновление сериализовано. */
    private suspend fun refresh(used: String) = refreshLock.withLock {
        val t = prefs.tokens.first() ?: throw TwitchError(401, "Войдите в Twitch заново.")
        if (t.access != used) return@withLock
        val (code, body) = http("POST", "$ID/token", form = mapOf(
            "client_id" to clientId(), "grant_type" to "refresh_token", "refresh_token" to t.refresh,
        ))
        if (code != 200) {
            prefs.clearTokens()
            throw TwitchError(401, "Сессия Twitch истекла. Войдите заново.")
        }
        val o = json(body)
        store(o.s("access_token"), o.s("refresh_token"))
    }

    suspend fun logout() = withContext(Dispatchers.IO) {
        val t = prefs.tokens.first()
        if (t != null) runCatching { http("POST", "$ID/revoke", form = mapOf("client_id" to clientId(), "token" to t.access)) }
        prefs.clearTokens()
    }

    private suspend fun api(method: String, path: String): String = withContext(Dispatchers.IO) {
        val id = clientId()
        suspend fun once(): Triple<Int, String, String> {
            val t = prefs.tokens.first() ?: throw TwitchError(401, "Сначала войдите в Twitch.")
            val (c, b) = http(method, API + path, mapOf("Authorization" to "Bearer ${t.access}", "Client-Id" to id))
            return Triple(c, b, t.access)
        }
        var (code, body, token) = once()
        if (code == 401) {
            refresh(token)
            val r = once(); code = r.first; body = r.second
        }
        if (code !in 200..299) {
            val msg = runCatching { json(body).s("message") }.getOrDefault("")
            throw TwitchError(code, when (code) {
                401 -> "Нет прав: войдите заново и разрешите доступ к клипам. $msg"
                403 -> "Twitch запретил действие: вы не владелец и не редактор этого канала. $msg"
                429 -> "Слишком много запросов. Подождите минуту."
                else -> "Ошибка Twitch $code: $msg"
            })
        }
        body
    }

    suspend fun searchChannels(q: String): List<Channel> = TwitchParse.channels(api("GET", "/search/channels?first=25&query=${enc(q)}"))

    suspend fun vods(userId: String, after: String? = null): Pair<List<Vod>, String?> {
        val body = api("GET", "/videos?first=100&sort=time&user_id=${enc(userId)}" + (after?.let { "&after=${enc(it)}" } ?: ""))
        return TwitchParse.vods(body) to TwitchParse.cursor(body)
    }

    /** Клипы канала, относящиеся к выбранному VOD (до 500 просмотренных). */
    suspend fun clipsOfVod(broadcasterId: String, vod: Vod): List<TwitchClip> {
        val out = ArrayList<TwitchClip>()
        var cursor: String? = null
        var pages = 0
        val end = runCatching { java.time.Instant.parse(vod.createdAt).plusSeconds(60L * 86400).toString() }.getOrNull()
        do {
            val body = api("GET", "/clips?first=100&broadcaster_id=${enc(broadcasterId)}&started_at=${enc(vod.createdAt)}" +
                (end?.let { "&ended_at=${enc(it)}" } ?: "") + (cursor?.let { "&after=${enc(it)}" } ?: ""))
            out += TwitchParse.clips(body).filter { it.videoId == vod.id }
            cursor = TwitchParse.cursor(body)
            pages++
        } while (cursor != null && pages < 5)
        return out.sortedBy { it.vodOffset ?: Int.MAX_VALUE }
    }

    /** Create Clip From VOD: клип заканчивается на endSec и длится durationSec (5–60 с). Возвращает id. */
    suspend fun createClipFromVod(vod: Vod, endSec: Int, durationSec: Int, title: String): String {
        val me = prefs.tokens.first()?.userId ?: throw TwitchError(401, "Войдите в Twitch.")
        val body = api("POST", "/videos/clips?editor_id=$me&broadcaster_id=${vod.userId}&vod_id=${vod.id}" +
            "&vod_offset=$endSec&duration=$durationSec&title=${enc(title)}")
        val id = TwitchParse.clips(body).firstOrNull()?.id ?: throw TwitchError(500, "Twitch не вернул клип")
        repeat(20) {
            delay(3000)
            if (TwitchParse.clips(api("GET", "/clips?id=${enc(id)}")).isNotEmpty()) return id
        }
        throw TwitchError(504, "Twitch всё ещё обрабатывает клип. Он появится в списке клипов VOD чуть позже.")
    }

    /** Get Clips Download: официальная временная ссылка на MP4 (только владелец/редактор канала). */
    suspend fun downloadClip(broadcasterId: String, clipId: String, target: File, progress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val me = prefs.tokens.first()?.userId ?: throw TwitchError(401, "Войдите в Twitch.")
        val body = api("GET", "/clips/downloads?editor_id=$me&broadcaster_id=$broadcasterId&clip_id=${enc(clipId)}")
        val o = json(body)["data"]?.jsonArray?.firstOrNull()?.jsonObject
        val link = listOf("landscape_download_url", "portrait_download_url")
            .mapNotNull { k -> o?.s(k)?.takeIf { it.startsWith("https://") } }.firstOrNull()
            ?: throw TwitchError(404, "Twitch не предоставил ссылку на скачивание этого клипа.")
        val c = URL(link).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 60_000
            if (c.responseCode != 200) throw TwitchError(c.responseCode, "Ошибка загрузки ${c.responseCode}")
            val total = c.contentLengthLong
            if (total > 0 && target.parentFile!!.usableSpace < total + 100_000_000) throw IOException("Недостаточно свободного места")
            var done = 0L
            c.inputStream.use { input ->
                target.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) progress(done.toFloat() / total)
                    }
                }
            }
        } catch (e: Throwable) {
            target.delete()
            throw e
        } finally {
            c.disconnect()
        }
    }
}
