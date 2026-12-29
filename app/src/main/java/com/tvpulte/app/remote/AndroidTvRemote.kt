package com.tvpulte.app.remote

import com.tvpulte.app.data.AppLog
import com.tvpulte.app.model.AppShortcut
import com.tvpulte.app.model.Brand
import com.tvpulte.app.model.NeedPinException
import com.tvpulte.app.model.RemoteKey
import com.tvpulte.app.model.TvProfile
import kotlinx.coroutines.delay
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import javax.net.ssl.SSLSocket

/**
 * Нативный протокол Android TV Remote v2 — тот, что использует официальное
 * приложение Android TV Remote / Google TV на телефоне.
 *
 * Именно этот протокол слушают все Android TV и Google TV, включая DEXP:
 * - обнаружение: mDNS `_androidtvremote2._tcp`;
 * - создание пары: TLS на порт 6467, протокол Polo (protobuf с varint-фреймингом);
 * - управление: TLS на порт 6466, RemoteMessage (protobuf с varint-фреймингом).
 *
 * Сопряжение проходит один раз: клиент генерирует RSA-2048 пару и собственный
 * самоподписанный сертификат; ТВ показывает 6-символьный hex-код; секрет —
 * SHA-256(модуль клиента ‖ экспонента клиента ‖ модуль ТВ ‖ экспонента ТВ ‖ код[2:]).
 * После сопряжения сертификат ТВ запинивается в профиль ([TvProfile.token]),
 * клиентский ключ/сертификат хранятся рядом ([TvProfile.atvPrivateKey],
 * [TvProfile.atvCert]). Отладка ADB для этого пути не нужна.
 */
class AndroidTvRemote : RemoteProtocol {

    override val brand: Brand = Brand.ANDROID_TV2

    @Volatile
    private var profile: TvProfile? = null

    @Volatile
    private var connected = false

    /** ТВ прислал remote_start — он включён и готов принимать ключи. */
    @Volatile
    private var tvStarted = false

    @Volatile
    private var configured = false

    /** Фичи, согласованные с ТВ при configure (пересечение наших и его). */
    @Volatile
    private var activeFeatures: Long = FEATURES_ALL

    private var controlSocket: SSLSocket? = null
    private var controlOut: OutputStream? = null
    private var readerThread: Thread? = null

    // Pairing-состояние: сокет держим открытым между open() (показывает код)
    // и pairWithPin(): ТВ ждёт секрет именно на этом соединении (шаг 4 рукопожатия).
    private var pairingSocket: SSLSocket? = null
    private var pairingServerDer: ByteArray? = null
    private var pairingServerModulus: ByteArray? = null
    private var pairingServerExponent: ByteArray? = null

    private var identity: AtvCert.Identity? = null

    // Счётчики IME-поля на ТВ — нужны для вставки текста sendText.
    @Volatile private var imeCounter = 0L
    @Volatile private var imeFieldCounter = 0L

    private val writeLock = Any()
    private val connectLock = Any()

    // ------------------------------------------------------------------ open

    override suspend fun open(profile: TvProfile): TvProfile {
        this.profile = profile
        val updated = ensureIdentity(profile)
        this.profile = updated

        if (connected && controlSocket != null && controlSocket?.isClosed == false) {
            return updated // уже подключены (RemoteSession зовёт open повторно после pairWithPin)
        }

        if (!updated.isPaired()) {
            startPairing(updated)
            throw NeedPinException(
                "Телевизор показывает код сопряжения из 6 символов (например, A3F9C2) — введите его в приложении"
            )
        }

        try {
            connectControl(updated)
        } catch (e: javax.net.ssl.SSLException) {
            // ТВ не принял нашу пару (сбросили сопряжённые устройства, сертификат изменился).
            // Сбрасываем запин только серверного сертификата и предлагаем сопряжение заново.
            AppLog.add("Android TV Remote: ТВ отклонил сертификат, предлагаем сопряжение заново: ${e.message}")
            val fresh = updated.copy(token = "")
            this.profile = fresh
            startPairing(fresh)
            throw NeedPinException("Телевизор больше не знает это приложение — введите новый код сопряжения с экрана ТВ")
        }
        return this.profile ?: updated
    }

