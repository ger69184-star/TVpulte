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
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import javax.net.ssl.SSLSocket

/**
 * Hisense VIDAA / Toshiba VIDAA — локальный MQTT-брокер на самом ТВ (порт 36669).
 *
 * Статический вход hisenseservice / multimqttservice, клиентский id имеет
 * форму `<mac>$normal`, команды — plain-text `KEY_…` в топик sendkey.
 *
 * Ограничение, о котором нужно знать: свежие прошивки VIDAA требуют
 * mTLS с клиентским сертификатом из официального приложения RemoteNOW.
 * Его нельзя встроить в стороннее приложение, поэтому здесь работают
 * старые прошивки со статичным входом (часть ТВ — plain TCP, часть —
 * TLS без клиентского сертификата). Для современных VIDAA используйте
 * ИК-режим или Android TV-режим, если модель на Android TV.
 */
class HisenseRemote : RemoteProtocol {
    override val brand: Brand = Brand.HISENSE

    private var profile: TvProfile? = null
    private var socket: Socket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private val mutex = Mutex()
    private var sourceId: Int = 3 // 3 обычно = HDMI1 на VIDAA

    private val keyMap: Map<RemoteKey, String> = mapOf(
        RemoteKey.POWER to "KEY_POWER",
        RemoteKey.POWER_OFF to "KEY_POWER",
        RemoteKey.POWER_ON to "KEY_POWER",
        RemoteKey.UP to "KEY_UP",
        RemoteKey.DOWN to "KEY_DOWN",
        RemoteKey.LEFT to "KEY_LEFT",
        RemoteKey.RIGHT to "KEY_RIGHT",
        RemoteKey.ENTER to "KEY_OK",
        RemoteKey.BACK to "KEY_RETURNS",
        RemoteKey.HOME to "KEY_HOME",
        RemoteKey.MENU to "KEY_MENU",
        RemoteKey.EXIT to "KEY_EXIT",
        RemoteKey.INFO to "KEY_INFO",
        RemoteKey.GUIDE to "KEY_GUIDE",
        RemoteKey.SETTINGS to "KEY_MENU",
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
        RemoteKey.VOL_UP to "KEY_VOLUMEUP",
        RemoteKey.VOL_DOWN to "KEY_VOLUMEDOWN",
        RemoteKey.MUTE to "KEY_MUTE",
        RemoteKey.CH_UP to "KEY_CHANNELUP",
        RemoteKey.CH_DOWN to "KEY_CHANNELDOWN",
        RemoteKey.PLAY to "KEY_PLAY",
        RemoteKey.PAUSE to "KEY_PAUSE",
        RemoteKey.PLAY_PAUSE to "KEY_PLAY",
        RemoteKey.STOP to "KEY_STOP",
        RemoteKey.FF to "KEY_FF",
        RemoteKey.REW to "KEY_REW",
        RemoteKey.NEXT to "KEY_NEXT",
        RemoteKey.PREV to "KEY_PREV",
    )

    private fun clientId(p: TvProfile): String {
        if (p.clientKey.isBlank()) {
            val raw = UUID.randomUUID().toString().replace("-", "").take(12).uppercase()
            val macShaped = raw.chunked(2).joinToString(":")
            p.clientKey = "$macShaped\$normal"
            AppLog.add("Hisense: сгенерирован client-id $p.clientKey")
        }
        return p.clientKey
    }

    // ---- минимальный MQTT 3.1.1 (CONNECT / PUBLISH QoS 0) ----

    private fun encodeRemainingLength(len: Int): ByteArray {
        val out = mutableListOf<Byte>()
        var v = len
        do {
            var digit = v % 128
            v /= 128
            if (v > 0) digit = digit or 0x80
            out.add(digit.toByte())
        } while (v > 0)
        return out.toByteArray()
    }

    private fun utf8(s: String): ByteArray {
        val bytes = s.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        out.write((bytes.size ushr 8) and 0xFF)
        out.write(bytes.size and 0xFF)
        out.write(bytes)
        return out.toByteArray()
    }

    private fun packet(typeAndFlags: Int, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(typeAndFlags)
        out.write(encodeRemainingLength(body.size))
        out.write(body)
        return out.toByteArray()
    }

    private fun connectPacket(clientIdValue: String): ByteArray {
        val variableHeader = ByteArrayOutputStream()
        variableHeader.write(utf8("MQTT"))
        variableHeader.write(4) // protocol level 3.1.1
        variableHeader.write(0xC2) // username | password | clean session
        variableHeader.write(0)
        variableHeader.write(60) // keep alive, sec
        val payload = ByteArrayOutputStream()
        payload.write(utf8(clientIdValue))
        payload.write(utf8("hisenseservice"))
        payload.write(utf8("multimqttservice"))
        val body = ByteArrayOutputStream()
        body.write(variableHeader.toByteArray())
        body.write(payload.toByteArray())
        return packet(0x10, body.toByteArray())
    }

