package com.tvpulte.app.model

import org.json.JSONObject
import java.util.UUID

/**
 * Бренды и платформы телевизоров, которые умеет приложение.
 *
 * Честная картина мира: единого протокола «для всех ТВ» не существует.
 * У каждого вендора свой локальный API, поэтому пульт внутри выбирает
 * нужный протокол под бренд, а для телевизоров без сетевого API
 * (или телефонов с ИК-излучателем) есть универсальный ИК-режим.
 */
enum class Brand(
    val displayName: String,
    val hint: String,
    val defaultPort: Int,
    /** Подсказка, что включить на самом телевизоре. */
    val tvSetupHint: String,
) {
    SAMSUNG(
        displayName = "Samsung Smart TV",
        hint = "Tizen 2016–2026, WebSocket 8001/8002",
        defaultPort = 8002,
        tvSetupHint = "На ТВ: Настройки → Сеть → Настройки IP-управления — включите удалённое управление и «Включение по сети» (Power On with Mobile), если нужно включать из приложения. При первом подключении на экране ТВ появится запрос «Разрешить подключение?» — нажмите «Разрешить». Телефон и ТВ должны быть в одной сети."
    ),
    LG(
        displayName = "LG webOS",
        hint = "webOS 2016+, SSAP WebSocket 3000/3001",
        defaultPort = 3001,
        tvSetupHint = "На ТВ: Настройки → Общие → Сеть — включите «LG Connect Apps» и «Мобильная ТВ включительно» (Mobile TV On), если нужно включать ТВ из приложения. При первом подключении ТВ покажет PIN-код — введите его в приложении."
    ),
    SONY(
        displayName = "Sony Bravia",
        hint = "IP Control: REST + SOAP IRCC, порт 80",
        defaultPort = 80,
        tvSetupHint = "На ТВ: Настройки → Сеть → Домашняя сеть → IP Control — задайте Pre-Shared Key (например 1234) и укажите его в карточке ТВ, либо выберите тип аутентификации Normal и используйте PIN при сопряжении. Также включите «Remote Start / Удаленное включение», если нужно включать ТВ по сети."
    ),
    PHILIPS(
        displayName = "Philips (JointSpace)",
        hint = "Android TV / Saphi / Titan OS, порты 1925/1926",
        defaultPort = 1926,
        tvSetupHint = "На ТВ включите сетевое управление (в новых моделях JointSpace может быть выключен по умолчанию — тогда используйте режим Android TV по ADB). При первом подключении Android-модель покажет PIN из 4 цифр — введите его в приложении. Saphi-модели обычно работают без PIN."
    ),
    PANASONIC(
        displayName = "Panasonic VIERA",
        hint = "VIERA Link по сети, SOAP порт 55000",
        defaultPort = 55000,
        tvSetupHint = "На ТВ: Сеть → Настройки подключения к сети → Настройки приложения TV Remote — включите TV Remote и Wake on LAN (если нужно включение по сети)."
    ),
    HISENSE(
        displayName = "Hisense VIDAA",
        hint = "Локальный MQTT 36669 (экспериментально)",
        defaultPort = 36669,
        tvSetupHint = "Экспериментальная поддержка старых прошивок VIDAA по локальному MQTT. Современные прошивки VIDAA требуют клиентский сертификат из официального приложения Hisense RemoteNOW, который нельзя легально встроить в стороннее приложение: для таких ТВ используйте ИК-режим или режим Android TV (если модель на Android TV). Включение по сети: Настройки → Сеть → Wake on LAN."
    ),
    ROKU(
        displayName = "Roku / TCL Roku TV",
        hint = "Roku ECP, HTTP порт 8060",
        defaultPort = 8060,
        tvSetupHint = "На ТВ: Настройки → Система → Расширенные настройки системы → Управление с мобильных приложений — «Включено» (нужно новым версиям Roku OS 14.1+ для команд кнопок). Включение ТВ по сети поддерживает не каждая модель."
    ),
    ANDROID_TV(
        displayName = "Android TV / Google TV / Fire TV",
        hint = "ADB по Wi-Fi, порт 5555 (Xiaomi, TCL, Sony, Philips, Nvidia Shield…)",
        defaultPort = 5555,
        tvSetupHint = "На ТВ включите отладку по сети: Настройки → Система (или О устройстве) → Для разработчиков → «Отладка по сети / ADB over network» (на Fire TV — «ADB отладка» и «Приложения из неизвестных источников»). При первом подключении на экране ТВ появится запрос на отладку с этого телефона — разрешите. На Google TV с «Беспроводной отладкой» Android 12+ порт каждый раз новый — приложение работает с классическим портом 5555."
    ),
    ANDROID_TV2(
        displayName = "Android TV Remote (DEXP и др.)",
        hint = "Нативный протокол Android TV Remote v2, порт 6466 (DEXP, Android TV / Google TV)",
        defaultPort = 6466,
        tvSetupHint = "На ТВ: Настройки → Сеть и интернет → «Android TV Remote» или Пульт — включите дистанционное управление (на DEXP обычно уже включено). При первом подключении ТВ покажет код сопряжения из 6 символов, например A3F9C2, — введите его в приложении. Телефон и ТВ должны быть в одной сети Wi-Fi. После сопряжения код больше не понадобится."
    ),
    IR_UNIVERSAL(
        displayName = "Любой ТВ по ИК-порту телефона",
        hint = "ИК-излучатель телефона, без сети",
        defaultPort = 0,
        tvSetupHint = "Нужен телефон со встроенным ИК-излучателем (модели Xiaomi/Poco/Huawei/Honor и старые Samsung). Выберите марку и ИК-набор кодов под ваш ТВ: Samsung, LG, Sony, TCL. Направляйте телефон на ТВ как обычный пульт."
    ),
}