    override suspend fun pairWithPin(pin: String): TvProfile {
        val base = profile ?: throw IOException("Android TV Remote: профиль не выбран")
        val code = pin.trim().uppercase()
        if (code.length != 6 || code.any { it !in '0'..'9' && it !in 'A'..'F' }) {
            throw IOException("Код Android TV состоит из 6 шестнадцатеричных символов, например A3F9C2")
        }
        val id = identity ?: ensureIdentity(base).let { identity!! }

        // Если pairing-соединение умерло (ТВ выключен, таймаут), повторяем рукопожатие:
        // ТВ покажет актуальный код, и введённый пользователем должен ему соответствовать.
        if (pairingSocket == null || pairingSocket?.isClosed == true) {
            startPairing(base)
        }
        val socket = pairingSocket ?: throw IOException("Android TV Remote: нет соединения сопряжения")
        val serverMod = pairingServerModulus ?: throw IOException("Android TV Remote: нет данных ТВ для секрета")
        val serverExp = pairingServerExponent ?: throw IOException("Android TV Remote: нет данных ТВ для секрета")
        val serverDer = pairingServerDer ?: throw IOException("Android TV Remote: нет сертификата ТВ")

        val codeSuffix = hexToBytes(code.substring(2))
        val digest = MessageDigest.getInstance("SHA-256").apply {
            update(AtvCert.intToBytes(id.modulus()))
            update(AtvCert.intToBytes(id.exponent()))
            update(serverMod)
            update(serverExp)
            update(codeSuffix)
        }.digest()

        val expectedFirst = code.substring(0, 2).toInt(16)
        if ((digest[0].toInt() and 0xFF) != expectedFirst) {
            AppLog.add("Android TV Remote: код не подошёл к этому ТВ (проверка хэша не пройдена)")
            throw IOException("Неверный код: этот код не для вашего телевизора, или код на экране уже сменился")
        }

        val out = socket.getOutputStream()
        writeFrame(out, outerMessage(secretField = digest), pairing = true)

        socket.soTimeout = 10_000
        val ack = Proto.readFrame(socket.getInputStream())
            ?: throw IOException("Android TV Remote: ТВ закрыл соединение при подтверждении секрета")
        val fields = Proto.parse(ack)
        val status = Proto.varintValue(fields, 2, -1L)
        if (status != 200L) {
            if (status == 402L) {
                AppLog.add("Android TV Remote: ТВ отклонил код сопряжения (402)")
                throw IOException("Телевизор отклонил код. Прочитайте код с экрана ТВ ещё раз и введите полностью")
            }
            throw IOException("Android TV Remote: ошибка сопряжения, статус ТВ: $status")
        }

        // Успех: пиним сертификат ТВ и закрываем pairing-канал.
        val paired = (profile ?: base).copy(token = AtvCert.encodeBase64(serverDer))
        this.profile = paired
        closePairing()
        AppLog.add("Android TV Remote: сопряжение с ТВ выполнено, канал управления открывается")
        connectControl(paired)
        return this.profile ?: paired
    }

    // ------------------------------------------------------------ pairing (6467)

