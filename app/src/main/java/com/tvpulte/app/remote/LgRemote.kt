package com.tvpulte.app.remote

import com.tvpulte.app.data.AppLog
import com.tvpulte.app.model.AppShortcut
import com.tvpulte.app.model.Brand
import com.tvpulte.app.model.NeedPinException
import com.tvpulte.app.model.RemoteKey
import com.tvpulte.app.model.TvProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * LG webOS (SSAP поверх WebSocket).
 *
 * Подключение: wss://<tv>:3001 (с 2018 года) или ws://<tv>:3000 (старше).
 * Сопряжение — два пути, пробуем оба:
 *  1) PIN: ТВ показывает 4-значный код, приложение отправляет
 *     ssap://pairing/setPin, ТВ отвечает сообщением registered с client-key.
 *  2) PROMPT: на ТВ появляется запрос «Разрешить» — пользователь
 *     подтверждает обычным пультом.
 * Полученный client-key сохраняется и прикладывается при следующих
 * подключениях, чтобы ТВ не спрашивал разрешение каждый раз.
 *
 * Кнопки D-pad/OK/Back/Home ходят через pointer-input сокет —
 * это путь, который используют родные приложения LG.
 */
class LgRemote : RemoteProtocol {
    override val brand: Brand = Brand.LG

    private var profile: TvProfile? = null
    private var ssapSocket: WebSocket? = null
    private var pointerSocket: WebSocket? = null
    private var connectedBaseUrl: String = ""
    private var freshClientKey: String = ""
    private var muted: Boolean = false

    /** Сокет может быть открыт, но register ещё не завершён (ждём PIN/Allow). */
    @Volatile
    private var registered: Boolean = false

    private val mutex = Mutex()
    private val seq = AtomicLong(0)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()

    @Volatile
    private var registerWaiter: CompletableDeferred<JSONObject>? = null

    @Volatile
    private var socketOpenedLatch: CompletableDeferred<Boolean>? = null

    private val ssapListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            socketOpenedLatch?.complete(true)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return
            when (json.optString("type")) {
                "registered" -> {
                    registered = true
                    val key = json.optJSONObject("payload")?.optString("client-key") ?: ""
                    if (key.isNotBlank()) freshClientKey = key
                    registerWaiter?.complete(json)
                    registerWaiter = null
                }
                "error" -> {
                    AppLog.add("LG: ошибка от ТВ: ${json.optString("error", json.optString("message"))}")
                    registerWaiter?.complete(json)
                    registerWaiter = null
                }
                "response" -> {
                    val id = json.optString("id")
                    if (id == REGISTER_ID) {
                        // ТВ принял register и теперь ждёт PIN (режим PIN)
                        // или подтверждение на экране (режим PROMPT).
                        val marker = JSONObject(json.toString())
                        marker.put("_registerAck", true)
                        registerWaiter?.complete(marker)
                        registerWaiter = null
                    }
                    pending.remove(id)?.complete(json)
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            socketOpenedLatch?.complete(false)
            registered = false
            AppLog.add("LG: соединение оборвалось: ${t.message}")
            ssapSocket = null
            pending.values.forEach { it.completeExceptionally(t) }
            pending.clear()
            registerWaiter?.completeExceptionally(t)
            registerWaiter = null
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            if (ssapSocket === webSocket) {
                ssapSocket = null
                registered = false
            }
        }
    }

    override suspend fun open(profile: TvProfile): TvProfile = mutex.withLock {
        this.profile = profile
        ensureConnectedLocked()
        updatedProfile()
    }

