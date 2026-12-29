package com.tvpulte.app.remote

import com.tvpulte.app.data.AppLog
import com.tvpulte.app.model.AppShortcut
import com.tvpulte.app.model.Brand
import com.tvpulte.app.model.NeedPinException
import com.tvpulte.app.model.RemoteKey
import com.tvpulte.app.model.TvProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID

/**
 * Sony Bravia (IP Control API).
 *
 * Два канала:
 *  - REST/JSON-RPC на /sony/… (system, appControl, accessControl) —
 *    заголовок X-Auth-PSK с предустановленным ключом из настроек ТВ
 *    либо Basic-auth по PIN (режим Normal) с cookie-сессией.
 *  - SOAP IRCC на /sony/IRCC — «нажатия кнопок» вида AAAAAQAAAAE… .
 *
 * Коды кнопок у Sony зависят от модели, поэтому при подключении мы
 * запрашиваем актуальную таблицу у самого ТВ (getRemoteControllerInfo),
 * а встроенная таблица ниже — запасной вариант для ответа, если
 * метод недоступен.
 */
class SonyRemote : RemoteProtocol {
    override val brand: Brand = Brand.SONY

    private var profile: TvProfile? = null
    private val mutex = Mutex()
    private var codesFetched = false

    /** Встроенные коды (fallback). Имена ключей — унифицированные RemoteKey. */
    private val codes: MutableMap<RemoteKey, String> = mutableMapOf(
        RemoteKey.POWER_OFF to "AAAAAQAAAAEAAAAvAw==",
        RemoteKey.POWER to "AAAAAQAAAAEAAAAvAw==",
        RemoteKey.SOURCE to "AAAAAQAAAAEAAAAlAw==",
        RemoteKey.DIGIT_0 to "AAAAAQAAAAEAAAAJAw==",
        RemoteKey.DIGIT_1 to "AAAAAQAAAAEAAAAAAw==",
        RemoteKey.DIGIT_2 to "AAAAAQAAAAEAAAABAw==",
        RemoteKey.DIGIT_3 to "AAAAAQAAAAEAAAACAw==",
        RemoteKey.DIGIT_4 to "AAAAAQAAAAEAAAADAw==",
        RemoteKey.DIGIT_5 to "AAAAAQAAAAEAAAAEAw==",
        RemoteKey.DIGIT_6 to "AAAAAQAAAAEAAAAFAw==",
        RemoteKey.DIGIT_7 to "AAAAAQAAAAEAAAAGAw==",
        RemoteKey.DIGIT_8 to "AAAAAQAAAAEAAAAHAw==",
        RemoteKey.DIGIT_9 to "AAAAAQAAAAEAAAAIAw==",
        RemoteKey.VOL_UP to "AAAAAQAAAAEAAAASAw==",
        RemoteKey.VOL_DOWN to "AAAAAQAAAAEAAAATAw==",
        RemoteKey.MUTE to "AAAAAQAAAAEAAAAUAw==",
        RemoteKey.CH_UP to "AAAAAQAAAAEAAAAQAw==",
        RemoteKey.CH_DOWN to "AAAAAQAAAAEAAAARAw==",
        RemoteKey.UP to "AAAAAQAAAAEAAAB0Aw==",
        RemoteKey.DOWN to "AAAAAQAAAAEAAAB1Aw==",
        RemoteKey.LEFT to "AAAAAQAAAAEAAAB2Aw==",
        RemoteKey.RIGHT to "AAAAAQAAAAEAAAB3Aw==",
        RemoteKey.ENTER to "AAAAAQAAAAEAAABlAw==",
        RemoteKey.HOME to "AAAAAQAAAAEAAABgAw==",
        RemoteKey.BACK to "AAAAAgAAAJcAAAAjAw==",
        RemoteKey.MENU to "AAAAAgAAAJcAAAA2Aw==",
        RemoteKey.SETTINGS to "AAAAAgAAAJcAAAA2Aw==",
        RemoteKey.INFO to "AAAAAQAAAAEAAAA+Aw==",
        RemoteKey.PLAY to "AAAAAgAAAJcAAAAaAw==",
        RemoteKey.PAUSE to "AAAAAgAAAJcAAAAYAw==",
        RemoteKey.PLAY_PAUSE to "AAAAAgAAAJcAAAAaAw==",
        RemoteKey.STOP to "AAAAAgAAAJcAAAAYAw==",
        RemoteKey.NEXT to "AAAAAgAAAJcAAAA8Aw==",
        RemoteKey.PREV to "AAAAAgAAAJcAAAA7Aw==",
    )