    /**
     * Проход рукопожатия Polo до шага «ТВ показывает код»:
     * pairing_request → request_ack → options → configuration → configuration_ack.
     * Сокет остаётся открытым в [pairingSocket]: секрет придёт в [pairWithPin].
     */
    private fun startPairing(profile: TvProfile) {
        closePairing()
        val id = identity ?: run {
            ensureIdentity(profile)
            identity!!
        }
        val port = PAIRING_PORT
        val ctx = AtvCert.sslContext(id, pinnedServerDer = null)
        val socket = ctx.socketFactory.createSocket() as SSLSocket
        socket.connect(InetSocketAddress(profile.host, port), 8_000)
        socket.soTimeout = 10_000
        socket.startHandshake()

        val peer = socket.session.peerCertificates.firstOrNull() as? X509Certificate
            ?: throw IOException("Android TV Remote: ТВ не предъявил сертификат при сопряжении")
        pairingServerDer = peer.encoded
        val pub = peer.publicKey as? RSAPublicKey
            ?: throw IOException("Android TV Remote: у ТВ не RSA публичный ключ")
        pairingServerModulus = AtvCert.intToBytes(pub.modulus)
        pairingServerExponent = AtvCert.intToBytes(pub.publicExponent)

        val input: InputStream = socket.getInputStream()
        val output: OutputStream = socket.getOutputStream()

        // 1) pairing_request: service_name + client_name (покажется на экране ТВ).
        val request = Proto.message(
            Proto.stringField(1, "atvremote"),     // service_name
            Proto.stringField(2, "TVPulte")        // client_name
        )
        writeFrame(output, outerMessage(requestField = 10, requestPayload = request), pairing = true)

        // 2) Ждём pairing_request_ack (поле 11).
        val ack1 = readPoloStep(input, "подтверждение запроса сопряжения")
        if (!Proto.has(ack1, 11)) throw IOException("Android TV Remote: неожиданный ответ ТВ на запрос сопряжения")

        // 3) options: hex-кодировка из 6 символов, роль INPUT.
        val encoding = Proto.message(
            Proto.varintField(1, ENCODING_HEXADECIMAL),
            Proto.varintField(2, 6L)
        )
        val options = Proto.message(
            Proto.messageField(1, encoding),       // repeated input_encodings
            Proto.varintField(3, ROLE_INPUT)       // preferred_role
        )
        writeFrame(output, outerMessage(requestField = 20, requestPayload = options), pairing = true)

        // 4) Ждём options от ТВ (поле 20).
        val serverOptions = readPoloStep(input, "варианты сопряжения ТВ")
        if (!Proto.has(serverOptions, 20)) throw IOException("Android TV Remote: ТВ не прислал варианты сопряжения")

        // 5) configuration: выбираем hex/6 + роль INPUT.
        val configuration = Proto.message(
            Proto.messageField(1, encoding),       // encoding
            Proto.varintField(2, ROLE_INPUT)       // client_role
        )
        writeFrame(output, outerMessage(requestField = 30, requestPayload = configuration), pairing = true)

        // 6) Ждём configuration_ack (поле 31) — после этого ТВ показывает код.
        val ack2 = readPoloStep(input, "подтверждение конфигурации")
        if (!Proto.has(ack2, 31)) throw IOException("Android TV Remote: ТВ не подтвердил конфигурацию сопряжения")

        // Дальше ждём только пользователя: секрет придёт из pairWithPin на этом же сокете.
        socket.soTimeout = 0
        pairingSocket = socket
        AppLog.add("Android TV Remote: ТВ показывает код сопряжения (6467), ждём ввода")
    }

    private fun readPoloStep(input: InputStream, stepName: String): List<Proto.Field> {
        val frame = try {
            Proto.readFrame(input)
        } catch (e: java.net.SocketTimeoutException) {
            throw IOException("Android TV Remote: ТВ не ответил (${stepName})")
        } ?: throw IOException("Android TV Remote: соединение закрыто на шаге «${stepName}»")
        val fields = Proto.parse(frame)
        val status = Proto.varintValue(fields, 2, -1L)
        if (status != 200L) {
            throw IOException("Android TV Remote: ТВ вернул ошибку на шаге «${stepName}»: статус $status")
        }
        return fields
    }

    /** OuterMessage: protocol_version=1 → 2, status=2 → 200, + одно поле запроса/ответа. */
    private fun outerMessage(
        requestField: Int = 0,
        requestPayload: ByteArray? = null,
        secretField: ByteArray? = null,
    ): ByteArray {
        val parts = mutableListOf(
            Proto.varintField(1, 2L),
            Proto.varintField(2, 200L)
        )
        if (requestPayload != null) parts.add(Proto.messageField(requestField, requestPayload))
        if (secretField != null) {
            // pairing_secret = поле 40 { secret = поле 1 }
            parts.add(Proto.messageField(40, Proto.bytesField(1, secretField)))
        }
        return Proto.message(*parts.toTypedArray())
    }

    // ------------------------------------------------------------ control (6466)