    override suspend fun pairWithPin(pin: String): TvProfile = mutex.withLock {
        val p = profile ?: error("LG: сначала откройте подключение к ТВ")
        if (ssapSocket == null) {
            // Сокет мог закрыться после показа PIN — подключаемся заново
            // и повторяем register в режиме PIN.
            connectSocketLocked(p)
            sendRegisterLocked("PIN")
            withTimeoutOrNull(8_000) { registerWaiter?.await() }
            registerWaiter = null
        }
        val waiter = CompletableDeferred<JSONObject>()
        registerWaiter = waiter
        val msg = JSONObject()
            .put("id", "setPin_1")
            .put("type", "request")
            .put("uri", "ssap://pairing/setPin")
            .put("payload", JSONObject().put("pin", pin))
        ssapSocket?.send(msg.toString())
        AppLog.add("LG: PIN отправлен телевизору")
        val result = withTimeoutOrNull(25_000) { waiter.await() }
        registerWaiter = null
        when {
            result == null -> throw IllegalStateException("LG: ТВ не ответил на PIN. Код мог истечь — попробуйте ещё раз.")
            result.optString("type") == "registered" -> {
                AppLog.add("LG: сопряжение выполнено")
                updatedProfile()
            }
            else -> throw IllegalStateException("LG: ТВ отклонил PIN (${result.optString("error", "неизвестная ошибка")}).")
        }
    }

    private fun updatedProfile(): TvProfile {
        val p = profile ?: return TvProfile()
        if (freshClientKey.isNotBlank() && freshClientKey != p.clientKey) {
            p.clientKey = freshClientKey
            AppLog.add("LG: client-key сохранён")
        }
        return p
    }

    private fun endpoints(p: TvProfile): List<String> {
        val host = p.host.trim()
        return when (p.port) {
            3000 -> listOf("ws://$host:3000/socket", "ws://$host:3000")
            3001 -> listOf("wss://$host:3001/socket", "wss://$host:3001")
            else -> listOf("wss://$host:3001/socket", "wss://$host:3001", "ws://$host:3000/socket", "ws://$host:3000")
        }
    }

    private fun baseOf(url: String): String {
        val schemeEnd = url.indexOf("://") + 3
        val pathStart = url.indexOf('/', schemeEnd)
        return if (pathStart >= 0) url.substring(0, pathStart) else url
    }

    /** Только WebSocket без register. Mutex уже удержан. */
    private suspend fun connectSocketLocked(p: TvProfile): Boolean {
        if (ssapSocket != null) return true
        for (url in endpoints(p)) {
            val latch = CompletableDeferred<Boolean>()
            socketOpenedLatch = latch
            val ws = HttpClients.trustAll.newWebSocket(
                Request.Builder().url(url).build(),
                ssapListener,
            )
            val opened = withTimeoutOrNull(5_000) { latch.await() } ?: false
            socketOpenedLatch = null
            if (opened) {
                ssapSocket = ws
                connectedBaseUrl = baseOf(url)
                AppLog.add("LG: WebSocket открыт ($url)")
                return true
            }
            runCatching { ws.cancel() }
        }
        return false
    }

