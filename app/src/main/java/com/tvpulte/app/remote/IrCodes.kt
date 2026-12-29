package com.tvpulte.app.remote

import com.tvpulte.app.model.RemoteKey

/**
 * База ИК-кодов для телефонов со встроенным излучателем.
 *
 * NEC-наборы Samsung/LG/TCL — самые распространённые 32-битные коды
 * этих вендоров. Sony использует SIRC.
 *
 * Важно: у каждой серии ТВ свой набор, поэтому здесь лежат самые
 * ходовые таблицы. Если какая-то кнопка не срабатывает на вашей
 * модели, это не баг приложения, а другая серия телевизора —
 * попробуйте другой набор в карточке ТВ.
 */
object IrCodes {

    val samsungNec: Map<RemoteKey, Long> = mapOf(
        RemoteKey.POWER to 0xE0E040BFL,
        RemoteKey.POWER_OFF to 0xE0E040BFL,
        RemoteKey.POWER_ON to 0xE0E040BFL,
        RemoteKey.VOL_UP to 0xE0E0E01FL,
        RemoteKey.VOL_DOWN to 0xE0E0D02FL,
        RemoteKey.MUTE to 0xE0E0F00FL,
        RemoteKey.CH_UP to 0xE0E048B7L,
        RemoteKey.CH_DOWN to 0xE0E008F7L,
        RemoteKey.UP to 0xE0E046B9L,
        RemoteKey.DOWN to 0xE0E015EAL,
        RemoteKey.LEFT to 0xE0E0A659L,
        RemoteKey.RIGHT to 0xE0E05AA5L,
        RemoteKey.ENTER to 0xE0E01AE5L,
        RemoteKey.BACK to 0xE0E0F20DL,
        RemoteKey.EXIT to 0xE0E00D52L,
        RemoteKey.MENU to 0xE0E058A7L,
        RemoteKey.SOURCE to 0xE0E0807FL,
        RemoteKey.DIGIT_0 to 0xE0E08877L,
        RemoteKey.DIGIT_1 to 0xE0E020DFL,
        RemoteKey.DIGIT_2 to 0xE0E0A05FL,
        RemoteKey.DIGIT_3 to 0xE0E0609FL,
        RemoteKey.DIGIT_4 to 0xE0E010EFL,
        RemoteKey.DIGIT_5 to 0xE0E090EFL,
        RemoteKey.DIGIT_6 to 0xE0E050AFL,
        RemoteKey.DIGIT_7 to 0xE0E030CFL,
        RemoteKey.DIGIT_8 to 0xE0E0B04FL,
        RemoteKey.DIGIT_9 to 0xE0E0708FL,
    )

    val lgNec: Map<RemoteKey, Long> = mapOf(
        RemoteKey.POWER to 0x20DF10EFL,
        RemoteKey.POWER_OFF to 0x20DF10EFL,
        RemoteKey.POWER_ON to 0x20DF10EFL,
        RemoteKey.VOL_UP to 0x20DF40BFL,
        RemoteKey.VOL_DOWN to 0x20DFC03FL,
        RemoteKey.MUTE to 0x20DF906FL,
        RemoteKey.CH_UP to 0x20DF00FFL,
        RemoteKey.CH_DOWN to 0x20DF807FL,
        RemoteKey.UP to 0x20DF22DDL,
        RemoteKey.DOWN to 0x20DF02FDL,
        RemoteKey.LEFT to 0x20DFE01FL,
        RemoteKey.RIGHT to 0x20DF609FL,
        RemoteKey.ENTER to 0x20DF0CF3L,
        RemoteKey.BACK to 0x20DF14EBL,
        RemoteKey.EXIT to 0x20DFDA25L,
        RemoteKey.HOME to 0x20DF3CC3L,
        RemoteKey.SOURCE to 0x20DFD52DL,
        RemoteKey.DIGIT_0 to 0x20DF0BF4L,
        RemoteKey.DIGIT_1 to 0x20DF4BB4L,
        RemoteKey.DIGIT_2 to 0x20DF8B74L,
        RemoteKey.DIGIT_3 to 0x20DFCB34L,
        RemoteKey.DIGIT_4 to 0x20DF2BD4L,
        RemoteKey.DIGIT_5 to 0x20DFAB54L,
        RemoteKey.DIGIT_6 to 0x20DF6B94L,
        RemoteKey.DIGIT_7 to 0x20DFEB14L,
        RemoteKey.DIGIT_8 to 0x20DF9B64L,
        RemoteKey.DIGIT_9 to 0x20DF1BA4L,
    )