    private fun connectControl(profile: TvProfile) {
        synchronized(connectLock) {
            if (connected && controlSocket?.isClosed == false) return
            val id = identity ?: run {
                ensureIdentity(profile)
                identity!!
            }
            val pinned = profile.token.takeIf { it.isNotBlank() }
                ?.let { runCatching { AtvCert.decodeBase64(it) }.getOrNull() }
                ?: throw IOException("Android TV Remote: нет запиненного сертификата ТВ — нужно сопряжение")

            closeControl()
            tvStarted = false
            configured = false

            val ctx = AtvCert.sslContext(id, pinnedServerDer = pinned)
            val socket = ctx.socketFactory.createSocket() as SSLSocket
            socket.connect(InetSocketAddress(profile.host, effectiveControlPort(profile)), 8_000)
            socket.soTimeout = 0
            socket.startHandshake()
            controlSocket = socket
            controlOut = socket.getOutputStream()
            connected = true

            val input = socket.getInputStream()
            readerThread = Thread({ readerLoop(input, socket) }, "atv-remote-reader").apply {
                isDaemon = true
                start()
            }

            // Даём ТВ немного времени на remote_configure → наши ответы → remote_start.
            val deadline = System.currentTimeMillis() + 5_000
            while (!tvStarted && System.currentTimeMillis() < deadline && connected) {
                Thread.sleep(100)
            }
            AppLog.add(
                "Android TV Remote: канал управления открыт (ТВ готов: $tvStarted, configure: $configured)"
            )
        }
    }

    private fun readerLoop(input: InputStream, ownSocket: SSLSocket) {
        try {
            while (true) {
                val frame = Proto.readFrame(input) ?: break
                handleRemoteMessage(frame)
            }
        } catch (e: Exception) {
            if (connected && controlSocket === ownSocket) {
                AppLog.add("Android TV Remote: канал управления закрыт: ${e.message}")
            }
        } finally {
            // Чистим состояние только если этот поток читал текущий сокет:
            // при переподключении старый reader не должен затереть новое соединение.
            if (controlSocket === ownSocket) {
                connected = false
                synchronized(writeLock) {
                    runCatching { controlSocket?.close() }
                    controlSocket = null
                    controlOut = null
                }
            }
        }
    }

    private fun handleRemoteMessage(frame: ByteArray) {
        val fields = runCatching { Proto.parse(frame) }.getOrNull() ?: return

        // remote_configure (1): ТВ сообщает свои фичи, отвечаем своими (пересечение).
        Proto.bytesValue(fields, 1)?.let { cfgBytes ->
            val cfg = Proto.parse(cfgBytes)
            val serverFeatures = Proto.varintValue(cfg, 1, FEATURES_ALL)
            activeFeatures = if (serverFeatures == 0L) FEATURES_ALL else (FEATURES_ALL and serverFeatures)
            val deviceInfo = Proto.message(
                Proto.varintField(3, 1L),                 // unknown1
                Proto.stringField(4, "1"),                // unknown2
                Proto.stringField(5, "tvpulte"),          // package_name
                Proto.stringField(6, "1.0.0")             // app_version
            )
            val configure = Proto.message(
                Proto.varintField(1, activeFeatures),     // code1 = согласованные фичи
                Proto.messageField(2, deviceInfo)
            )
            sendRemote(Proto.messageField(1, configure))
            configured = true
            return
        }

        // remote_set_active (2): подтверждаем активные фичи.
        if (Proto.has(fields, 2)) {
            sendRemote(Proto.messageField(2, Proto.varintField(1, activeFeatures)))
            return
        }

        // remote_start (40): ТВ включён.
        Proto.bytesValue(fields, 40)?.let { startBytes ->
            val startedFields = Proto.parse(startBytes)
            tvStarted = Proto.varintValue(startedFields, 1, 0L) != 0L
            return
        }

        // remote_ping_request (8): обязательный pong, иначе ТВ рвёт соединение.
        Proto.bytesValue(fields, 8)?.let { pingBytes ->
            val ping = Proto.parse(pingBytes)
            val value = Proto.varintValue(ping, 1, 0L)
            sendRemote(Proto.messageField(9, Proto.varintField(1, value))) // remote_ping_response
            return
        }

        // remote_ime_key_inject (20): запоминаем счётчики поля ввода для sendText.
        Proto.bytesValue(fields, 20)?.let { injectBytes ->
            val inject = Proto.parse(injectBytes)
            Proto.bytesValue(inject, 1)?.let { appInfo ->
                imeCounter = Proto.varintValue(Proto.parse(appInfo), 1, imeCounter)
            }
            Proto.bytesValue(inject, 2)?.let { textStatus ->
                imeFieldCounter = Proto.varintValue(Proto.parse(textStatus), 1, imeFieldCounter)
            }
            return
        }

        // remote_ime_show_request (22): фокус в текстовом поле.
        Proto.bytesValue(fields, 22)?.let { showBytes ->
            val show = Proto.parse(showBytes)
            Proto.bytesValue(show, 2)?.let { textStatus ->
                imeFieldCounter = Proto.varintValue(Proto.parse(textStatus), 1, imeFieldCounter)
            }
            return
        }

        // remote_ime_batch_edit (21) от ТВ: запасной источник счётчиков.
        Proto.bytesValue(fields, 21)?.let { editBytes ->
            val edit = Proto.parse(editBytes)
            if (imeCounter == 0L) imeCounter = Proto.varintValue(edit, 1, 0L)
            if (imeFieldCounter == 0L) imeFieldCounter = Proto.varintValue(edit, 2, 0L)
            return
        }

        // remote_set_volume_level (50): уровень из ТВ — только для журнала.
        Proto.bytesValue(fields, 50)?.let { volBytes ->
            val vol = Proto.parse(volBytes)
            val level = Proto.varintValue(vol, 7, -1L)
            val max = Proto.varintValue(vol, 6, -1L)
            val muted = Proto.varintValue(vol, 8, 0L) != 0L
            if (level >= 0) AppLog.add("Android TV Remote: громкость ТВ $level/$max, mute=$muted")
            return
        }
    }