    /** Полное подключение с register. Mutex уже удержан. */
    private suspend fun ensureConnectedLocked() {
        if (ssapSocket != null && registered) return
        if (ssapSocket != null && !registered) {
            // Сокет жив, но сопряжение не завершено: ТВ всё ещё показывает PIN/запрос.
            throw NeedPinException("LG показывает PIN-код на экране телевизора")
        }
        val p = profile ?: error("LG: профиль не задан")
        if (!connectSocketLocked(p)) {
            throw IllegalStateException("LG: не удалось открыть WebSocket к ${p.host} (порты 3001/3000). Проверьте, что ТВ включён и сеть одна.")
        }
        val storedKey = p.clientKey.ifBlank { freshClientKey }

        if (storedKey.isNotBlank()) {
            sendRegisterLocked("PIN")
            val res = withTimeoutOrNull(12_000) { registerWaiter?.await() }
            registerWaiter = null
            if (res != null && res.optString("type") == "registered") {
                updatedProfile()
                AppLog.add("LG: подключено с сохранённым client-key")
                return
            }
            // Ключ мог устареть (ТВ был сброшен) — пробуем сопрячься заново.
            AppLog.add("LG: сохранённый ключ не принят, запускаем сопряжение заново")
            p.clientKey = ""
            freshClientKey = ""
        }

        // Попытка 1: PIN — ТВ покажет код, пользователь введёт его в приложении.
        sendRegisterLocked("PIN")
        val pinRes = withTimeoutOrNull(20_000) { registerWaiter?.await() }
        registerWaiter = null
        when {
            pinRes != null && pinRes.optString("type") == "registered" -> {
                updatedProfile()
                return
            }
            pinRes != null && pinRes.optBoolean("_registerAck", false) -> {
                throw NeedPinException("LG показывает PIN-код на экране телевизора")
            }
            else -> {
                AppLog.add("LG: сопряжение по PIN не удалось (${pinRes?.optString("error", "нет ответа")}), пробуем PROMPT")
            }
        }

        // Попытка 2: PROMPT — пользователь нажимает «Разрешить» на ТВ.
        sendRegisterLocked("PROMPT")
        val promptRes = withTimeoutOrNull(60_000) { registerWaiter?.await() }
        registerWaiter = null
        if (promptRes != null && promptRes.optString("type") == "registered") {
            updatedProfile()
            return
        }
        closeLocked()
        throw IllegalStateException("LG: ТВ не завершил сопряжение. Нажмите «Разрешить» на экране ТВ или введите PIN из приложения.")
    }

    private fun manifest(): JSONObject = JSONObject()
        .put("manifestVersion", 1)
        .put("appVersion", "1.0")
        .put("appId", "com.tvpulte.remote")
        .put("vendorId", "TVPulte")
        .put("localizedAppNames", JSONObject().put("", "TVPulte"))
        .put("localizedVendorNames", JSONObject().put("", "TVPulte"))
        .put(
            "permissions", org.json.JSONArray(
                listOf(
                    "LAUNCH", "LAUNCH_WEBAPP", "APP_TO_APP", "CONTROL_POWER",
                    "CONTROL_AUDIO", "CONTROL_DISPLAY", "READ_CURRENT_CHANNEL",
                    "READ_RUNNING_APPS", "READ_APP_STATUS", "READ_INPUT_DEVICE_LIST",
                )
            )
        )

    private fun sendRegisterLocked(mode: String) {
        val p = profile
        val payload = JSONObject()
            .put("forcePairing", false)
            .put("pairingType", mode)
            .put("manifest", manifest())
        val key = freshClientKey.ifBlank { p?.clientKey ?: "" }
        if (key.isNotBlank()) payload.put("client-key", key)
        val waiter = CompletableDeferred<JSONObject>()
        registerWaiter = waiter
        val msg = JSONObject()
            .put("type", "register")
            .put("id", REGISTER_ID)
            .put("payload", payload)
        ssapSocket?.send(msg.toString())
        AppLog.add("LG: отправлен register (pairingType=$mode)")
    }

    /** Отправить SSAP-запрос и дождаться ответа. Возвращает payload или null по таймауту. */
    private suspend fun request(uri: String, payload: JSONObject = JSONObject(), timeoutMs: Long = 6_000): JSONObject? {
        val ws = ssapSocket ?: return null
        val id = "req_${seq.incrementAndGet()}"
        val waiter = CompletableDeferred<JSONObject>()
        pending[id] = waiter
        val msg = JSONObject()
            .put("id", id)
            .put("type", "request")
            .put("uri", uri)
            .put("payload", payload)
        if (!ws.send(msg.toString())) {
            pending.remove(id)
            return null
        }
        val res = withTimeoutOrNull(timeoutMs) { waiter.await() }
        pending.remove(id)
        return res?.optJSONObject("payload") ?: res
    }

    private suspend fun fire(uri: String, payload: JSONObject = JSONObject()): Boolean {
        val res = request(uri, payload, 5_000)
        AppLog.add("LG: $uri → ${res?.optBoolean("returnValue", true) ?: "нет ответа"}")
        return res != null || ssapSocket != null
    }

