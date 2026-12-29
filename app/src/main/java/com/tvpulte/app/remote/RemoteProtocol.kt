package com.tvpulte.app.remote

import com.tvpulte.app.model.AppShortcut
import com.tvpulte.app.model.Brand
import com.tvpulte.app.model.RemoteKey
import com.tvpulte.app.model.TvProfile

/**
 * Единый интерфейс локального пульта для всех брендов.
 *
 * Реализация держит внутри текущий [TvProfile] после [open]:
 * токены сопряжения могут обновляться прямо во время соединения
 * (классический пример — свежий token у Samsung), поэтому [open]
 * и [pairWithPin] возвращают обновлённый профиль, который вызывающий
 * код обязан сохранить.
 */
interface RemoteProtocol {
    val brand: Brand

    /** Открыть соединение (при необходимости — запустить сопряжение без PIN). */
    suspend fun open(profile: TvProfile): TvProfile

    /** Завершить сопряжение PIN-кодом, показанным на экране ТВ. */
    suspend fun pairWithPin(pin: String): TvProfile =
        throw UnsupportedOperationException("Этот телевизор не использует PIN-сопряжение")

    /** Отправить одну кнопку. true — ТВ принял команду. */
    suspend fun sendKey(key: RemoteKey): Boolean

    /** Включить ТВ (WoL / сетевой PowerOn / ИК-код — что умеет протокол). */
    suspend fun powerOn(): Boolean

    /** Выключить ТВ. */
    suspend fun powerOff(): Boolean

    /** Запустить приложение по каталогу. */
    suspend fun launchApp(app: AppShortcut): Boolean = false

    /** Напечатать текст в активное поле на ТВ (если протокол умеет). */
    suspend fun sendText(text: String): Boolean = false

    /** Фирменные доп. команды бренда: philips_ambilight, philips_ambilight_style, sony_picture_off… */
    suspend fun extraCommand(action: String): Boolean = false

    /** Быстрая проверка доступности ТВ по сети (без сопряжения). */
    suspend fun isReachable(profile: TvProfile): Boolean

    fun close()
}