    private fun publishPacket(topic: String, payload: String): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(utf8(topic))
        body.write(payload.toByteArray(Charsets.UTF_8))
        return packet(0x30, body.toByteArray())
    }

    private fun readConnAck(): Int {
        val first = input?.read() ?: -1
        if (first < 0) throw IllegalStateException("брокер закрыл соединение")
        // remaining length (обычно 2)
        var remaining = 0
        var multiplier = 1
        while (true) {
            val b = input?.read() ?: -1
            if (b < 0) throw IllegalStateException("брокер оборвал CONNACK")
            remaining += (b and 0x7F) * multiplier
            multiplier *= 128
            if ((b and 0x80) == 0) break
        }
        val rest = ByteArray(remaining)
        var read = 0
        while (read < remaining) {
            val inp = input ?: throw IllegalStateException("MQTT input закрыт")
            val r = inp.read(rest, read, remaining - read)
            if (r < 0) throw IllegalStateException("брокер оборвал CONNACK")
            read += r
        }
        if ((first ushr 4) != 2 || remaining < 2) {
            throw IllegalStateException("неожиданный пакет от брокера: ${first ushr 4}")
        }
        return rest[1].toInt() and 0xFF
    }

    private fun openSocket(p: TvProfile, useTls: Boolean): Boolean {
        closeSocketOnly()
        val s: Socket = if (useTls) {
            val factory = HttpClients.trustAllSocketFactoryPublic
            val ssl = factory.createSocket() as SSLSocket
            ssl.connect(InetSocketAddress(p.host.trim(), p.effectivePort()), 8_000)
            ssl.soTimeout = 10_000
            ssl.startHandshake()
            ssl
        } else {
            Socket().apply {
                connect(InetSocketAddress(p.host.trim(), p.effectivePort()), 8_000)
                soTimeout = 10_000
            }
        }
        socket = s
        output = s.getOutputStream()
        input = s.getInputStream()
        output?.write(connectPacket(clientId(p)))
        output?.flush()
        val rc = readConnAck()
        if (rc != 0) {
            AppLog.add("Hisense: брокер отклонил подключение (CONNACK rc=$rc)")
            closeSocketOnly()
            return false
        }
        AppLog.add("Hisense: MQTT подключён (${if (useTls) "TLS" else "plain TCP"})")
        return true
    }

    private fun closeSocketOnly() {
        runCatching { socket?.close() }
        socket = null
        input = null
        output = null
    }

    private fun publishLocked(topic: String, payload: String): Boolean {
        val out = output ?: return false
        return runCatching {
            out.write(publishPacket(topic, payload))
            out.flush()
            true
        }.getOrElse {
            closeSocketOnly()
            AppLog.add("Hisense: публикация не удалась: ${it.message}")
            false
        }
    }

    private fun ensureConnectedLocked(): Boolean {
        if (socket != null) return true
        val p = profile ?: return false
        // Пробуем plain TCP (старые прошивки), затем TLS без клиентского сертификата.
        if (runCatching { openSocket(p, useTls = false) }.getOrDefault(false)) return true
        if (runCatching { openSocket(p, useTls = true) }.getOrDefault(false)) return true
        return false
    }

    override suspend fun open(profile: TvProfile): TvProfile = mutex.withLock {
        this.profile = profile
        clientId(profile)
        val ok = withContext(Dispatchers.IO) { ensureConnectedLocked() }
        if (!ok) {
            throw IllegalStateException("Hisense: MQTT-брокер ${profile.host}:36669 не принял подключение. Современные прошивки VIDAA требуют клиентский сертификат приложения RemoteNOW — для таких ТВ выберите ИК-режим или Android TV (ADB), если модель на Android TV.")
        }
        profile
    }

    private fun sendKeyNameLocked(name: String): Boolean {
        val p = profile ?: return false
        val topic = "/remoteapp/tv/remote_service/${clientId(p)}/actions/sendkey"
        val ok = publishLocked(topic, name)
        if (ok) AppLog.add("Hisense: отправлено $name")
        return ok
    }

    override suspend fun sendKey(key: RemoteKey): Boolean = mutex.withLock {
        if (key == RemoteKey.POWER_ON) return@withLock powerOnLocked()
        if (key == RemoteKey.SOURCE) {
            val p = profile ?: return@withLock false
            val okC = withContext(Dispatchers.IO) { ensureConnectedLocked() }
            if (!okC) return@withLock false
            sourceId = if (sourceId in 3..7) sourceId + 1 else 3
            if (sourceId > 7) sourceId = 3
            val topic = "/remoteapp/tv/ui_service/${clientId(p)}/actions/changesource"
            val ok = publishLocked(topic, "{\"sourceid\":\"$sourceId\"}")
            if (ok) AppLog.add("Hisense: источник переключён (sourceid=$sourceId)")
            return@withLock ok
        }
        val name = keyMap[key]
        if (name == null) {
            AppLog.add("Hisense: кнопка ${key.name} не поддерживается")
            return@withLock false
        }
        val okC = withContext(Dispatchers.IO) { ensureConnectedLocked() }
        if (!okC) return@withLock false
        sendKeyNameLocked(name)
    }

    private suspend fun powerOnLocked(): Boolean {
        val p = profile ?: return false
        if (p.mac.isNotBlank()) WakeOnLan.send(p.mac, p.host)
        kotlinx.coroutines.delay(1_200)
        val connected = withContext(Dispatchers.IO) { ensureConnectedLocked() }
        if (connected) {
            // Брокер ответил => ТВ в fake-sleep и примет KEY_POWER.
            return sendKeyNameLocked("KEY_POWER")
        }
        return p.mac.isNotBlank()
    }

    override suspend fun powerOn(): Boolean = mutex.withLock { powerOnLocked() }

    override suspend fun powerOff(): Boolean = mutex.withLock {
        val connected = withContext(Dispatchers.IO) { ensureConnectedLocked() }
        if (!connected) return@withLock false
        sendKeyNameLocked("KEY_POWER")
    }

    override suspend fun launchApp(app: AppShortcut): Boolean = mutex.withLock {
        val p = profile ?: return@withLock false
        val okC = withContext(Dispatchers.IO) { ensureConnectedLocked() }
        if (!okC) return@withLock false
        // launchapp на VIDAA принимает имя/url приложения — пробуем имя из каталога.
        val topic = "/remoteapp/tv/ui_service/${clientId(p)}/actions/launchapp"
        val ok = publishLocked(topic, app.label)
        if (ok) AppLog.add("Hisense: запуск ${app.label} запрошен")
        ok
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
        closeSocketOnly()
    }
}