    private suspend fun ensurePointerLocked() {
        if (pointerSocket != null) return
        val payload = request("ssap://com.webos.service.networkinput/getPointerInputSocket", JSONObject(), 6_000)
        val socketPath = payload?.optString("socketPath") ?: ""
        if (socketPath.isBlank()) {
            AppLog.add("LG: pointer-input сокет не получен, кнопки пойдут через SSAP")
            return
        }
        val url = when {
            socketPath.startsWith("http") -> socketPath
            socketPath.startsWith("/") -> connectedBaseUrl + socketPath
            else -> "$connectedBaseUrl/$socketPath"
        }
        val ws = HttpClients.trustAll.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                pointerSocket = null
                AppLog.add("LG: pointer-сокет оборвался: ${t.message}")
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (pointerSocket === webSocket) pointerSocket = null
            }
        })
        pointerSocket = ws
        AppLog.add("LG: pointer-input сокет открыт")
    }

    private fun pointerButton(name: String): Boolean {
        val ws = pointerSocket ?: return false
        val frame = "type:button\nname:$name\n\n"
        return ws.send(frame)
    }

    override suspend fun sendKey(key: RemoteKey): Boolean = mutex.withLock {
        if (ssapSocket == null) ensureConnectedLocked()

        // Команды, которые в SSAP надёжнее, чем кнопками pointer-сокета.
        when (key) {
            RemoteKey.POWER, RemoteKey.POWER_OFF -> return@withLock fire("ssap://system/turnOff")
            RemoteKey.POWER_ON -> return@withLock powerOnLocked()
            RemoteKey.VOL_UP -> return@withLock fire("ssap://audio/volumeUp")
            RemoteKey.VOL_DOWN -> return@withLock fire("ssap://audio/volumeDown")
            RemoteKey.MUTE -> {
                muted = !muted
                return@withLock fire("ssap://audio/setMute", JSONObject().put("mute", muted))
            }
            RemoteKey.CH_UP -> return@withLock fire("ssap://tv/channelUp")
            RemoteKey.CH_DOWN -> return@withLock fire("ssap://tv/channelDown")
            RemoteKey.PLAY -> return@withLock fire("ssap://media.controls/play")
            RemoteKey.PAUSE -> return@withLock fire("ssap://media.controls/pause")
            RemoteKey.PLAY_PAUSE -> return@withLock fire("ssap://media.controls/pause")
            RemoteKey.STOP -> return@withLock fire("ssap://media.controls/stop")
            RemoteKey.FF -> return@withLock fire("ssap://media.controls/fastForward")
            RemoteKey.REW -> return@withLock fire("ssap://media.controls/rewind")
            else -> Unit
        }

        val pointerName = pointerNameFor(key)
        if (pointerName != null) {
            ensurePointerLocked()
            if (pointerSocket != null && pointerButton(pointerName)) {
                AppLog.add("LG: кнопка pointer $pointerName")
                return@withLock true
            }
        }

        // Запасной путь при недоступном pointer-сокете.
        val fallbackUri = when (key) {
            RemoteKey.NEXT -> "ssap://media.controls/fastForward"
            RemoteKey.PREV -> "ssap://media.controls/rewind"
            else -> null
        }
        if (fallbackUri != null) return@withLock fire(fallbackUri)
        AppLog.add("LG: кнопка ${key.name} не отправлена (нет pointer-сокета)")
        false
    }

    private fun pointerNameFor(key: RemoteKey): String? = when (key) {
        RemoteKey.UP -> "UP"
        RemoteKey.DOWN -> "DOWN"
        RemoteKey.LEFT -> "LEFT"
        RemoteKey.RIGHT -> "RIGHT"
        RemoteKey.ENTER -> "ENTER"
        RemoteKey.BACK -> "BACK"
        RemoteKey.HOME -> "HOME"
        RemoteKey.MENU -> "MENU"
        RemoteKey.EXIT -> "EXIT"
        RemoteKey.INFO -> "INFO"
        RemoteKey.GUIDE -> "GUIDE"
        RemoteKey.SETTINGS -> "SETTINGS"
        RemoteKey.SOURCE -> "INPUT"
        RemoteKey.SEARCH -> "SEARCH"
        RemoteKey.RED -> "RED"
        RemoteKey.GREEN -> "GREEN"
        RemoteKey.YELLOW -> "YELLOW"
        RemoteKey.BLUE -> "BLUE"
        RemoteKey.DIGIT_0 -> "0"
        RemoteKey.DIGIT_1 -> "1"
        RemoteKey.DIGIT_2 -> "2"
        RemoteKey.DIGIT_3 -> "3"
        RemoteKey.DIGIT_4 -> "4"
        RemoteKey.DIGIT_5 -> "5"
        RemoteKey.DIGIT_6 -> "6"
        RemoteKey.DIGIT_7 -> "7"
        RemoteKey.DIGIT_8 -> "8"
        RemoteKey.DIGIT_9 -> "9"
        else -> null
    }

    override suspend fun sendText(text: String): Boolean = mutex.withLock {
        if (ssapSocket == null) ensureConnectedLocked()
        ensurePointerLocked()
        val ws = pointerSocket ?: return@withLock false
        val frame = "type:text\ntext:$text\n\n"
        val ok = ws.send(frame)
        if (ok) AppLog.add("LG: текст отправлен через pointer-сокет")
        ok
    }

    override suspend fun launchApp(app: AppShortcut): Boolean = mutex.withLock {
        if (ssapSocket == null) ensureConnectedLocked()
        var appId = ""
        val payload = request("ssap://com.webos.applicationManager/listLaunchPoints", JSONObject(), 6_000)
        val points = payload?.optJSONArray("launchPoints")
        if (points != null) {
            for (i in 0 until points.length()) {
                val item = points.optJSONObject(i) ?: continue
                val title = item.optString("title").lowercase()
                if (app.matchNames.any { m -> title.contains(m.lowercase()) }) {
                    appId = item.optString("id")
                    break
                }
            }
        }
        if (appId.isBlank()) appId = app.idFor(Brand.LG)
        if (appId.isBlank()) {
            AppLog.add("LG: приложение ${app.label} не найдено на ТВ")
            return@withLock false
        }
        val ok = fire("ssap://system.launcher/launch", JSONObject().put("id", appId))
        if (ok) AppLog.add("LG: запуск ${app.label} (id=$appId)")
        ok
    }

    private suspend fun powerOnLocked(): Boolean {
        val p = profile ?: return false
        if (p.mac.isNotBlank()) WakeOnLan.send(p.mac, p.host)
        // system/turnOn современные прошивки игнорируют — расчёт на WoL
        // (нужно включить Mobile TV On в настройках ТВ).
        kotlinx.coroutines.delay(1_500)
        return runCatching {
            ensureConnectedLocked()
            true
        }.getOrElse {
            // ТВ мог ещё загружаться — одна повторная попытка.
            kotlinx.coroutines.delay(2_000)
            closeLocked()
            runCatching { ensureConnectedLocked(); true }.getOrDefault(false)
        }
    }

    override suspend fun powerOn(): Boolean = mutex.withLock { powerOnLocked() }

    override suspend fun powerOff(): Boolean = sendKey(RemoteKey.POWER_OFF)

    override suspend fun isReachable(profile: TvProfile): Boolean = withContextCtor(profile)

    private suspend fun withContextCtor(profile: TvProfile): Boolean = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val ports = if (profile.port == 3000) intArrayOf(3000, 3001) else intArrayOf(3001, 3000)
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

    private fun closeLocked() {
        runCatching { pointerSocket?.close(1000, "bye") }
        runCatching { ssapSocket?.close(1000, "bye") }
        pointerSocket = null
        ssapSocket = null
        registered = false
    }

    override fun close() {
        closeLocked()
    }

    companion object {
        private const val REGISTER_ID = "register_0"
    }
}
