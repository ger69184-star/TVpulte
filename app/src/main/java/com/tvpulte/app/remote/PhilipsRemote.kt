package com.tvpulte.app.remote

import android.util.Base64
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
import okhttp3.Authenticator
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.Route
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * HTTP Digest-авторизация для JointSpace API 6.
 * ТВ присылает challenge в WWW-Authenticate, мы считаем MD5-ответ
 * по RFC 7616 (MD5, qop=auth).
 */
private class DigestAuthenticator(
    private val username: String,
    private val password: String,
) : Authenticator {

    override fun authenticate(route: Route?, response: Response): Request? {
        var prior = response
        var count = 0
        while (prior.priorResponse != null) {
            count++
            prior = prior.priorResponse!!
        }
        if (count >= 2) return null

        val challenge = response.header("WWW-Authenticate") ?: return null
        if (!challenge.startsWith("Digest", ignoreCase = true)) return null

        fun param(name: String): String? =
            Regex("""$name="?([^",]+)"?""").find(challenge)?.groupValues?.get(1)

        val realm = param("realm") ?: return null
        val nonce = param("nonce") ?: return null
        val opaque = param("opaque")
        val qopRaw = param("qop")
        val qop = qopRaw?.split(",")?.firstOrNull { it.trim() == "auth" }?.trim() ?: qopRaw

        val method = response.request.method
        val uri = response.request.url.let { u ->
            val p = u.encodedPath.ifBlank { "/" }
            if (u.encodedQuery.isNullOrBlank()) p else "$p?${u.encodedQuery}"
        }
        val nc = "00000001"
        val cnonce = UUID.randomUUID().toString().replace("-", "").take(16)

        fun md5(s: String): String =
            MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        val ha1 = md5("$username:$realm:$password")
        val ha2 = md5("$method:$uri")
        val digestResponse = if (qop == "auth") {
            md5("$ha1:$nonce:$nc:$cnonce:$qop:$ha2")
        } else {
            md5("$ha1:$nonce:$ha2")
        }

        val header = StringBuilder("Digest ")
            .append("username=\"$username\", ")
            .append("realm=\"$realm\", ")
            .append("nonce=\"$nonce\", ")
            .append("uri=\"$uri\", ")
            .append("response=\"$digestResponse\"")
        if (qop == "auth") {
            header.append(", qop=$qop, nc=$nc, cnonce=\"$cnonce\"")
        }
        if (opaque != null) header.append(", opaque=\"$opaque\"")

        return response.request.newBuilder()
            .header("Authorization", header.toString())
            .build()
    }
}

/**
 * Philips JointSpace (Android TV 2016+, Saphi, Titan OS).
 *
 * Варианты транспорта: HTTPS 1926 (Android-модели, API 6, digest-сопряжение
 * по PIN) и HTTP 1925 (Saphi и старые API без сопряжения).
 *
 * Сопряжение API 6: POST /6/pair/request заставляет ТВ показать PIN и
 * выдаёт разовый ключ; затем POST /6/pair/grant с Digest(deviceId, key)
 * и подписью HMAC-SHA1(sharedKey, timestamp+pin). Общий ключ — тот же,
 * что используют официальные приложения Philips (публично известен
 * из сообщества ha-philipsjs/pylips).
 */
class PhilipsRemote : RemoteProtocol {
    override val brand: Brand = Brand.PHILIPS

    private var profile: TvProfile? = null
    private var baseUrl: String = ""
    private var apiVersion: Int = 6
    private var secured: Boolean = false
    private var ambilightOn: Boolean = false

    private var pendingDeviceId: String = ""
    private var pendingKey: String = ""
    private var pendingTimestamp: Long = 0

    private val mutex = Mutex()

