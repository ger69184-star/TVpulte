package com.tvpulte.app.remote

import android.content.Context
import android.hardware.ConsumerIrManager
import com.tvpulte.app.data.AppLog
import com.tvpulte.app.model.AppShortcut
import com.tvpulte.app.model.Brand
import com.tvpulte.app.model.ConnectionState
import com.tvpulte.app.model.NeedPinException
import com.tvpulte.app.model.RemoteKey
import com.tvpulte.app.model.TvProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** Создание нужной реализации протокола под бренд профиля. */
object RemoteFactory {
    fun create(context: Context, profile: TvProfile): RemoteProtocol = when (profile.brand) {
        Brand.SAMSUNG -> SamsungRemote()
        Brand.LG -> LgRemote()
        Brand.SONY -> SonyRemote()
        Brand.PHILIPS -> PhilipsRemote()
        Brand.PANASONIC -> PanasonicRemote()
        Brand.HISENSE -> HisenseRemote()
        Brand.ROKU -> RokuRemote()
        Brand.ANDROID_TV -> AdbRemote()
        Brand.ANDROID_TV2 -> AndroidTvRemote()
        Brand.IR_UNIVERSAL -> IrRemote(context)
    }

    fun hasIrEmitter(context: Context): Boolean {
        val mgr = context.applicationContext
            .getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager
        return mgr?.hasIrEmitter() == true
    }

    /** Бренды, которым для первого подключения нужен PIN с экрана ТВ. */
    fun needsPinPairing(brand: Brand): Boolean =
        brand == Brand.LG || brand == Brand.PHILIPS || brand == Brand.SONY || brand == Brand.ANDROID_TV2
}

/**
 * Сессия работы с одним выбранным телевизором.
 *
 * Держит живой протокол, следит за состоянием соединения и ловит
 * переход «ТВ показывает PIN» ([NeedPinException]), чтобы UI мог
 * открыть диалог ввода кода в нужный момент.
 *
 * Все сетевые вызовы выполняются на IO-диспетчере: часть протоколов
 * (ADB) блокирует поток на сокетах.
 */