    /** Как имена кнопок, которые возвращает конкретный ТВ, мапятся на RemoteKey. */
    private val aliasToKey: Map<String, RemoteKey> = mapOf(
        "poweroff" to RemoteKey.POWER_OFF,
        "power" to RemoteKey.POWER,
        "input" to RemoteKey.SOURCE,
        "num0" to RemoteKey.DIGIT_0, "num1" to RemoteKey.DIGIT_1,
        "num2" to RemoteKey.DIGIT_2, "num3" to RemoteKey.DIGIT_3,
        "num4" to RemoteKey.DIGIT_4, "num5" to RemoteKey.DIGIT_5,
        "num6" to RemoteKey.DIGIT_6, "num7" to RemoteKey.DIGIT_7,
        "num8" to RemoteKey.DIGIT_8, "num9" to RemoteKey.DIGIT_9,
        "volumeup" to RemoteKey.VOL_UP,
        "volumedown" to RemoteKey.VOL_DOWN,
        "volumedn" to RemoteKey.VOL_DOWN,
        "mute" to RemoteKey.MUTE,
        "channelup" to RemoteKey.CH_UP,
        "channeldn" to RemoteKey.CH_DOWN,
        "channeldown" to RemoteKey.CH_DOWN,
        "up" to RemoteKey.UP, "down" to RemoteKey.DOWN,
        "left" to RemoteKey.LEFT, "right" to RemoteKey.RIGHT,
        "confirm" to RemoteKey.ENTER, "enter" to RemoteKey.ENTER,
        "home" to RemoteKey.HOME,
        "return" to RemoteKey.BACK, "back" to RemoteKey.BACK,
        "options" to RemoteKey.MENU, "option" to RemoteKey.MENU,
        "guide" to RemoteKey.GUIDE,
        "exit" to RemoteKey.EXIT,
        "display" to RemoteKey.INFO, "infomenu" to RemoteKey.INFO, "info" to RemoteKey.INFO,
        "play" to RemoteKey.PLAY, "pause" to RemoteKey.PAUSE,
        "stop" to RemoteKey.STOP,
        "next" to RemoteKey.NEXT, "prev" to RemoteKey.PREV, "previous" to RemoteKey.PREV,
        "fastforward" to RemoteKey.FF, "rewind" to RemoteKey.REW,
        "red" to RemoteKey.RED, "green" to RemoteKey.GREEN,
        "yellow" to RemoteKey.YELLOW, "blue" to RemoteKey.BLUE,
        "search" to RemoteKey.SEARCH,
        "settings" to RemoteKey.SETTINGS,
        "subtitle" to RemoteKey.SUBTITLE,
        "actionmenu" to RemoteKey.MENU,
        "discovermenu" to RemoteKey.GUIDE,
        "num11" to RemoteKey.DIGIT_1, "num12" to RemoteKey.DIGIT_2,
    )

    private fun baseUrl(): String {
        val p = profile ?: error("Sony: профиль не задан")
        return "http://${p.host}:${p.effectivePort()}"
    }

    private fun authHeaders(builder: Request.Builder): Request.Builder {
        val p = profile ?: return builder
        if (p.psk.isNotBlank()) builder.header("X-Auth-PSK", p.psk)
        if (p.token.isNotBlank()) builder.header("Cookie", p.token)
        return builder
    }