    private val keyMap: Map<RemoteKey, String> = mapOf(
        RemoteKey.POWER to "Standby",
        RemoteKey.POWER_OFF to "Standby",
        RemoteKey.UP to "CursorUp",
        RemoteKey.DOWN to "CursorDown",
        RemoteKey.LEFT to "CursorLeft",
        RemoteKey.RIGHT to "CursorRight",
        RemoteKey.ENTER to "Confirm",
        RemoteKey.BACK to "Back",
        RemoteKey.HOME to "Home",
        RemoteKey.MENU to "Options",
        RemoteKey.SETTINGS to "Options",
        RemoteKey.GUIDE to "Guide",
        RemoteKey.EXIT to "Exit",
        RemoteKey.INFO to "Info",
        RemoteKey.SEARCH to "Search",
        RemoteKey.SOURCE to "Source",
        RemoteKey.DIGIT_0 to "Digit0",
        RemoteKey.DIGIT_1 to "Digit1",
        RemoteKey.DIGIT_2 to "Digit2",
        RemoteKey.DIGIT_3 to "Digit3",
        RemoteKey.DIGIT_4 to "Digit4",
        RemoteKey.DIGIT_5 to "Digit5",
        RemoteKey.DIGIT_6 to "Digit6",
        RemoteKey.DIGIT_7 to "Digit7",
        RemoteKey.DIGIT_8 to "Digit8",
        RemoteKey.DIGIT_9 to "Digit9",
        RemoteKey.VOL_UP to "VolumeUp",
        RemoteKey.VOL_DOWN to "VolumeDown",
        RemoteKey.MUTE to "Mute",
        RemoteKey.CH_UP to "ChannelUp",
        RemoteKey.CH_DOWN to "ChannelDown",
        RemoteKey.PLAY to "Play",
        RemoteKey.PAUSE to "Pause",
        RemoteKey.PLAY_PAUSE to "PlayPause",
        RemoteKey.STOP to "Stop",
        RemoteKey.FF to "FastForward",
        RemoteKey.REW to "Rewind",
        RemoteKey.NEXT to "Next",
        RemoteKey.PREV to "Previous",
        RemoteKey.RED to "Red",
        RemoteKey.GREEN to "Green",
        RemoteKey.YELLOW to "Yellow",
        RemoteKey.BLUE to "Blue",
    )

    private fun client(withDigest: Boolean): okhttp3.OkHttpClient {
        val p = profile
        return if (withDigest && p != null && p.clientKey.isNotBlank() && p.token.isNotBlank()) {
            HttpClients.trustAll.newBuilder()
                .authenticator(DigestAuthenticator(p.clientKey, p.token))
                .build()
        } else {
            HttpClients.trustAll
        }
    }