class RemoteSession(
    private val context: Context,
    private val onProfileUpdated: (TvProfile) -> Unit,
) {
    private var protocol: RemoteProtocol? = null

    private val _state = MutableStateFlow(ConnectionState.DISCONNECTED)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _status = MutableStateFlow("Не подключено")
    val status: StateFlow<String> = _status.asStateFlow()

    private val _profile = MutableStateFlow<TvProfile?>(null)
    val profile: StateFlow<TvProfile?> = _profile.asStateFlow()

    /** Счётчик событий «телевизор показывает PIN» — по нему UI открывает диалог. */
    private val _pinRequestCounter = MutableStateFlow(0)
    val pinRequestCounter: StateFlow<Int> = _pinRequestCounter.asStateFlow()

    private val _pinError = MutableStateFlow<String?>(null)
    val pinError: StateFlow<String?> = _pinError.asStateFlow()

    fun select(profile: TvProfile) {
        protocol?.close()
        protocol = RemoteFactory.create(context, profile)
        _profile.value = profile
        _state.value = ConnectionState.DISCONNECTED
        _status.value = if (profile.brand == Brand.IR_UNIVERSAL) {
            "ИК-режим: направьте телефон на ТВ"
        } else {
            "Не подключено"
        }
        _pinError.value = null
        AppLog.add("Выбран ТВ: ${profile.name} (${profile.brand.displayName}, ${profile.host})")
    }

    suspend fun connect(): Boolean {
        val p = _profile.value ?: return false
        val proto = protocol ?: return false
        _state.value = if (RemoteFactory.needsPinPairing(p.brand) && !p.isPaired()) {
            ConnectionState.WAITING_FOR_TV
        } else if (p.brand == Brand.SAMSUNG && !p.isPaired()) {
            ConnectionState.WAITING_FOR_TV
        } else {
            ConnectionState.CONNECTING
        }
        _status.value = "Подключение к ${p.name}…"
        return try {
            val updated = withContext(Dispatchers.IO) { proto.open(p) }
            acceptUpdatedProfile(updated)
            _state.value = ConnectionState.CONNECTED
            _status.value = "Подключено к ${p.name}"
            _pinError.value = null
            true
        } catch (e: NeedPinException) {
            _state.value = ConnectionState.WAITING_FOR_TV
            _status.value = e.message ?: "Телевизор показывает PIN — введите код"
            _pinRequestCounter.value += 1
            AppLog.add("Сопряжение: ${e.message}")
            false
        } catch (e: Exception) {
            _state.value = ConnectionState.ERROR
            _status.value = e.message ?: "Ошибка подключения"
            AppLog.add("Ошибка подключения: ${e.message}")
            false
        }
    }

    /** Ввод PIN с экрана ТВ. При неверном коде диалог остаётся открытым. */
    suspend fun pairWithPin(pin: String): Boolean {
        val proto = protocol ?: return false
        _pinError.value = null
        return try {
            val updated = withContext(Dispatchers.IO) { proto.pairWithPin(pin) }
            acceptUpdatedProfile(updated)
            // После успешного сопряжения открываемсессию полностью:
            // у ряда протоколов open() после pair доделывает инициализацию.
            val reopened = withContext(Dispatchers.IO) { runCatching { proto.open(updated) }.getOrDefault(updated) }
            acceptUpdatedProfile(reopened)
            _state.value = ConnectionState.CONNECTED
            _status.value = "ТВ сопряжён и подключён"
            AppLog.add("Сопряжение завершено успешно")
            true
        } catch (e: NeedPinException) {
            _state.value = ConnectionState.WAITING_FOR_TV
            _status.value = e.message ?: "Телевизор показал новый PIN"
            _pinRequestCounter.value += 1
            false
        } catch (e: Exception) {
            _pinError.value = e.message ?: "ТВ отклонил PIN"
            AppLog.add("Сопряжение: ${e.message}")
            false
        }
    }

    private fun acceptUpdatedProfile(updated: TvProfile) {
        _profile.value = updated
        onProfileUpdated(updated)
    }

    private suspend fun ensureConnected(): Boolean {
        if (_state.value == ConnectionState.CONNECTED && protocol != null) return true
        return connect()
    }

    suspend fun sendKey(key: RemoteKey): Boolean {
        val proto = protocol ?: return false
        if (key == RemoteKey.POWER) return togglePower()
        if (key == RemoteKey.POWER_ON) return powerOn()
        if (key == RemoteKey.POWER_OFF) return powerOff()
        if (!ensureConnected()) return false
        return try {
            val ok = withContext(Dispatchers.IO) { proto.sendKey(key) }
            if (!ok) _status.value = "ТВ не принял команду ${key.name} (см. журнал)"
            ok
        } catch (e: NeedPinException) {
            _state.value = ConnectionState.WAITING_FOR_TV
            _pinRequestCounter.value += 1
            false
        } catch (e: Exception) {
            _state.value = ConnectionState.ERROR
            _status.value = e.message ?: "Ошибка отправки команды"
            AppLog.add("Ошибка команды: ${e.message}")
            false
        }
    }

    suspend fun togglePower(): Boolean {
        return if (_state.value == ConnectionState.CONNECTED) powerOff() else powerOn()
    }

    suspend fun powerOn(): Boolean {
        val p = _profile.value ?: return false
        val proto = protocol ?: return false
        _status.value = "Включение ${p.name}…"
        return try {
            // Сначала открываем профиль внутри протокола (токены, сокеты),
            // при недоступности ТВ пробуем фирменное включение по сети.
            val opened = withContext(Dispatchers.IO) {
                runCatching { proto.open(p) }.getOrNull()
            }
            if (opened != null) acceptUpdatedProfile(opened)
            val ok = withContext(Dispatchers.IO) { proto.powerOn() }
            if (ok) {
                _state.value = ConnectionState.CONNECTED
                _status.value = "${p.name} включён"
                true
            } else {
                // Протокол мог всё же открыть канал — фиксируем как connected,
                // если open() выше сработал.
                if (opened != null) {
                    _state.value = ConnectionState.CONNECTED
                    _status.value = "Подключено к ${p.name}"
                    true
                } else {
                    _state.value = ConnectionState.DISCONNECTED
                    _status.value = "Не удалось включить ТВ. Включите Wake-on-LAN / сетевой standby в настройках ТВ."
                    false
                }
            }
        } catch (e: NeedPinException) {
            _state.value = ConnectionState.WAITING_FOR_TV
            _pinRequestCounter.value += 1
            false
        } catch (e: Exception) {
            _state.value = ConnectionState.ERROR
            _status.value = e.message ?: "Не удалось включить ТВ"
            false
        }
    }

    suspend fun powerOff(): Boolean {
        val proto = protocol ?: return false
        if (!ensureConnected()) return false
        return try {
            val ok = withContext(Dispatchers.IO) { proto.powerOff() }
            if (ok) {
                _state.value = ConnectionState.DISCONNECTED
                _status.value = "ТВ выключен"
            }
            ok
        } catch (e: Exception) {
            _state.value = ConnectionState.ERROR
            _status.value = e.message ?: "Не удалось выключить ТВ"
            false
        }
    }

    suspend fun launchApp(app: AppShortcut): Boolean {
        val proto = protocol ?: return false
        if (!ensureConnected()) return false
        return try {
            val ok = withContext(Dispatchers.IO) { proto.launchApp(app) }
            _status.value = if (ok) "Запуск: ${app.label}" else "Не удалось запустить ${app.label} (см. журнал)"
            ok
        } catch (e: Exception) {
            _status.value = e.message ?: "Ошибка запуска приложения"
            false
        }
    }

    suspend fun sendText(text: String): Boolean {
        val proto = protocol ?: return false
        if (!ensureConnected()) return false
        return try {
            val ok = withContext(Dispatchers.IO) { proto.sendText(text) }
            if (!ok) _status.value = "Этот ТВ не принимает текст с телефона"
            ok
        } catch (e: Exception) {
            _status.value = e.message ?: "Ошибка отправки текста"
            false
        }
    }

    suspend fun extraCommand(action: String): Boolean {
        val proto = protocol ?: return false
        if (!ensureConnected()) return false
        return try {
            withContext(Dispatchers.IO) { proto.extraCommand(action) }
        } catch (e: Exception) {
            _status.value = e.message ?: "Команда не выполнена"
            false
        }
    }

    fun disconnect() {
        protocol?.close()
        _state.value = ConnectionState.DISCONNECTED
        _status.value = "Не подключено"
    }

    fun close() {
        protocol?.close()
        protocol = null
    }
}