/** Универсальная кнопка пульта. Каждый протокол сам переводит её в свой код. */
enum class RemoteKey {
    POWER,
    POWER_ON,
    POWER_OFF,
    UP, DOWN, LEFT, RIGHT,
    ENTER,
    BACK,
    HOME,
    MENU,
    GUIDE,
    EXIT,
    INFO,
    SETTINGS,
    SOURCE,
    SEARCH,
    DIGIT_0, DIGIT_1, DIGIT_2, DIGIT_3, DIGIT_4,
    DIGIT_5, DIGIT_6, DIGIT_7, DIGIT_8, DIGIT_9,
    DASH,
    VOL_UP, VOL_DOWN, MUTE,
    CH_UP, CH_DOWN,
    PLAY, PAUSE, PLAY_PAUSE, STOP,
    FF, REW, NEXT, PREV,
    RED, GREEN, YELLOW, BLUE,
    SLEEP,
    SUBTITLE,
    TEXT,
    /** Аудиодорожка (кнопка AUDIO на штатном пульте DEXP/Rubin). */
    AUDIO_TRACK,
    /** Размер картинки / зум (кнопка P.SIZE). */
    P_SIZE,
    /** Избранное (кнопка FAV). */
    FAVORITE,
    /** Листание избранного вверх (FAV+). */
    FAV_UP,
    /** Листание избранного вниз (FAV-). */
    FAV_DOWN,
    /** Предыдущий канал / повтор (кнопка REPEAT на цифровом блоке). */
    LAST_CHANNEL,
    /** Повтор фрагмента A-B (медиа-блок штатного пульта). */
    A_B,
    /** Переход GOTO (медиа-блок штатного пульта). */
    GOTO,
}

/** Состояние соединения с выбранным ТВ — для статуса в интерфейсе. */
enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    /** ТВ ждёт PIN-код / подтверждение на экране. */
    WAITING_FOR_TV,
    CONNECTED,
    ERROR,
}

/** Исключение: телевизор показывает PIN, приложению нужно ввести его от пользователя. */
class NeedPinException(message: String) : Exception(message)

