package com.tvpulte.app.remote

import android.util.Base64
import com.tvpulte.app.data.AppLog
import com.tvpulte.app.model.AppShortcut
import com.tvpulte.app.model.Brand
import com.tvpulte.app.model.RemoteKey
import com.tvpulte.app.model.TvProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import okhttp3.Response
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Samsung Smart TV (Tizen, 2016–2026).
 *
 * Протокол: WebSocket-канал пульта на порту 8002 (TLS, самоподписанный
 * сертификат) у новых моделей и 8001 (plain) у старых.
 *
 * Сопряжение: первое подключение без токена показывает на ТВ запрос
 * «Разрешить подключение?»; после нажатия «Разрешить» телевизор
 * присылает в событии ms.channel.connect токен — его нужно сохранить
 * и прикладывать в URL при следующих подключениях, иначе ТВ будет
 * показывать запрос при каждом подключении.
 */
class SamsungRemote : RemoteProtocol {
    override val brand: Brand = Brand.SAMSUNG

    private var profile: TvProfile? = null
    private var socket: WebSocket? = null
    private var freshToken: String = ""
    private val mutex = Mutex()

    private var installedAppsWaiter: CompletableDeferred<List<Pair<String, String>>>? = null

    private val keyMap: Map<RemoteKey, String> = mapOf(
        RemoteKey.POWER to "KEY_POWER",
        RemoteKey.POWER_OFF to "KEY_POWER",
        RemoteKey.POWER_ON to "KEY_POWER",
        RemoteKey.UP to "KEY_UP",
        RemoteKey.DOWN to "KEY_DOWN",
        RemoteKey.LEFT to "KEY_LEFT",
        RemoteKey.RIGHT to "KEY_RIGHT",
        RemoteKey.ENTER to "KEY_ENTER",
        RemoteKey.BACK to "KEY_RETURN",
        RemoteKey.HOME to "KEY_HOME",
        RemoteKey.MENU to "KEY_MENU",
        RemoteKey.GUIDE to "KEY_GUIDE",
        RemoteKey.EXIT to "KEY_EXIT",
        RemoteKey.INFO to "KEY_INFO",
        RemoteKey.SETTINGS to "KEY_TOOLS",
        RemoteKey.SOURCE to "KEY_SOURCE",
        RemoteKey.SEARCH to "KEY_SEARCH",
        RemoteKey.DIGIT_0 to "KEY_0",
        RemoteKey.DIGIT_1 to "KEY_1",
        RemoteKey.DIGIT_2 to "KEY_2",
        RemoteKey.DIGIT_3 to "KEY_3",
        RemoteKey.DIGIT_4 to "KEY_4",
        RemoteKey.DIGIT_5 to "KEY_5",
        RemoteKey.DIGIT_6 to "KEY_6",
        RemoteKey.DIGIT_7 to "KEY_7",
        RemoteKey.DIGIT_8 to "KEY_8",
        RemoteKey.DIGIT_9 to "KEY_9",
        RemoteKey.DASH to "KEY_MINUS",
        RemoteKey.VOL_UP to "KEY_VOLUP",
        RemoteKey.VOL_DOWN to "KEY_VOLDOWN",
        RemoteKey.MUTE to "KEY_MUTE",
        RemoteKey.CH_UP to "KEY_CHUP",
        RemoteKey.CH_DOWN to "KEY_CHDOWN",
        RemoteKey.PLAY to "KEY_PLAY",
        RemoteKey.PAUSE to "KEY_PAUSE",
        RemoteKey.PLAY_PAUSE to "KEY_PLAY",
        RemoteKey.STOP to "KEY_STOP",
        RemoteKey.FF to "KEY_FF",
        RemoteKey.REW to "KEY_REW",
        RemoteKey.NEXT to "KEY_NEXT",
        RemoteKey.PREV to "KEY_PREV",
        RemoteKey.RED to "KEY_RED",
        RemoteKey.GREEN to "KEY_GREEN",
        RemoteKey.YELLOW to "KEY_YELLOW",
        RemoteKey.BLUE to "KEY_BLUE",
        RemoteKey.SLEEP to "KEY_SLEEP",
        RemoteKey.SUBTITLE to "KEY_CAPTION",
    )

    override suspend fun open(profile: TvProfile): TvProfile {
        mutex.withLock {
            this.profile = profile
            ensureConnectedLocked()
            return updatedProfile()
        }
    }

    private fun updatedProfile(): TvProfile {
        val p = profile ?: return TvProfile()
        if (freshToken.isNotBlank() && freshToken != p.token) {
            p.token = freshToken
            AppLog.add("Samsung: получен новый token сопряжения, сохранён")
        }
        return p
    }

