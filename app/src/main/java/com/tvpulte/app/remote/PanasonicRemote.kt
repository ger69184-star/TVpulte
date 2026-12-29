package com.tvpulte.app.remote

import com.tvpulte.app.data.AppLog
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

/**
 * Panasonic VIERA (VIERA Link по сети).
 *
 * SOAP на порт 55000: POST /nrc/control_0, действие X_SendKey
 * сервиса urn:panasonic-com:service:p00NetworkControl:1,
 * коды вида NRC_VOLUP-ONOFF, NRC_UP-ONOFF, NRC_POWER-ONOFF…
 *
 * На ТВ нужно включить «TV Remote» и Wake on LAN:
 * Сеть → Настройки приложения TV Remote.
 */
class PanasonicRemote : RemoteProtocol {
    override val brand: Brand = Brand.PANASONIC

    private var profile: TvProfile? = null
    private val mutex = Mutex()

    private val keyMap: Map<RemoteKey, String> = mapOf(
        RemoteKey.POWER to "NRC_POWER-ONOFF",
        RemoteKey.POWER_OFF to "NRC_POWER-ONOFF",
        RemoteKey.POWER_ON to "NRC_POWER-ONOFF",
        RemoteKey.UP to "NRC_UP-ONOFF",
        RemoteKey.DOWN to "NRC_DOWN-ONOFF",
        RemoteKey.LEFT to "NRC_LEFT-ONOFF",
        RemoteKey.RIGHT to "NRC_RIGHT-ONOFF",
        RemoteKey.ENTER to "NRC_ENTER-ONOFF",
        RemoteKey.BACK to "NRC_RETURN-ONOFF",
        RemoteKey.HOME to "NRC_HOME-ONOFF",
        RemoteKey.MENU to "NRC_VTOOLS-ONOFF",
        RemoteKey.SETTINGS to "NRC_SUBMENU-ONOFF",
        RemoteKey.EXIT to "NRC_CANCEL-ONOFF",
        RemoteKey.GUIDE to "NRC_GUIDE-ONOFF",
        RemoteKey.INFO to "NRC_INFO-ONOFF",
        RemoteKey.SOURCE to "NRC_CHG_INPUT-ONOFF",
        RemoteKey.SEARCH to "NRC_SEARCH-ONOFF",
        RemoteKey.DIGIT_0 to "NRC_0-ONOFF",
        RemoteKey.DIGIT_1 to "NRC_1-ONOFF",
        RemoteKey.DIGIT_2 to "NRC_2-ONOFF",
        RemoteKey.DIGIT_3 to "NRC_3-ONOFF",
        RemoteKey.DIGIT_4 to "NRC_4-ONOFF",
        RemoteKey.DIGIT_5 to "NRC_5-ONOFF",
        RemoteKey.DIGIT_6 to "NRC_6-ONOFF",
        RemoteKey.DIGIT_7 to "NRC_7-ONOFF",
        RemoteKey.DIGIT_8 to "NRC_8-ONOFF",
        RemoteKey.DIGIT_9 to "NRC_9-ONOFF",
        RemoteKey.VOL_UP to "NRC_VOLUP-ONOFF",
        RemoteKey.VOL_DOWN to "NRC_VOLDOWN-ONOFF",
        RemoteKey.MUTE to "NRC_MUTE-ONOFF",
        RemoteKey.CH_UP to "NRC_CH_UP-ONOFF",
        RemoteKey.CH_DOWN to "NRC_CH_DOWN-ONOFF",
        RemoteKey.PLAY to "NRC_PLAY-ONOFF",
        RemoteKey.PAUSE to "NRC_PAUSE-ONOFF",
        RemoteKey.PLAY_PAUSE to "NRC_PLAY-ONOFF",
        RemoteKey.STOP to "NRC_STOP-ONOFF",
        RemoteKey.FF to "NRC_FF-ONOFF",
        RemoteKey.REW to "NRC_REW-ONOFF",
        RemoteKey.RED to "NRC_RED-ONOFF",
        RemoteKey.GREEN to "NRC_GREEN-ONOFF",
        RemoteKey.YELLOW to "NRC_YELLOW-ONOFF",
        RemoteKey.BLUE to "NRC_BLUE-ONOFF",
        RemoteKey.SUBTITLE to "NRC_SUBTITLE-ONOFF",
    )

    private fun baseUrl(): String {
        val p = profile ?: error("Panasonic: профиль не задан")
        return "http://${p.host}:${p.effectivePort()}"
    }

    private suspend fun soap(action: String, innerXml: String): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            val envelope = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
                "<s:Body><u:$action xmlns:u=\"urn:panasonic-com:service:p00NetworkControl:1\">" +
                innerXml +
                "</u:$action></s:Body></s:Envelope>"
            runCatching {
                val req = Request.Builder()
                    .url(baseUrl() + "/nrc/control_0")
                    .header("SOAPACTION", "\"urn:panasonic-com:service:p00NetworkControl:1#$action\"")
                    .header("X-CNTV-TYPE", "1")
                    .post(envelope.toRequestBody("text/xml; charset=utf-8".toMediaType()))
                    .build()
                HttpClients.trustAll.newCall(req).execute().use { resp ->
                    resp.code to (resp.body?.string() ?: "")
                }
            }.getOrDefault(-1 to "")
        }

    private suspend fun sendNrcLocked(code: String): Boolean {
        val (httpCode, _) = soap("X_SendKey", "<X_KeyEvent>$code</X_KeyEvent>")
        val ok = httpCode in 200..299
        AppLog.add("Panasonic: $code → HTTP $httpCode")
        return ok
    }

    override suspend fun open(profile: TvProfile): TvProfile = mutex.withLock {
        this.profile = profile
        if (!isReachable(profile)) {
            throw IllegalStateException("Panasonic: ТВ ${profile.host}:55000 не отвечает. Включите на ТВ «TV Remote» (Сеть → Настройки приложения TV Remote) и проверьте, что ТВ включён.")
        }
        profile
    }

    override suspend fun sendKey(key: RemoteKey): Boolean = mutex.withLock {
        if (key == RemoteKey.POWER_ON) return@withLock powerOnLocked()
        val code = keyMap[key]
        if (code == null) {
            AppLog.add("Panasonic: кнопка ${key.name} не поддерживается")
            return@withLock false
        }
        sendNrcLocked(code)
    }

    private suspend fun powerStatusLocked(): String? {
        val (code, text) = soap("X_GetPowerStatus", "")
        if (code !in 200..299) return null
        return when {
            text.contains("<powerstatus>on", ignoreCase = true) -> "on"
            text.contains("<powerstatus>off", ignoreCase = true) -> "off"
            text.contains("powerstatus", ignoreCase = true) -> "unknown"
            else -> null
        }
    }

    private suspend fun powerOnLocked(): Boolean {
        val p = profile ?: return false
        val before = powerStatusLocked()
        if (before == "on") return true
        if (p.mac.isNotBlank()) WakeOnLan.send(p.mac, p.host)
        kotlinx.coroutines.delay(1_200)
        val after = powerStatusLocked()
        if (after == "on") return true
        // Часть моделей принимает NRC_POWER и из сетевого standby.
        if (after == "off" || after == null) {
            val ok = sendNrcLocked("NRC_POWER-ONOFF")
            if (ok) AppLog.add("Panasonic: команда включения отправлена")
            return ok
        }
        return false
    }

    override suspend fun powerOn(): Boolean = mutex.withLock { powerOnLocked() }

    override suspend fun powerOff(): Boolean = sendKey(RemoteKey.POWER_OFF)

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