/**
 * Один сохранённый телевизор (профиль подключения).
 *
 * Поля секретов разложены по протоколам, чтобы не тащить «мешок» под все случаи:
 * - [token]        — Samsung token / Sony cookie сессии / Philips auth key / Hisense token /
 *                    Android TV Remote v2: запиненный DER-сертификат ТВ (Base64)
 * - [clientKey]    — LG client-key / Philips device id / Hisense client id
 * - [psk]          — Sony Pre-Shared Key
 * - [adbPrivateKey] — закрытый RSA-ключ для ADB (только Android TV), Base64 PKCS#8
 * - [atvPrivateKey] — закрытый RSA-ключ клиентского сертификата Android TV Remote v2, Base64 PKCS#8
 * - [atvCert]       — клиентский самоподписанный сертификат Android TV Remote v2, Base64 DER
 */
data class TvProfile(
    val id: String = UUID.randomUUID().toString(),
    var name: String = "",
    var brand: Brand = Brand.SAMSUNG,
    var host: String = "",
    var port: Int = 0,
    var mac: String = "",
    var model: String = "",
    var token: String = "",
    var clientKey: String = "",
    var psk: String = "",
    var adbPrivateKey: String = "",
    /** Закрытый RSA-ключ клиентского сертификата Android TV Remote v2 (Base64 PKCS#8). */
    var atvPrivateKey: String = "",
    /** Клиентский самоподписанный сертификат Android TV Remote v2 (Base64 DER). */
    var atvCert: String = "",
    /** Для ИК-режима: samsung / lg / sony / tcl */
    var irCodeSet: String = "samsung",
    var createdAt: Long = System.currentTimeMillis(),
) {
    fun effectivePort(): Int = if (port > 0) port else brand.defaultPort

    fun isPaired(): Boolean = when (brand) {
        Brand.SAMSUNG -> token.isNotBlank()
        Brand.LG -> clientKey.isNotBlank()
        Brand.SONY -> psk.isNotBlank() || token.isNotBlank()
        Brand.PHILIPS -> clientKey.isNotBlank() && token.isNotBlank()
        Brand.HISENSE -> token.isNotBlank()
        Brand.ANDROID_TV -> adbPrivateKey.isNotBlank()
        Brand.ANDROID_TV2 -> token.isNotBlank() && atvCert.isNotBlank() && atvPrivateKey.isNotBlank()
        else -> true // Roku, Panasonic и ИК-режим сопряжения не требуют
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("brand", brand.name)
        .put("host", host)
        .put("port", port)
        .put("mac", mac)
        .put("model", model)
        .put("token", token)
        .put("clientKey", clientKey)
        .put("psk", psk)
        .put("adbPrivateKey", adbPrivateKey)
        .put("atvPrivateKey", atvPrivateKey)
        .put("atvCert", atvCert)
        .put("irCodeSet", irCodeSet)
        .put("createdAt", createdAt)

    companion object {
        fun fromJson(obj: JSONObject): TvProfile = TvProfile(
            id = obj.optString("id", UUID.randomUUID().toString()),
            name = obj.optString("name"),
            brand = runCatching { Brand.valueOf(obj.optString("brand")) }.getOrDefault(Brand.SAMSUNG),
            host = obj.optString("host"),
            port = obj.optInt("port", 0),
            mac = obj.optString("mac"),
            model = obj.optString("model"),
            token = obj.optString("token"),
            clientKey = obj.optString("clientKey"),
            psk = obj.optString("psk"),
            adbPrivateKey = obj.optString("adbPrivateKey"),
            atvPrivateKey = obj.optString("atvPrivateKey"),
            atvCert = obj.optString("atvCert"),
            irCodeSet = obj.optString("irCodeSet", "samsung"),
            createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
        )
    }
}

/**
 * Кнопка запуска стриминга.
 *
 * У каждого вендора свой идентификатор приложения, поэтому храним карту
 * бренд → id. Если id не указан или ТВ не принял запуск по id, протоколы
 * Samsung/LG дополнительно ищут приложение по названию в списке
 * установленных на самом ТВ.
 */
data class AppShortcut(
    val label: String,
    /** Короткий символ/буква для круглой кнопки в интерфейсе. */
    val symbol: String,
    val colorHex: Long,
    val ids: Map<Brand, String> = emptyMap(),
    /** Имена, по которым ищем приложение в списке установленного на ТВ. */
    val matchNames: List<String> = emptyList(),
    /** Пакет Android-приложения (для Android TV и Sony). */
    val androidPackage: String = "",
) {
    fun idFor(brand: Brand): String = ids[brand] ?: ""
}

object AppCatalog {
    val shortcuts: List<AppShortcut> = listOf(
        AppShortcut(
            label = "YouTube",
            symbol = "▶",
            colorHex = 0xFFFF0000,
            ids = mapOf(
                Brand.SAMSUNG to "111299001912",
                Brand.LG to "youtube.hotkey",
                Brand.ROKU to "837",
            ),
            matchNames = listOf("youtube"),
            androidPackage = "com.google.android.youtube",
        ),
        AppShortcut(
            label = "Netflix",
            symbol = "N",
            colorHex = 0xFFE50914,
            ids = mapOf(
                Brand.SAMSUNG to "11101200001",
                Brand.LG to "netflix",
                Brand.ROKU to "12",
            ),
            matchNames = listOf("netflix"),
            androidPackage = "com.netflix.ninja",
        ),
        AppShortcut(
            label = "Prime Video",
            symbol = "P",
            colorHex = 0xFF00A8E1,
            ids = mapOf(
                Brand.SAMSUNG to "11101200005",
                Brand.LG to "amazon",
                Brand.ROKU to "13",
            ),
            matchNames = listOf("prime video", "amazon"),
            androidPackage = "com.amazon.amazonvideo.livingroom",
        ),
        AppShortcut(
            label = "Disney+",
            symbol = "D+",
            colorHex = 0xFF113CCF,
            ids = mapOf(
                Brand.SAMSUNG to "11101200038",
                Brand.LG to "disneyplus",
                Brand.ROKU to "291097",
            ),
            matchNames = listOf("disney+"),
            androidPackage = "com.disney.disneyplus",
        ),
        AppShortcut(
            label = "Apple TV+",
            symbol = "",
            colorHex = 0xFF555555,
            ids = mapOf(
                Brand.LG to "apple",
                Brand.ROKU to "78924",
            ),
            matchNames = listOf("apple tv"),
            androidPackage = "com.apple.atve.appletv.appletv",
        ),
        AppShortcut(
            label = "Okko",
            symbol = "O",
            colorHex = 0xFF651FFF,
            ids = mapOf(
                Brand.LG to "okko",
            ),
            matchNames = listOf("okko"),
            androidPackage = "com.okko.tv",
        ),
        AppShortcut(
            label = "Кинопоиск",
            symbol = "К",
            colorHex = 0xFFFF7A00,
            ids = mapOf(
                Brand.LG to "kinopoisk",
            ),
            matchNames = listOf("kinopoisk", "кинопоиск"),
            androidPackage = "com.kinopoisk.tv",
        ),
        AppShortcut(
            label = "Twitch",
            symbol = "T",
            colorHex = 0xFF9146FF,
            ids = mapOf(
                Brand.SAMSUNG to "11101200012",
                Brand.LG to "twitch",
                Brand.ROKU to "9364",
            ),
            matchNames = listOf("twitch"),
            androidPackage = "tv.twitch.android.app",
        ),
        AppShortcut(
            label = "Spotify",
            symbol = "S",
            colorHex = 0xFF1DB954,
            ids = mapOf(
                Brand.LG to "spotify",
                Brand.ROKU to "19984",
            ),
            matchNames = listOf("spotify"),
            androidPackage = "com.spotify.tv.android",
        ),
    )
}
