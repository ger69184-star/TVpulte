package com.tvpulte.app.remote

import com.tvpulte.app.data.AppLog
import com.tvpulte.app.model.AppShortcut
import com.tvpulte.app.model.Brand
import com.tvpulte.app.model.RemoteKey
import com.tvpulte.app.model.TvProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder

/**
 * Roku ECP (External Control Protocol): простой HTTP API на порту 8060.
 *
 * POST /keypress/<Key>, POST /launch/<channelId>, GET /query/device-info.
 * Работает на всех Roku-приставках и Roku-телевизорах (TCL, Hisense, Sharp…).
 * С Roku OS 14.1+ для keypress нужно «Управление с мобильных приложений».
 */
class RokuRemote : RemoteProtocol {
    override val brand: Brand = Brand.ROKU

    private var profile: TvProfile? = null
    private val mutex = Mutex()

    private val keyMap: Map<RemoteKey, String> = mapOf(
        RemoteKey.POWER_OFF to "PowerOff",
        RemoteKey.POWER to "PowerOff",
        RemoteKey.POWER_ON to "PowerOn",
        RemoteKey.UP to "Up",
        RemoteKey.DOWN to "Down",
        RemoteKey.LEFT to "Left",
        RemoteKey.RIGHT to "Right",
        RemoteKey.ENTER to "Select",
        RemoteKey.BACK to "Back",
        RemoteKey.HOME to "Home",
        RemoteKey.MENU to "Info",
        RemoteKey.INFO to "Info",
        RemoteKey.SETTINGS to "Info",
        RemoteKey.SEARCH to "Search",
        RemoteKey.EXIT to "Back",
        RemoteKey.VOL_UP to "VolumeUp",
        RemoteKey.VOL_DOWN to "VolumeDown",
        RemoteKey.MUTE to "VolumeMute",
        RemoteKey.CH_UP to "ChannelUp",
        RemoteKey.CH_DOWN to "ChannelDown",
        RemoteKey.PLAY to "Play",
        RemoteKey.PAUSE to "Pause",
        RemoteKey.PLAY_PAUSE to "Play",
        RemoteKey.STOP to "Back",
        RemoteKey.FF to "Fwd",
        RemoteKey.REW to "Rev",
        RemoteKey.PREV to "InstantReplay",
        RemoteKey.DIGIT_0 to "Lit_0",
        RemoteKey.DIGIT_1 to "Lit_1",
        RemoteKey.DIGIT_2 to "Lit_2",
        RemoteKey.DIGIT_3 to "Lit_3",
        RemoteKey.DIGIT_4 to "Lit_4",
        RemoteKey.DIGIT_5 to "Lit_5",
        RemoteKey.DIGIT_6 to "Lit_6",
        RemoteKey.DIGIT_7 to "Lit_7",
        RemoteKey.DIGIT_8 to "Lit_8",
        RemoteKey.DIGIT_9 to "Lit_9",
    )

    private fun baseUrl(): String {
        val p = profile ?: error("Roku: профиль не задан")
        return "http://${p.host}:${p.effectivePort()}"
    }

    private suspend fun postLocked(path: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("${baseUrl()}$path")
                .post(ByteArray(0).toRequestBody(null))
                .build()
            HttpClients.trustAll.newCall(req).execute().use { resp ->
                val ok = resp.code in 200..299
                if (!ok) AppLog.add("Roku: $path → HTTP ${resp.code} (включено ли «Управление с мобильных приложений»?)")
                ok
            }
        }.getOrDefault(false)
    }

    override suspend fun open(profile: TvProfile): TvProfile = mutex.withLock {
        this.profile = profile
        val info = withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url("${baseUrl()}/query/device-info").get().build()
                HttpClients.trustAll.newCall(req).execute().use { resp ->
                    resp.code in 200..299
                }
            }.getOrDefault(false)
        }
        if (!info) {
            throw IllegalStateException("Roku: устройство ${profile.host}:8060 не отвечает как Roku ECP. Проверьте IP и сеть.")
        }
        profile
    }

    override suspend fun sendKey(key: RemoteKey): Boolean = mutex.withLock {
        if (key == RemoteKey.POWER_ON) return@withLock powerOnLocked()
        val name = keyMap[key]
        if (name == null) {
            AppLog.add("Roku: кнопка ${key.name} не поддерживается ECP")
            return@withLock false
        }
        val ok = postLocked("/keypress/$name")
        if (ok) AppLog.add("Roku: отправлено $name")
        ok
    }

    private suspend fun powerOnLocked(): Boolean {
        // Часть Roku-моделей принимает PowerOn по ECP из сетевого standby;
        // остальные включаются только WoL (Fast TV Start).
        val viaKey = postLocked("/keypress/PowerOn")
        if (viaKey) return true
        val p = profile
        if (p != null && p.mac.isNotBlank()) return WakeOnLan.send(p.mac, p.host)
        return false
    }

    override suspend fun powerOn(): Boolean = mutex.withLock { powerOnLocked() }

    override suspend fun powerOff(): Boolean = sendKey(RemoteKey.POWER_OFF)

    override suspend fun launchApp(app: AppShortcut): Boolean = mutex.withLock {
        val id = app.idFor(Brand.ROKU)
        if (id.isBlank()) {
            AppLog.add("Roku: нет channel id для ${app.label}")
            return@withLock false
        }
        val ok = postLocked("/launch/$id")
        if (ok) AppLog.add("Roku: запуск ${app.label} (channel $id)")
        ok
    }

    override suspend fun sendText(text: String): Boolean = mutex.withLock {
        var allOk = true
        for (ch in text) {
            val encoded = if (ch == ' ') "%20" else URLEncoder.encode(ch.toString(), "UTF-8")
            if (!postLocked("/keypress/Lit_$encoded")) allOk = false
        }
        allOk
    }

    override suspend fun isReachable(profile: TvProfile): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            Socket().use { s ->
                s.connect(InetSocketAddress(profile.host, profile.effectivePort()), 1500)
                true
            }
        }.getOrDefault(false)
    }

    override fun close() = Unit
}