    /** TCL (Roku- и Android-серии с NEC 0x57E3…). Power on/off — дискретные коды. */
    val tclNec: Map<RemoteKey, Long> = mapOf(
        RemoteKey.POWER to 0x57E318E7L,
        RemoteKey.POWER_OFF to 0x57E318E7L,
        RemoteKey.POWER_ON to 0x57E316E9L,
        RemoteKey.VOL_UP to 0x57E3F00FL,
        RemoteKey.VOL_DOWN to 0x57E308F7L,
        RemoteKey.MUTE to 0x57E304FBL,
        RemoteKey.UP to 0x57E39867L,
        RemoteKey.DOWN to 0x57E3CC33L,
        RemoteKey.LEFT to 0x57E37887L,
        RemoteKey.RIGHT to 0x57E3B44BL,
        RemoteKey.ENTER to 0x57E354ABL,
        RemoteKey.BACK to 0x57E36699L,
        RemoteKey.HOME to 0x57E3C03FL,
        RemoteKey.SOURCE to 0x57E321DEL,
    )

    /** Sony SIRC12: команда → (command 7 бит, address 5 бит). */
    val sonySirc: Map<RemoteKey, Pair<Int, Int>> = mapOf(
        RemoteKey.POWER to (21 to 1),
        RemoteKey.POWER_OFF to (21 to 1),
        RemoteKey.POWER_ON to (21 to 1),
        RemoteKey.VOL_UP to (18 to 1),
        RemoteKey.VOL_DOWN to (19 to 1),
        RemoteKey.MUTE to (20 to 1),
        RemoteKey.CH_UP to (16 to 1),
        RemoteKey.CH_DOWN to (17 to 1),
        RemoteKey.SOURCE to (47 to 1),
        RemoteKey.UP to (116 to 1),
        RemoteKey.DOWN to (117 to 1),
        RemoteKey.LEFT to (118 to 1),
        RemoteKey.RIGHT to (119 to 1),
        RemoteKey.ENTER to (70 to 1),
        RemoteKey.DIGIT_1 to (0 to 1),
        RemoteKey.DIGIT_2 to (1 to 1),
        RemoteKey.DIGIT_3 to (2 to 1),
        RemoteKey.DIGIT_4 to (3 to 1),
        RemoteKey.DIGIT_5 to (4 to 1),
        RemoteKey.DIGIT_6 to (5 to 1),
        RemoteKey.DIGIT_7 to (6 to 1),
        RemoteKey.DIGIT_8 to (7 to 1),
        RemoteKey.DIGIT_9 to (8 to 1),
        RemoteKey.DIGIT_0 to (9 to 1),
    )

    /** NEC-pattern для ConsumerIrManager: заголовок + 32 бита (LSB-first по байтам) + trailer. */
    fun necPattern(code: Long): IntArray {
        val durations = mutableListOf<Int>()
        durations.add(9000)
        durations.add(4500)
        for (byteIndex in 0 until 4) {
            val byte = ((code ushr (byteIndex * 8)) and 0xFF).toInt()
            for (bit in 0 until 8) {
                durations.add(560)
                durations.add(if ((byte ushr bit) and 1 == 1) 1690 else 560)
            }
        }
        durations.add(560)
        return durations.toIntArray()
    }

    /** Sony SIRC12-pattern: command (7 бит LSB-first), затем address (5 бит). */
    fun sirc12Pattern(command: Int, address: Int): IntArray {
        val durations = mutableListOf<Int>()
        durations.add(2400)
        durations.add(600)
        fun bit(isOne: Boolean) {
            durations.add(if (isOne) 1200 else 600)
            durations.add(600)
        }
        for (i in 0 until 7) bit((command ushr i) and 1 == 1)
        for (i in 0 until 5) bit((address ushr i) and 1 == 1)
        durations.add(600)
        return durations.toIntArray()
    }
}
