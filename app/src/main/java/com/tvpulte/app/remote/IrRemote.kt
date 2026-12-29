package com.tvpulte.app.remote

import android.content.Context
import android.hardware.ConsumerIrManager
import com.tvpulte.app.data.AppLog
import com.tvpulte.app.model.Brand
import com.tvpulte.app.model.RemoteKey
import com.tvpulte.app.model.TvProfile

/**
 * Универсальный ИК-пульт через ConsumerIrManager телефона.
 *
 * Работает только на телефонах со встроенным ИК-излучателем
 * (Xiaomi/Poco/Redmi многих поколений, Huawei/Honor, старые Samsung…).
 * Если излучателя нет — протокол честно сообщает об этом в UI,
 * а сетевые режимы для такого телефона остаются доступными.
 */
class IrRemote(context: Context) : RemoteProtocol {
    override val brand: Brand = Brand.IR_UNIVERSAL

    private val irManager: ConsumerIrManager? =
        context.applicationContext.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager

    private var profile: TvProfile? = null

    fun hasIrEmitter(): Boolean = irManager?.hasIrEmitter() == true

    override suspend fun open(profile: TvProfile): TvProfile {
        this.profile = profile
        if (!hasIrEmitter()) {
            throw IllegalStateException("На этом телефоне нет ИК-излучателя. ИК-пульт работает на моделях Xiaomi/Poco/Huawei/Honor и старых Samsung с ИК-портом. Для этого телефона используйте сетевой режим (Wi-Fi).")
        }
        AppLog.add("ИК: излучатель найден, набор кодов: ${profile.irCodeSet}")
        return profile
    }

    private fun transmitNec(code: Long): Boolean {
        val mgr = irManager ?: return false
        return runCatching {
            mgr.transmit(38000, IrCodes.necPattern(code))
            true
        }.getOrElse {
            AppLog.add("ИК: ошибка передачи: ${it.message}")
            false
        }
    }

    private fun transmitSony(command: Int, address: Int): Boolean {
        val mgr = irManager ?: return false
        return runCatching {
            mgr.transmit(40000, IrCodes.sirc12Pattern(command, address))
            true
        }.getOrElse {
            AppLog.add("ИК: ошибка передачи: ${it.message}")
            false
        }
    }

    override suspend fun sendKey(key: RemoteKey): Boolean {
        val p = profile ?: return false
        val ok = when (p.irCodeSet.lowercase()) {
            "sony" -> {
                val (cmd, addr) = IrCodes.sonySirc[key] ?: run {
                    AppLog.add("ИК (Sony SIRC): кнопка ${key.name} не входит в базовый набор")
                    return false
                }
                transmitSony(cmd, addr)
            }
            "lg" -> transmitNec(IrCodes.lgNec[key] ?: run {
                AppLog.add("ИК (LG): нет кода для ${key.name}")
                return false
            })
            "tcl" -> transmitNec(IrCodes.tclNec[key] ?: run {
                AppLog.add("ИК (TCL): нет кода для ${key.name}")
                return false
            })
            else -> transmitNec(IrCodes.samsungNec[key] ?: run {
                AppLog.add("ИК (Samsung): нет кода для ${key.name}")
                return false
            })
        }
        if (ok) AppLog.add("ИК: отправлено ${key.name} (набор ${p.irCodeSet})")
        return ok
    }

    override suspend fun powerOn(): Boolean = sendKey(RemoteKey.POWER_ON)

    override suspend fun powerOff(): Boolean = sendKey(RemoteKey.POWER_OFF)

    override suspend fun isReachable(profile: TvProfile): Boolean = hasIrEmitter()

    override fun close() = Unit
}