    private fun sendRemote(payload: ByteArray): Boolean {
        val out = controlOut ?: return false
        return synchronized(writeLock) {
            runCatching {
                out.write(Proto.frame(payload))
                out.flush()
                true
            }.getOrDefault(false)
        }
    }

    private fun writeFrame(out: OutputStream, payload: ByteArray, pairing: Boolean) {
        out.write(Proto.frame(payload))
        out.flush()
    }

    // ------------------------------------------------------------------ keys

    override suspend fun sendKey(key: RemoteKey): Boolean {
        val profile = this.profile ?: return false
        if (!connected) {
            runCatching { connectControl(profile) }.onFailure {
                AppLog.add("Android TV Remote: нет соединения для кнопки ${key.name}: ${it.message}")
                return false
            }
        }
        val code = KEY_CODES[key] ?: run {
            AppLog.add("Android TV Remote: кнопка ${key.name} не имеет аналога в Android TV")
            return false
        }
        if (sendKeyInject(code)) return true
        // Одно тихое переподключение на случай, если канал умер, пока мы не смотрели.
        AppLog.add("Android TV Remote: повторное подключение перед кнопкой ${key.name}")
        connected = false
        runCatching { connectControl(profile) }.onFailure { return false }
        return sendKeyInject(code)
    }

    private fun sendKeyInject(androidKeyCode: Int, direction: Long = DIRECTION_SHORT): Boolean {
        val inject = Proto.message(
            Proto.varintField(1, androidKeyCode.toLong()), // key_code
            Proto.varintField(2, direction)                // direction
        )
        return sendRemote(Proto.messageField(10, inject))  // remote_key_inject
    }

    override suspend fun powerOn(): Boolean {
        val p = profile ?: return false
        if (p.mac.isNotBlank()) {
            WakeOnLan.send(p.mac, p.host)
            delay(400)
        }
        // ТВ может просыпаться несколько секунд — пробуем подключиться с паузами.
        var lastError: Exception? = null
        repeat(4) { attempt ->
            try {
                connectControl(p)
                if (connected) {
                    if (!tvStarted) {
                        // Канал открыт, но remote_start не пришёл: ТВ ещё спит — будим кнопкой питания.
                        sendKeyInject(KEYCODE_POWER)
                    }
                    AppLog.add("Android TV Remote: включение выполнено")
                    return true
                }
            } catch (e: Exception) {
                lastError = e
            }
            delay(1_500)
        }
        AppLog.add("Android TV Remote: не удалось включиться по сети (${lastError?.message}). Нужен Wake-on-LAN в настройках ТВ")
        return false
    }