    /** Подключение с попытками по приоритетным endpoint'ам. Mutex уже удержан. */
    private suspend fun ensureConnectedLocked() {
        if (socket != null) return
        val p = profile ?: error("Samsung: профиль не задан")
        val endpoints = if (p.port == 8001) {
            listOf(8001 to false, 8002 to true)
        } else {
            listOf(8002 to true, 8001 to false)
        }
        var lastError: String? = null
        for ((port, secure) in endpoints) {
            val ok = tryConnectLocked(p, port, secure)
            if (ok) {
                AppLog.add("Samsung: подключено к ${p.host}:$port")
                updatedProfile()
                return
            }
            lastError = "порт $port недоступен"
        }
        throw IllegalStateException("Samsung: не удалось подключиться к ${p.host} (${lastError ?: "нет ответа"}). ТВ должен быть включён, а телефон — в той же сети.")
    }

    private suspend fun tryConnectLocked(p: TvProfile, port: Int, secure: Boolean): Boolean {
        val appNameB64 = Base64.encodeToString("TVPulteRemote".toByteArray(), Base64.NO_WRAP)
        val urlBuilder = okhttp3.HttpUrl.Builder()
            .scheme(if (secure) "https" else "http")
            .host(p.host)
            .port(port)
            .addPathSegment("api")
            .addPathSegment("v2")
            .addPathSegment("channels")
            .addPathSegment("samsung.remote.control")
            .addQueryParameter("name", appNameB64)
        val tokenToUse = freshToken.ifBlank { p.token }
        if (tokenToUse.isNotBlank()) {
            urlBuilder.addQueryParameter("token", tokenToUse)
        }
        val url = urlBuilder.build()
        val wsUrl = url.toString().replaceFirst(if (secure) "https://" else "http://", if (secure) "wss://" else "ws://")

        val done = CompletableDeferred<Boolean>()
        val hasToken = tokenToUse.isNotBlank()
        val request = Request.Builder().url(wsUrl).build()
        val ws = HttpClients.trustAll.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                // С токеном соединение сразу рабочее. Без токена ждём
                // ms.channel.connect — это и есть нажатие «Разрешить» на ТВ.
                if (hasToken) done.complete(true)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleMessage(text)
                if (done.isCompleted) return
                runCatching {
                    val json = JSONObject(text)
                    when (json.optString("event")) {
                        "ms.channel.connect" -> {
                            val token = json.optJSONObject("data")?.optString("token") ?: ""
                            if (token.isNotBlank()) freshToken = token
                            done.complete(true)
                        }
                        "ms.channel.unauthorized", "ms.error" -> {
                            AppLog.add("Samsung: ТВ отклонил подключение: ${json.optString("event")}")
                            done.complete(false)
                        }
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (socket === webSocket) socket = null
                if (!done.isCompleted) done.complete(false)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (socket === webSocket) socket = null
                if (!done.isCompleted) done.complete(false)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (socket === webSocket) socket = null
            }
        })