    private suspend fun jsonPost(
        path: String,
        method: String,
        params: JSONArray = JSONArray(),
        id: Int = 7,
        extraHeader: Pair<String, String>? = null,
    ): JSONObject? = withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject()
                .put("method", method)
                .put("version", "1.0")
                .put("id", id)
                .put("params", params)
                .toString()
            val builder = Request.Builder()
                .url(baseUrl() + path)
                .post(body.toRequestBody("application/json".toMediaType()))
            authHeaders(builder)
            if (extraHeader != null) builder.header(extraHeader.first, extraHeader.second)
            HttpClients.trustAll.newCall(builder.build()).execute().use { resp ->
                val text = resp.body?.string() ?: ""
                if (resp.code == 401 || resp.code == 403) {
                    AppLog.add("Sony: ТВ отклонил авторизацию (HTTP ${resp.code}). Проверьте Pre-Shared Key в настройках ТВ и в карточке приложения.")
                }
                runCatching { JSONObject(text) }.getOrNull()
            }
        }.getOrNull()
    }

    private suspend fun fetchCodesLocked(): Boolean {
        val res = jsonPost("/sony/system", "getRemoteControllerInfo") ?: return false
        if (res.has("error")) {
            AppLog.add("Sony: getRemoteControllerInfo вернул ошибку, используем встроенные коды")
            return false
        }
        val result = res.optJSONArray("result") ?: return false
        val first = result.optJSONArray(0) ?: return false
        var count = 0
        for (i in 0 until first.length()) {
            val item = first.optJSONObject(i) ?: continue
            val name = item.optString("name")
            val value = item.optString("value")
            if (name.isBlank() || value.isBlank()) continue
            val normalized = name.lowercase().replace(" ", "").replace("_", "").replace("-", "")
            val key = aliasToKey[normalized] ?: continue
            codes[key] = value
            count++
        }
        if (count > 0) {
            AppLog.add("Sony: получено кодов кнопок от ТВ: $count")
            codesFetched = true
            return true
        }
        return false
    }

    override suspend fun open(profile: TvProfile): TvProfile = mutex.withLock {
        this.profile = profile
        val fetched = fetchCodesLocked()
        if (!fetched) {
            val reachable = isReachable(profile)
            if (!reachable) {
                throw IllegalStateException("Sony: ТВ ${profile.host} не отвечает. Он должен быть включён, а IP Control — разрешён в настройках сети ТВ.")
            }
            if (profile.psk.isBlank() && profile.token.isBlank()) {
                // Режим Normal auth: сначала инициируем регистрацию —
                // ТВ покажет PIN, пользователь введёт его в приложении.
                triggerActRegisterLocked(profile)
                throw NeedPinException("Sony показывает PIN-код на экране телевизора")
            }
            AppLog.add("Sony: ТВ отвечает, но список кодов не получен — работаем по встроенной таблице")
        }
        profile
    }

    /** Инициируем actRegister без кредах — ТВ показывает PIN на экране. Mutex уже удержан. */
    private suspend fun triggerActRegisterLocked(p: TvProfile) {
        val clientId = p.clientKey.ifBlank {
            "TVPulteRemote:" + UUID.randomUUID().toString().replace("-", "").take(16)
        }.also { p.clientKey = it }
        val params = JSONArray()
            .put(JSONObject().put("clientid", clientId).put("nickname", "TVPulte"))
            .put(JSONArray().put(JSONObject().put("function", "WOL").put("value", "yes")))
        val res = jsonPost("/sony/accessControl", "actRegister", params, id = 1001)
        AppLog.add("Sony: регистрация инициирована (ответ: ${res?.optString("result", res?.optJSONArray("error")?.toString() ?: "—")})")
    }

    override suspend fun pairWithPin(pin: String): TvProfile = mutex.withLock {
        val p = profile ?: error("Sony: сначала откройте подключение к ТВ")
        val clientId = p.clientKey.ifBlank {
            "TVPulteRemote:" + UUID.randomUUID().toString().replace("-", "").take(16)
        }.also { p.clientKey = it }
        val params = JSONArray()
            .put(JSONObject().put("clientid", clientId).put("nickname", "TVPulte"))
            .put(JSONArray().put(JSONObject().put("function", "WOL").put("value", "yes")))
        val body = JSONObject()
            .put("method", "actRegister")
            .put("version", "1.0")
            .put("id", 1001)
            .put("params", params)
            .toString()
        val cookie = withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url(baseUrl() + "/sony/accessControl")
                    .header("Authorization", Credentials.basic("", pin))
                    .post(body.toRequestBody("application/json".toMediaType()))
                    .build()
                HttpClients.trustAll.newCall(req).execute().use { resp ->
                    if (resp.code !in 200..299) throw IllegalStateException("HTTP ${resp.code}")
                    val cookies = resp.headers("Set-Cookie")
                    cookies.joinToString("; ") { it.substringBefore(";") }
                }
            }.getOrNull()
        }
        if (cookie.isNullOrBlank()) {
            // Некоторые модели не требуют cookie и сразу принимают PIN как PSK-режим.
            val check = fetchCodesLocked()
            if (!check) throw IllegalStateException("Sony: ТВ не принял PIN. Убедитесь, что тип аутентификации IP Control — Normal или Normal+PSK, и код с экрана введён верно.")
        } else {
            p.token = cookie
            AppLog.add("Sony: сессия по PIN сохранена")
        }
        p
    }

    private suspend fun sendIrccLocked(code: String): Boolean = withContext(Dispatchers.IO) {
        val soap = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            "<s:Body><u:X_SendIRCC xmlns:u=\"urn:schemas-sony-com:service:IRCC:1\">" +
            "<IRCCCode>$code</IRCCCode>" +
            "</u:X_SendIRCC></s:Body></s:Envelope>"
        runCatching {
            val builder = Request.Builder()
                .url(baseUrl() + "/sony/IRCC")
                .header("SOAPACTION", "\"urn:schemas-sony-com:service:IRCC:1#X_SendIRCC\"")
                .post(soap.toRequestBody("text/xml; charset=UTF-8".toMediaType()))
            authHeaders(builder)
            HttpClients.trustAll.newCall(builder.build()).execute().use { resp ->
                if (resp.code == 401 || resp.code == 403) {
                    AppLog.add("Sony: IRCC отклонён (HTTP ${resp.code}) — проверьте Pre-Shared Key")
                }
                resp.code in 200..299
            }
        }.getOrDefault(false)
    }

    override suspend fun sendKey(key: RemoteKey): Boolean = mutex.withLock {
        if (!codesFetched) fetchCodesLocked()
        when (key) {
            RemoteKey.POWER_ON -> return@withLock powerOnLocked()
            RemoteKey.POWER_OFF, RemoteKey.POWER -> {
                val code = codes[RemoteKey.POWER_OFF]
                if (code == null) return@withLock false
                val ok = sendIrccLocked(code)
                if (ok) AppLog.add("Sony: PowerOff")
                return@withLock ok
            }
            else -> Unit
        }
        val code = codes[key]
        if (code == null) {
            AppLog.add("Sony: кнопка ${key.name} не поддерживается (в таблице ТВ её нет)")
            return@withLock false
        }
        val ok = sendIrccLocked(code)
        if (ok) AppLog.add("Sony: отправлено ${key.name}")
        ok
    }

    private suspend fun powerOnLocked(): Boolean {
        val res = jsonPost("/sony/system", "PowerOn")
        if (res != null && !res.has("error")) {
            AppLog.add("Sony: PowerOn принят")
            return true
        }
        val p = profile
        if (p != null && p.mac.isNotBlank()) {
            WakeOnLan.send(p.mac, p.host)
            kotlinx.coroutines.delay(1_500)
            val retry = jsonPost("/sony/system", "PowerOn")
            if (retry != null && !retry.has("error")) return true
        }
        AppLog.add("Sony: включение по сети не удалось — включите Remote Start в настройках ТВ")
        return false
    }

    override suspend fun powerOn(): Boolean = mutex.withLock { powerOnLocked() }

    override suspend fun powerOff(): Boolean = sendKey(RemoteKey.POWER_OFF)

    override suspend fun launchApp(app: AppShortcut): Boolean = mutex.withLock {
        val pkg = app.androidPackage.ifBlank { app.idFor(Brand.SONY) }
        if (pkg.isBlank()) return@withLock false
        val params1 = JSONArray().put(JSONObject().put("uri", pkg))
        val res1 = jsonPost("/sony/appControl", "setActiveApp", params1)
        if (res1 != null && !res1.has("error")) {
            AppLog.add("Sony: запуск ${app.label} через setActiveApp")
            return@withLock true
        }
        val params2 = JSONArray().put(JSONObject().put("uri", pkg).put("title", app.label))
        val res2 = jsonPost("/sony/appControl", "startApp", params2)
        if (res2 != null && !res2.has("error")) {
            AppLog.add("Sony: запуск ${app.label} через startApp")
            return@withLock true
        }
        AppLog.add("Sony: запустить ${app.label} не удалось (приложения нет на ТВ?)")
        false
    }

    override suspend fun extraCommand(action: String): Boolean = mutex.withLock {
        if (action == "sony_picture_off") {
            // IRCC Display/BlankScreen из фирменной таблицы Sony.
            val ok = sendIrccLocked("AAAAAQAAAAEAAAA+Aw==")
            if (ok) AppLog.add("Sony: экран выключен (Display)")
            return@withLock ok
        }
        false
    }

    override suspend fun isReachable(profile: TvProfile): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            Socket().use { s ->
                s.connect(InetSocketAddress(profile.host, profile.effectivePort()), 1500)
                true
            }
        }.getOrDefault(false)
    }

    override fun close() {
        // Stateless HTTP-протокол: держать соединение не нужно.
    }
}