    override suspend fun powerOff(): Boolean {
        if (!connected) return false
        val ok = sendKeyInject(KEYCODE_POWER)
        if (ok) AppLog.add("Android TV Remote: питание выключено")
        return ok
    }

    override suspend fun launchApp(app: AppShortcut): Boolean {
        val pkg = app.androidPackage.ifBlank { app.idFor(Brand.ANDROID_TV2) }
        if (pkg.isBlank()) {
            AppLog.add("Android TV Remote: для «${app.label}» нет пакета Android-приложения")
            return false
        }
        if (!connected) {
            val p = profile ?: return false
            runCatching { connectControl(p) }.onFailure { return false }
        }
        val link = "market://launch?id=$pkg"
        val payload = Proto.messageField(90, Proto.stringField(1, link)) // remote_app_link_launch_request
        val ok = sendRemote(payload)
        if (ok) AppLog.add("Android TV Remote: запуск ${app.label} ($pkg)")
        return ok
    }

    override suspend fun sendText(text: String): Boolean {
        if (text.isEmpty()) return false
        if (!connected) {
            val p = profile ?: return false
            runCatching { connectControl(p) }.onFailure { return false }
        }
        val length = text.length.toLong()
        // RemoteImeBatchEdit { ime_counter=1, field_counter=2, edit_info=3: [{1=1, 2:{1=start,2=end,3=value}}] }
        val textStatus = Proto.message(
            Proto.varintField(1, length),
            Proto.varintField(2, length),
            Proto.stringField(3, text)
        )
        val editInfo = Proto.message(
            Proto.varintField(1, 1L),                       // insert = 1
            Proto.messageField(2, textStatus)               // text_field_status
        )
        val batchEdit = Proto.message(
            Proto.varintField(1, imeCounter),
            Proto.varintField(2, imeFieldCounter),
            Proto.messageField(3, editInfo)                 // repeated edit_info
        )
        val ok = sendRemote(Proto.messageField(21, batchEdit)) // remote_ime_batch_edit
        if (ok) AppLog.add("Android TV Remote: текст отправлен в поле на ТВ (${text.length} симв.)")
        return ok
    }

    override suspend fun isReachable(profile: TvProfile): Boolean =
        runCatching {
            Socket().use { s ->
                s.connect(InetSocketAddress(profile.host, effectiveControlPort(profile)), 900)
                true
            }
        }.getOrDefault(false)

    override fun close() {
        closePairing()
        closeControl()
        synchronized(writeLock) {
            readerThread = null
        }
    }

    // ------------------------------------------------------------------ util

    private fun ensureIdentity(profile: TvProfile): TvProfile {
        val existing = AtvCert.fromStored(profile.atvPrivateKey, profile.atvCert)
        if (existing != null) {
            identity = existing
            return profile
        }
        val generated = AtvCert.generate("tvpulte")
        identity = generated
        val updated = profile.copy(
            atvPrivateKey = AtvCert.encodeBase64(generated.privateKey.encoded),
            atvCert = AtvCert.encodeBase64(generated.certificateDer())
        )
        this.profile = updated
        AppLog.add("Android TV Remote: сгенерирована клиентская пара для сопряжения")
        return updated
    }

    private fun effectiveControlPort(profile: TvProfile): Int =
        if (profile.port > 0) profile.port else Brand.ANDROID_TV2.defaultPort

    private fun closePairing() {
        runCatching { pairingSocket?.close() }
        pairingSocket = null
        pairingServerDer = null
        pairingServerModulus = null
        pairingServerExponent = null
    }

    private fun closeControl() {
        runCatching { controlSocket?.close() }
        controlSocket = null
        controlOut = null
        connected = false
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i ->
            ((hex[i * 2].kodeDigit() shl 4) or hex[i * 2 + 1].kodeDigit()).toByte()
        }

    private fun Char.kodeDigit(): Int = when (this) {
        in '0'..'9' -> this - '0'
        in 'A'..'F' -> this - 'A' + 10
        in 'a'..'f' -> this - 'a' + 10
        else -> 0
    }

