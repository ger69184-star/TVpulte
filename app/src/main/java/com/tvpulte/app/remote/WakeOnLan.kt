package com.tvpulte.app.remote

import com.tvpulte.app.data.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Wake-on-LAN magic packet: 6 байтов 0xFF + MAC-адрес, повторённый 16 раз.
 *
 * Работает, только если на ТВ включён сетевой standby
 * (у каждого бренда настройка называется по-разному — подсказки
 * есть в карточке добавления ТВ). Шлём пакет несколькими способами:
 * broadcast на порты 9 и 7 и unicast прямо на IP телевизора.
 */
object WakeOnLan {

    fun parseMac(mac: String): ByteArray? {
        val cleaned = mac.replace(":", "").replace("-", "").replace(".", "").trim()
        if (cleaned.length != 12) return null
        return runCatching {
            ByteArray(6) { i -> cleaned.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }.getOrNull()
    }

    suspend fun send(mac: String, host: String? = null, quiet: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
            val macBytes = parseMac(mac)
            if (macBytes == null) {
                if (!quiet) AppLog.add("WoL: некорректный MAC «$mac»")
                return@withContext false
            }
            val packet = ByteArray(6 + 16 * 6)
            for (i in 0 until 6) packet[i] = 0xFF.toByte()
            for (i in 0 until 16) {
                System.arraycopy(macBytes, 0, packet, 6 + i * 6, 6)
            }

            var sent = false
            val targets = mutableListOf<Pair<InetAddress, Int>>()
            runCatching { targets.add(InetAddress.getByName("255.255.255.255") to 9) }
            runCatching { targets.add(InetAddress.getByName("255.255.255.255") to 7) }
            if (!host.isNullOrBlank()) {
                runCatching { targets.add(InetAddress.getByName(host) to 9) }
                // Подсеточный broadcast вида 192.168.1.255 часто надёжнее общего
                runCatching {
                    val parts = host.split(".")
                    if (parts.size == 4) {
                        targets.add(InetAddress.getByName("${parts[0]}.${parts[1]}.${parts[2]}.255") to 9)
                    }
                }
            }

            repeat(3) {
                runCatching {
                    DatagramSocket().use { socket ->
                        socket.broadcast = true
                        for ((addr, port) in targets) {
                            val dp = DatagramPacket(packet, packet.size, addr, port)
                            socket.send(dp)
                            sent = true
                        }
                    }
                }
                delay(250)
            }
            if (!quiet) AppLog.add("WoL: magic packet отправлен на $mac (повторов: 3)")
            sent
        }
}