    private suspend fun httpGet(url: String, withDigest: Boolean = true): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url(url).get().build()
                client(withDigest).newCall(req).execute().use { resp ->
                    resp.code to (resp.body?.string() ?: "")
                }
            }.getOrDefault(-1 to "")
        }

    private suspend fun httpPost(url: String, body: JSONObject, withDigest: Boolean = true): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url(url)
                    .post(body.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                client(withDigest).newCall(req).execute().use { resp ->
                    resp.code to (resp.body?.string() ?: "")
                }
            }.getOrDefault(-1 to "")
        }

    /** Запрос с явно заданными digest-креденшалами (нужно для pair/grant). */
    private suspend fun httpPostWithDigest(url: String, body: JSONObject, user: String, pass: String): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val client = HttpClients.trustAll.newBuilder()
                    .authenticator(DigestAuthenticator(user, pass))
                    .build()
                val req = Request.Builder()
                    .url(url)
                    .post(body.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                client.newCall(req).execute().use { resp ->
                    resp.code to (resp.body?.string() ?: "")
                }
            }.getOrDefault(-1 to "")
        }

    private suspend fun detectBaseLocked(): Boolean {
        val p = profile ?: return false
        val host = p.host.trim()
        val candidates = mutableListOf<Triple<String, Int, String>>()
        // (url, версия API, маркер порта)
        if (p.port == 1925) {
            candidates.add(Triple("http://$host:1925", 6, "1925"))
            candidates.add(Triple("http://$host:1925", 1, "1925"))
            candidates.add(Triple("https://$host:1926", 6, "1926"))
        } else {
            candidates.add(Triple("https://$host:1926", 6, "1926"))
            candidates.add(Triple("http://$host:1925", 6, "1925"))
            candidates.add(Triple("http://$host:1925", 1, "1925"))
            candidates.add(Triple("https://$host:1926", 1, "1926"))
        }
        for ((base, version, _) in candidates) {
            val (code, text) = httpGet("$base/$version/system", withDigest = false)
            if (code == 200) {
                baseUrl = base
                apiVersion = version
                secured = text.contains("digest", ignoreCase = true) ||
                    text.contains("secured_transport", ignoreCase = true)
                AppLog.add("Philips: JointSpace найден: $base (API $version${if (secured) ", требуется PIN-сопряжение" else ", без сопряжения"})")
                return true
            }
        }
        return false
    }

    override suspend fun open(profile: TvProfile): TvProfile = mutex.withLock {
        this.profile = profile
        if (baseUrl.isBlank() && !detectBaseLocked()) {
            throw IllegalStateException("Philips: JointSpace API не отвечает на ${profile.host} (1925/1926). Возможно, ТВ выключен или JointSpace отключён в настройках сети. Для Android-моделей без JointSpace используйте тип «Android TV / Google TV».")
        }
        if (secured && profile.clientKey.isBlank()) {
            // Заставляем ТВ показать PIN и просим пользователя ввести его.
            startPairingLocked()
            throw NeedPinException("Philips показывает PIN-код на экране телевизора")
        }
        profile
    }

    private fun randomHex(bytes: Int): String =
        UUID.randomUUID().toString().replace("-", "").take(bytes * 2)

    private fun findKeyRecursive(json: JSONObject, keys: List<String>): String {
        for (k in keys) {
            val v = json.optString(k)
            if (v.isNotBlank()) return v
        }
        val names = json.keys()
        while (names.hasNext()) {
            val child = json.opt(names.next())
            if (child is JSONObject) {
                val found = findKeyRecursive(child, keys)
                if (found.isNotBlank()) return found
            }
        }
        return ""
    }

    private fun findTimestampRecursive(json: JSONObject): Long {
        val direct = json.optLong("timestamp", 0)
        if (direct > 0) return direct
        val names = json.keys()
        while (names.hasNext()) {
            val child = json.opt(names.next())
            if (child is JSONObject) {
                val found = findTimestampRecursive(child)
                if (found > 0) return found
            }
        }
        return 0
    }

    /** Старт сопряжения: ТВ показывает PIN. Mutex уже удержан. */
    private suspend fun startPairingLocked() {
        val p = profile ?: error("Philips: профиль не задан")
        pendingDeviceId = p.clientKey.ifBlank { randomHex(16) }
        val payloads = listOf(
            JSONObject().put(
                "scope",
                JSONObject()
                    .put("type", "access")
                    .put(
                        "device", JSONObject()
                            .put("device_id", pendingDeviceId)
                            .put("device_name", "TVPulte")
                            .put("device_os", "Android")
                    )
                    .put(
                        "access_level",
                        org.json.JSONArray().put(
                            JSONObject()
                                .put("device_id", pendingDeviceId)
                                .put("level", "read-write")
                        )
                    )
            ),
            JSONObject().put(
                "access", JSONObject()
                    .put("device_id", pendingDeviceId)
                    .put("device_name", "TVPulte")
            ),
        )
        for (payload in payloads) {
            val (code, text) = httpPost("$baseUrl/$apiVersion/pair/request", payload, withDigest = false)
            if (code in 200..299) {
                val json = runCatching { JSONObject(text) }.getOrNull() ?: continue
                val key = findKeyRecursive(json, listOf("key", "auth_key", "authKey"))
                pendingKey = key
                pendingTimestamp = findTimestampRecursive(json)
                if (pendingKey.isNotBlank()) {
                    AppLog.add("Philips: ТВ показал PIN, ключ сопряжения получен")
                    return
                }
                AppLog.add("Philips: pair/request ответил без ключа: $text")
            } else {
                AppLog.add("Philips: pair/request HTTP $code")
            }
        }
        throw IllegalStateException("Philips: не удалось запустить сопряжение. Убедитесь, что ТВ включён и JointSpace разрешён.")
    }

    /** Общий секрет приложений Philips (публично известен из ha-philipsjs/pylips). */
    private val sharedSecret: ByteArray by lazy {
        Base64.decode(
            "ZmVay1EQVFOaZhwQ4Kv81ypLAZNczV9sG4KkseXWn1NEk6cXmPKO/MCa9sryslvLCFMnNe4Z4CPXzToowvhHvA==",
            Base64.DEFAULT,
        )
    }

    override suspend fun pairWithPin(pin: String): TvProfile = mutex.withLock {
        val p = profile ?: error("Philips: профиль не задан")
        if (baseUrl.isBlank()) detectBaseLocked()
        if (pendingKey.isBlank()) {
            // PIN на экране устарел относительно этого запроса — запускаем заново
            // и просим пользователя ввести новый код.
            startPairingLocked()
            throw NeedPinException("Philips показал новый PIN-код на экране телевизора")
        }
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(sharedSecret, "HmacSHA1"))
        val signature = Base64.encodeToString(
            mac.doFinal("$pendingTimestamp$pin".toByteArray(Charsets.UTF_8)),
            Base64.NO_WRAP,
        )
        val body = JSONObject().put(
            "auth", JSONObject()
                .put("pin", pin)
                .put("auth_app_id", pendingDeviceId)
                .put("auth_appId", pendingDeviceId)
                .put("timestamp", pendingTimestamp)
                .put("signature", signature)
        )
        val (code, text) = httpPostWithDigest(
            "$baseUrl/$apiVersion/pair/grant", body, pendingDeviceId, pendingKey,
        )
        if (code !in 200..299) {
            throw IllegalStateException("Philips: ТВ отклонил PIN (HTTP $code). Попробуйте ещё раз — код быстро истекает.")
        }
        val json = runCatching { JSONObject(text) }.getOrNull()
        val grantedKey = if (json != null) {
            findKeyRecursive(json, listOf("auth_key", "authKey", "key"))
        } else ""
        p.clientKey = pendingDeviceId
        // Grant может вернуть отдельные креденшелы, а может подтвердить
        // пару (deviceId, key из pair/request) — она и нужна для Digest.
        p.token = grantedKey.ifBlank { pendingKey }
        pendingKey = ""
        AppLog.add("Philips: сопряжение по PIN выполнено")
        p
    }

    private suspend fun powerStateLocked(): String? {
        val paths = listOf("powerstate", "system/powerstate")
        for (path in paths) {
            val (code, text) = httpGet("$baseUrl/$apiVersion/$path")
            if (code == 200) {
                val json = runCatching { JSONObject(text) }.getOrNull()
                val state = json?.optString("powerstate") ?: json?.optString("powerState") ?: ""
                if (state.isNotBlank()) return state
            }
        }
        return null
    }

    private suspend fun sendKeyLocked(keyName: String): Boolean {
        val body = if (apiVersion >= 5) {
            JSONObject().put("key", keyName)
        } else {
            JSONObject().put("keyb", keyName)
        }
        val path = if (apiVersion >= 5) "input/key" else "input/keyb"
        val (code, _) = httpPost("$baseUrl/$apiVersion/$path", body)
        if (code in 200..299) AppLog.add("Philips: отправлено $keyName")
        else AppLog.add("Philips: кнопка $keyName отклонена (HTTP $code)")
        return code in 200..299
    }

    override suspend fun sendKey(key: RemoteKey): Boolean = mutex.withLock {
        if (baseUrl.isBlank()) detectBaseLocked()
        when (key) {
            RemoteKey.POWER_ON -> return@withLock powerOnLocked()
            RemoteKey.POWER, RemoteKey.POWER_OFF -> {
                // Соединение открыто => ТВ включён, Standby его выключит.
                return@withLock sendKeyLocked("Standby")
            }
            else -> Unit
        }
        val name = keyMap[key]
        if (name == null) {
            AppLog.add("Philips: кнопка ${key.name} не поддерживается JointSpace")
            return@withLock false
        }
        sendKeyLocked(name)
    }

    private suspend fun powerOnLocked(): Boolean {
        val p = profile ?: return false
        var powered = false
        val state = powerStateLocked()
        if (state != null && state.contains("on", ignoreCase = true) && !state.contains("off", ignoreCase = true)) {
            return true // уже включён
        }
        if (p.mac.isNotBlank()) WakeOnLan.send(p.mac, p.host)
        kotlinx.coroutines.delay(1_200)
        // Standby — toggle: шлём только если точно знаем, что ТВ выключен,
        // либо когда состояние неизвестно и WoL не сработал (лучше рискнуть,
        // чем не включить вовсе).
        val stateAfter = powerStateLocked()
        if (stateAfter == null || stateAfter.contains("off", ignoreCase = true)) {
            powered = sendKeyLocked("Standby")
        }
        return powered
    }

    override suspend fun powerOn(): Boolean = mutex.withLock { powerOnLocked() }

    override suspend fun powerOff(): Boolean = sendKey(RemoteKey.POWER_OFF)

    override suspend fun launchApp(app: AppShortcut): Boolean = mutex.withLock {
        if (baseUrl.isBlank()) detectBaseLocked()
        val candidates = listOfNotNull(
            app.androidPackage.ifBlank { null },
            app.label,
            app.idFor(Brand.PHILIPS).ifBlank { null },
        ).distinct()
        for (candidate in candidates) {
            val body = JSONObject().put("type", "application").put("id", candidate)
            val (code, _) = httpPost("$baseUrl/$apiVersion/applications", body)
            if (code in 200..299) {
                AppLog.add("Philips: запуск ${app.label} (id=$candidate)")
                return@withLock true
            }
        }
        AppLog.add("Philips: запустить ${app.label} через JointSpace не удалось (приложения может не быть на ТВ)")
        false
    }

    override suspend fun sendText(text: String): Boolean = mutex.withLock {
        if (baseUrl.isBlank()) detectBaseLocked()
        val (code, _) = httpPost(
            "$baseUrl/$apiVersion/input/textentry",
            JSONObject().put("textentry", text),
        )
        code in 200..299
    }

    override suspend fun extraCommand(action: String): Boolean = mutex.withLock {
        if (baseUrl.isBlank()) detectBaseLocked()
        if (action == "philips_ambilight") {
            // Текущее состояние Ambilight пробуем прочитать, иначе — локальный toggle.
            val (getCode, getText) = httpGet("$baseUrl/$apiVersion/ambilight/current")
            if (getCode == 200) {
                val json = runCatching { JSONObject(getText) }.getOrNull()
                val onNow = json?.opt("on")
                ambilightOn = when (onNow) {
                    is Boolean -> onNow
                    is String -> onNow.equals("true", true)
                    else -> !ambilightOn
                }
            } else {
                ambilightOn = !ambilightOn
            }
            val (code, _) = httpPost(
                "$baseUrl/$apiVersion/ambilight/current",
                JSONObject().put("on", ambilightOn),
            )
            if (code in 200..299) AppLog.add("Philips: Ambilight ${if (ambilightOn) "включён" else "выключен"}")
            return@withLock code in 200..299
        }
        false
    }

    override suspend fun isReachable(profile: TvProfile): Boolean = withContext(Dispatchers.IO) {
        val ports = if (profile.port == 1925) intArrayOf(1925, 1926) else intArrayOf(1926, 1925)
        for (port in ports) {
            val ok = runCatching {
                Socket().use { s ->
                    s.connect(InetSocketAddress(profile.host, port), 1200)
                    true
                }
            }.getOrDefault(false)
            if (ok) return@withContext true
        }
        false
    }

    override fun close() {
        // Stateless HTTP.
    }
}