        val waitMs = if (hasToken) 6_000L else 60_000L
        val connected = withTimeoutOrNull(waitMs) { done.await() } ?: false
        if (!connected) {
            runCatching { ws.cancel() }
            return false
        }
        socket = ws
        return true
    }

    private fun handleMessage(text: String) {
        runCatching {
            val json = JSONObject(text)
            if (json.optString("event") == "ed.installedApp.get") {
                val apps = parseInstalledApps(json.opt("data"))
                installedAppsWaiter?.complete(apps)
                installedAppsWaiter = null
            }
        }
    }

    /** Рекурсивно ищем в ответе ТВ массивы объектов с appId/name. */
    private fun parseInstalledApps(node: Any?): MutableList<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        fun walk(n: Any?) {
            when (n) {
                is JSONObject -> {
                    val id = n.optString("appId").ifBlank { n.optString("id") }
                    val name = n.optString("name")
                    if (id.isNotBlank() && name.isNotBlank()) out.add(id to name)
                    n.keys().forEach { k -> walk(n.opt(k)) }
                }
                is JSONArray -> for (i in 0 until n.length()) walk(n.opt(i))
            }
        }
        walk(node)
        return out
    }

    private fun sendRaw(json: String): Boolean {
        val ws = socket ?: return false
        return ws.send(json)
    }

    private fun keyPayload(code: String): String = JSONObject()
        .put("method", "ms.remote.control")
        .put(
            "params", JSONObject()
                .put("Cmd", "Click")
                .put("DataOfCmd", code)
                .put("Option", false)
                .put("TypeOfRemote", "SendRemoteKey")
        )
        .toString()

    override suspend fun sendKey(key: RemoteKey): Boolean = mutex.withLock {
        val code = keyMap[key]
        if (code == null) {
            AppLog.add("Samsung: кнопка ${key.name} не поддерживается протоколом")
            return@withLock false
        }
        if (socket == null) ensureConnectedLocked()
        val ok = sendRaw(keyPayload(code))
        if (ok) AppLog.add("Samsung: отправлено $code")
        ok
    }

    override suspend fun sendText(text: String): Boolean = mutex.withLock {
        if (socket == null) ensureConnectedLocked()
        val b64 = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val start = JSONObject()
            .put("method", "ms.remote.control")
            .put(
                "params", JSONObject()
                    .put("Cmd", "SendInputString")
                    .put("DataOfCmd", b64)
                    .put("Option", false)
                    .put("TypeOfRemote", "SendRemoteKey")
            )
            .toString()
        val end = JSONObject()
            .put("method", "ms.remote.control")
            .put(
                "params", JSONObject()
                    .put("Cmd", "SendInputEnd")
                    .put("DataOfCmd", "")
                    .put("Option", false)
                    .put("TypeOfRemote", "SendRemoteKey")
            )
            .toString()
        val ok = sendRaw(start) && sendRaw(end)
        if (ok) AppLog.add("Samsung: текст отправлен в ТВ")
        ok
    }

    override suspend fun launchApp(app: AppShortcut): Boolean = mutex.withLock {
        if (socket == null) ensureConnectedLocked()
        val p = profile ?: return@withLock false

        // 1) Спрашиваем у ТВ список установленных приложений и ищем по названию —
        //    это надёжнее захардкоженных id, которые вендор может менять.
        var appId = ""
        val waiter = CompletableDeferred<List<Pair<String, String>>>()
        installedAppsWaiter = waiter
        val emit = JSONObject()
            .put("method", "ms.channel.emit")
            .put(
                "params", JSONObject()
                    .put("event", "ed.installedApp.get")
                    .put("to", "host")
            )
            .toString()
        sendRaw(emit)
        val installed = withTimeoutOrNull(3_000) { waiter.await() }
        if (installed != null) {
            val match = installed.firstOrNull { pair ->
                app.matchNames.any { m -> pair.second.lowercase().contains(m.lowercase()) }
            }
            if (match != null) appId = match.first
        }
        if (installedAppsWaiter == waiter) installedAppsWaiter = null

        // 2) Запасной вариант — известный id из каталога.
        if (appId.isBlank()) appId = app.idFor(Brand.SAMSUNG)
        if (appId.isBlank()) {
            AppLog.add("Samsung: не нашёл приложение ${app.label} — ни в списке ТВ, ни в каталоге")
            return@withLock false
        }

        val launch = JSONObject()
            .put("method", "ms.channel.emit")
            .put(
                "params", JSONObject()
                    .put("event", "ed.apps.launch")
                    .put("to", "host")
                    .put("data", JSONObject().put("appId", appId).put("app_type", 4))
            )
            .toString()
        val ok = sendRaw(launch)
        if (ok) AppLog.add("Samsung: запуск ${app.label} (appId=$appId)")
        // Дополнительно пробуем REST-пуск как запасной канал на старых прошивках.
        if (!ok) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val req = okhttp3.Request.Builder()
                        .url("http://${p.host}:8001/api/v2/applications/$appId")
                        .post(ByteArray(0).toRequestBody(null))
                        .build()
                    HttpClients.trustAll.newCall(req).execute().close()
                }
            }
        }
        ok
    }

    override suspend fun powerOn(): Boolean {
        val p = profile ?: return false
        if (p.mac.isNotBlank()) {
            WakeOnLan.send(p.mac, p.host)
        }
        // У Samsung соединение по 8002 с токеном работает из standby,
        // а само открытие канала многие модели считают сигналом включения.
        // KEY_POWER при этом не шлём: это toggle, и он тут же выключит ТВ обратно.
        return runCatching {
            open(p)
            true
        }.getOrDefault(false)
    }

    override suspend fun powerOff(): Boolean {
        // Соединение открыто => ТВ точно включён, toggle KEY_POWER его выключит.
        return sendKey(RemoteKey.POWER_OFF)
    }

    override suspend fun isReachable(profile: TvProfile): Boolean = withContext(Dispatchers.IO) {
        val ports = if (profile.port == 8001) intArrayOf(8001, 8002) else intArrayOf(8002, 8001)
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
        runCatching { socket?.close(1000, "bye") }
        socket = null
    }
}