    companion object {
        const val PAIRING_PORT = 6467
        const val CONTROL_PORT = 6466

        private const val ENCODING_HEXADECIMAL = 3L
        private const val ROLE_INPUT = 1L

        private const val DIRECTION_SHORT = 3L

        const val KEYCODE_POWER = 26
        const val KEYCODE_WAKEUP = 224

        // Feature биты tronikos RemoteProtocol: PING=1, KEY=2, IME=4, POWER=32, VOLUME=64, APP_LINK=512.
        private const val FEATURES_ALL: Long = (1L or 2L or 4L or 32L or 64L or 512L)

        /** RemoteKey → Android keycode (нумерация RemoteKeyCode из remotemessage.proto). */
        private val KEY_CODES: Map<RemoteKey, Int> = mapOf(
            RemoteKey.POWER to 26,                 // KEYCODE_POWER
            RemoteKey.POWER_ON to 224,             // KEYCODE_WAKEUP
            RemoteKey.POWER_OFF to 26,             // KEYCODE_POWER
            RemoteKey.UP to 19,                    // DPAD_UP
            RemoteKey.DOWN to 20,
            RemoteKey.LEFT to 21,
            RemoteKey.RIGHT to 22,
            RemoteKey.ENTER to 23,                 // DPAD_CENTER
            RemoteKey.BACK to 4,                   // KEYCODE_BACK
            RemoteKey.HOME to 3,
            RemoteKey.MENU to 82,
            RemoteKey.GUIDE to 172,                // KEYCODE_GUIDE
            RemoteKey.EXIT to 4,                   // на Android TV «выход» = BACK
            RemoteKey.INFO to 165,
            RemoteKey.SETTINGS to 176,
            RemoteKey.SOURCE to 178,               // KEYCODE_TV_INPUT
            RemoteKey.SEARCH to 84,
            RemoteKey.DIGIT_0 to 7,
            RemoteKey.DIGIT_1 to 8,
            RemoteKey.DIGIT_2 to 9,
            RemoteKey.DIGIT_3 to 10,
            RemoteKey.DIGIT_4 to 11,
            RemoteKey.DIGIT_5 to 12,
            RemoteKey.DIGIT_6 to 13,
            RemoteKey.DIGIT_7 to 14,
            RemoteKey.DIGIT_8 to 15,
            RemoteKey.DIGIT_9 to 16,
            RemoteKey.DASH to 69,                  // KEYCODE_MINUS
            RemoteKey.VOL_UP to 24,
            RemoteKey.VOL_DOWN to 25,
            RemoteKey.MUTE to 164,                 // KEYCODE_VOLUME_MUTE (не 91!)
            RemoteKey.CH_UP to 166,
            RemoteKey.CH_DOWN to 167,
            RemoteKey.PLAY to 126,                 // MEDIA_PLAY
            RemoteKey.PAUSE to 127,                // MEDIA_PAUSE
            RemoteKey.PLAY_PAUSE to 85,
            RemoteKey.STOP to 86,
            RemoteKey.FF to 90,                    // MEDIA_FAST_FORWARD
            RemoteKey.REW to 89,                   // MEDIA_REWIND
            RemoteKey.NEXT to 87,                  // MEDIA_NEXT
            RemoteKey.PREV to 88,                  // MEDIA_PREVIOUS
            RemoteKey.RED to 183,                  // PROG_RED
            RemoteKey.GREEN to 184,
            RemoteKey.YELLOW to 185,
            RemoteKey.BLUE to 186,
            RemoteKey.SLEEP to 223,                // KEYCODE_SLEEP
            RemoteKey.SUBTITLE to 175,             // KEYCODE_CAPTIONS
            RemoteKey.TEXT to 233,                 // KEYCODE_TV_TELETEXT
            RemoteKey.AUDIO_TRACK to 222,          // KEYCODE_MEDIA_AUDIO_TRACK
            RemoteKey.P_SIZE to 255,               // KEYCODE_TV_ZOOM_MODE
            RemoteKey.FAVORITE to 174,             // KEYCODE_BOOKMARK
            RemoteKey.FAV_UP to 166,               // на Android TV избранное листается каналами
            RemoteKey.FAV_DOWN to 167,
            RemoteKey.LAST_CHANNEL to 229,
            RemoteKey.A_B to 273,                  // MEDIA_SKIP_BACKWARD (ближайший аналог повтора фрагмента)
            RemoteKey.GOTO to 272,                 // MEDIA_SKIP_FORWARD
        )
    }
}
