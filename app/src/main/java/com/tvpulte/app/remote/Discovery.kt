package com.tvpulte.app.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.tvpulte.app.data.AppLog
import com.tvpulte.app.model.Brand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.Collections

data class DiscoveredTv(
    val host: String,
    val brand: Brand,
    val name: String,
    val model: String = "",
    val mac: String = "",
    val port: Int = 0,
    val source: String = "",
)

/**
 * Поиск телевизоров в домашней сети.
 *
 * Два этапа:
 *  1) SSDP M-SEARCH (UPnP-пинг, который используют сами ТВ и роутеры);
 *  2) TCP-сканирование подсети по портам известных ТВ-протоколов
 *     с последующей идентификацией фирменными HTTP-запросами.
 *
 * Сканирование работает только внутри той же сети Wi-Fi/Ethernet,
 * что и телефон, — для этого у всех локальных протоколов ТВ нет
 * другого пути.
 */
object Discovery {

    private val probePorts = listOf(8002, 8001, 3001, 3000, 1926, 1925, 8060, 5555, 55000, 36669, 6467, 6466, 80)

    fun localIpv4(context: Context): InetAddress? {
        // 1) ConnectivityManager — актуальный способ (WifiManager.getConnectionInfo устарел)
        runCatching {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val network = cm?.activeNetwork
            val caps = network?.let { cm.getNetworkCapabilities(it) }
            if (caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            ) {
                val props = cm.getLinkProperties(network)
                val addr = props?.linkAddresses?.mapNotNull { it.address }
                    ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                if (addr != null) return addr
            }
        }
        // 2) Запасной путь: перебор интерфейсов wlan/eth
        runCatching {
            val ifaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val name = iface.name.lowercase()
                if (!(name.contains("wlan") || name.contains("eth") || name.contains("ap"))) continue
                for (addr in Collections.list(iface.inetAddresses)) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) return addr
                }
            }
        }
        return null
    }

    private fun xmlTag(text: String, tag: String): String {
        val m = Regex("""<$tag[^>]*>(.*?)</$tag>""", RegexOption.DOT_MATCHES_ALL).find(text)
        var v = m?.groupValues?.getOrNull(1)?.trim() ?: return ""
        v = v.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'")
        return v
    }

    private fun guessBrandFromText(text: String): Brand? {
        val t = text.lowercase()
        return when {
            "samsung" in t -> Brand.SAMSUNG
            "lge" in t || "webos" in t || "lg " in t || t.startsWith("lg") -> Brand.LG
            "sony" in t || "bravia" in t -> Brand.SONY
            "philips" in t || "jointspace" in t || "tpv" in t -> Brand.PHILIPS
            "panasonic" in t || "viera" in t -> Brand.PANASONIC
            "hisense" in t || "vidaa" in t || "toshiba" in t -> Brand.HISENSE
            "roku" in t -> Brand.ROKU
            "android" in t -> Brand.ANDROID_TV
            else -> null
        }
    }

    /**
     * Если prefix длиннее /24 — сканируем всю подсеть (потолок 1024 хоста),
     * иначе только свой /24, где телефон получил адрес.
     */
    private fun subnetHosts(ip: InetAddress): List<String> {
        val bytes = ip.address
        val prefix = listOf(
            "${bytes[0].toInt() and 0xFF}.${bytes[1].toInt() and 0xFF}.${bytes[2].toInt() and 0xFF}"
        )
        return (1..254).map { "${prefix[0]}.$it" }
    }

    private fun httpGetText(url: String): Pair<Int, String> {
        return runCatching {
            val req = Request.Builder().url(url).get().build()
            HttpClients.scanner.newCall(req).execute().use { resp ->
                resp.code to (resp.body?.string() ?: "")
            }
        }.getOrDefault(-1 to "")
    }

    private fun tcpOpen(host: String, port: Int, timeoutMs: Int = 350): Boolean =
        runCatching {
            Socket().use { s ->
                s.connect(InetSocketAddress(host, port), timeoutMs)
                true
            }
        }.getOrDefault(false)

    /** Быстрая ADB-проба: шлём CNXN и читаем ответ adbd. */
    private fun looksLikeAdb(host: String, port: Int): Boolean = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), 1200)
            s.soTimeout = 1500
            val payload = "host::TVPulte".toByteArray()
            var checksum = 0
            payload.forEach { checksum += it.toInt() and 0xFF }
            val header = java.nio.ByteBuffer.allocate(24).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            header.put("CNXN".toByteArray())
            header.putInt(0x01000000)
            header.putInt(1024 * 1024)
            header.putInt(payload.size)
            header.putInt(checksum)
            var magic = 0
            "CNXN".forEachIndexed { i, c -> magic = magic or ((c.code and 0xFF) shl (8 * i)) }
            header.putInt(magic xor -1)
            s.getOutputStream().write(header.array())
            s.getOutputStream().write(payload)
            s.getOutputStream().flush()
            val buf = ByteArray(4)
            var read = 0
            val inp = s.getInputStream()
            while (read < 4) {
                val r = inp.read(buf, read, 4 - read)
                if (r < 0) break
                read += r
            }
            val cmd = String(buf, Charsets.US_ASCII)
            cmd == "CNXN" || cmd == "AUTH"
        }
    }.getOrDefault(false)

    /** Идентификация хоста с открытыми портами фирменными запросами. */
    private fun identify(host: String, openPorts: Set<Int>): DiscoveredTv? {
        // Samsung: /api/v2/ отдаёт имя, модель и MAC без авторизации
        if (8001 in openPorts) {
            val (code, text) = httpGetText("http://$host:8001/api/v2/")
            if (code == 200) {
                val device = runCatching { JSONObject(text).optJSONObject("device") }.getOrNull()
                val name = device?.optString("name")?.takeIf { it.isNotBlank() }
                    ?: xmlTag(text, "name")
                val model = device?.optString("model") ?: ""
                val mac = device?.optString("MAC") ?: device?.optString("mac") ?: ""
                return DiscoveredTv(host, Brand.SAMSUNG, name.ifBlank { "Samsung TV" }, model, mac, 8002, "scan")
            }
            return DiscoveredTv(host, Brand.SAMSUNG, "Samsung TV", port = 8002, source = "scan")
        }
        if (8002 in openPorts) {
            return DiscoveredTv(host, Brand.SAMSUNG, "Samsung TV", port = 8002, source = "scan")
        }
        if (8060 in openPorts) {
            val (code, text) = httpGetText("http://$host:8060/query/device-info")
            val name = xmlTag(text, "friendly-device-name").ifBlank { "Roku" }
            val model = xmlTag(text, "model-name").ifBlank { xmlTag(text, "model-number") }
            val mac = xmlTag(text, "mac-address")
            val brand = if (code == 200) Brand.ROKU else Brand.ROKU
            return DiscoveredTv(host, brand, name, model, mac, 8060, "scan")
        }
        if (1926 in openPorts || 1925 in openPorts) {
            val urls = listOf(
                "https://$host:1926/6/system",
                "http://$host:1925/6/system",
                "http://$host:1925/1/system",
            )
            for (url in urls) {
                val (code, text) = httpGetText(url)
                if (code == 200) {
                    var name = xmlTag(text, "public")
                    if (name.isBlank()) {
                        // API6 отдаёт имя вложенным JSON
                        val m = Regex("\"public\"\\s*:\\s*\"([^\"]+)\"").find(text)
                        name = m?.groupValues?.getOrNull(1) ?: ""
                    }
                    return DiscoveredTv(
                        host, Brand.PHILIPS, name.ifBlank { "Philips TV" },
                        port = if (url.startsWith("https")) 1926 else 1925, source = "scan",
                    )
                }
            }
            return DiscoveredTv(
                host, Brand.PHILIPS, "Philips TV",
                port = if (1926 in openPorts) 1926 else 1925, source = "scan",
            )
        }
        if (3001 in openPorts || 3000 in openPorts) {
            return DiscoveredTv(
                host, Brand.LG, "LG webOS TV",
                port = if (3001 in openPorts) 3001 else 3000, source = "scan",
            )
        }
        if (55000 in openPorts) {
            val (_, text) = httpGetText("http://$host:55000/nrc/ddd.xml")
            val name = xmlTag(text, "friendlyName").ifBlank { "Panasonic VIERA" }
            val mac = xmlTag(text, "MACAddress")
            return DiscoveredTv(host, Brand.PANASONIC, name, mac = mac, port = 55000, source = "scan")
        }
        // Android TV Remote v2 (DEXP и все Android TV/Google TV): pairing-порт 6467 +
        // control-порт 6466. Ставим проверку после фирменных HTTP-протоколов, чтобы,
        // например, Philips Android TV с открытым JointSpace остался Philips.
        if (6467 in openPorts || 6466 in openPorts) {
            return DiscoveredTv(
                host, Brand.ANDROID_TV2, "Android TV Remote",
                port = 6466, source = "scan",
            )
        }
        if (5555 in openPorts && looksLikeAdb(host, 5555)) {
            return DiscoveredTv(host, Brand.ANDROID_TV, "Android TV", port = 5555, source = "scan")
        }
        if (36669 in openPorts) {
            return DiscoveredTv(host, Brand.HISENSE, "Hisense VIDAA", port = 36669, source = "scan")
        }
        if (80 in openPorts) {
            // Sony: пробуем IP Control без ключа — Sony отвечает JSON даже с ошибкой авторизации,
            // а роутеры на /sony/system отдают 404/HTML.
            val body = """{"method":"getPowerStatus","version":"1.0","id":1,"params":[]}"""
            val isSony = runCatching {
                val req = Request.Builder()
                    .url("http://$host/sony/system")
                    .post(body.toRequestBody("application/json".toMediaType()))
                    .build()
                HttpClients.scanner.newCall(req).execute().use { resp ->
                    val text = resp.body?.string() ?: ""
                    text.contains("\"result\"") || text.contains("\"error\"")
                }
            }.getOrDefault(false)
            if (isSony) {
                return DiscoveredTv(host, Brand.SONY, "Sony Bravia", port = 80, source = "scan")
            }
        }
        if (5555 in openPorts) {
            return DiscoveredTv(host, Brand.ANDROID_TV, "Android TV", port = 5555, source = "scan")
        }
        return null
    }

    private suspend fun ssdpScan(): List<DiscoveredTv> = withContext(Dispatchers.IO) {
        val found = mutableMapOf<String, DiscoveredTv>()
        val targets = listOf(
            "ssdp:all",
            "urn:schemas-upnp-org:device:MediaRenderer:1",
            "urn:samsung.com:device:IPControlServer:1",
            "urn:lge-com:service:webos-second-screen:1",
            "urn:panasonic-com:device:p00RemoteController:1",
        )
        val socket = runCatching { DatagramSocket() }.getOrNull() ?: return@withContext emptyList()
        socket.soTimeout = 700
        val group = InetAddress.getByName("239.255.255.250")
        for (st in targets) {
            val request = buildString {
                append("M-SEARCH * HTTP/1.1\r\n")
                append("HOST: 239.255.255.250:1900\r\n")
                append("MAN: \"ssdp:discover\"\r\n")
                append("MX: 2\r\n")
                append("ST: $st\r\n")
                append("\r\n")
            }
            val packet = DatagramPacket(
                request.toByteArray(), request.length, group, 1900,
            )
            runCatching { socket.send(packet) }
        }
        val deadline = System.currentTimeMillis() + 4_000
        val buffer = ByteArray(2048)
        while (System.currentTimeMillis() < deadline) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
            } catch (e: java.net.SocketTimeoutException) {
                continue
            } catch (e: Exception) {
                break
            }
            val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
            val location = Regex("""LOCATION:\s*(\S+)""", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.getOrNull(1) ?: continue
            val host = location.toHttpUrlOrNull()?.host ?: continue
            if (found.containsKey(host)) continue
            val (code, xml) = httpGetText(location)
            val friendly = if (code == 200) xmlTag(xml, "friendlyName") else ""
            val model = if (code == 200) xmlTag(xml, "modelName") else ""
            val manufacturer = if (code == 200) xmlTag(xml, "manufacturer") else ""
            val combined = "$friendly $model $manufacturer ${Regex("""SERVER:\s*(.+)""").find(text)?.groupValues?.getOrNull(1) ?: ""} $text"
            val brand = guessBrandFromText(combined) ?: continue
            found[host] = DiscoveredTv(
                host = host,
                brand = brand,
                name = friendly.ifBlank { brand.displayName },
                model = model,
                source = "ssdp",
            )
        }
        socket.close()
        found.values.toList()
    }

    /**
     * mDNS-поиск именно Android TV Remote v2: все Android TV / Google TV
     * (включая DEXP) анонсируют себя в `_androidtvremote2._tcp`. Имя сервиса
     * обычно равно модели или комнате ТВ, а порт управления — 6466.
     */
    @Suppress("DEPRECATION") // resolveService: старый API, работает на всех версиях minSdk; новый callback API требует проверки
    private suspend fun mdnsScan(context: Context): List<DiscoveredTv> = withContext(Dispatchers.IO) {
        val found = Collections.synchronizedList(mutableListOf<DiscoveredTv>())
        val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
            ?: return@withContext emptyList()

        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = wm?.createMulticastLock("tvpulte-mdns")
        lock?.setReferenceCounted(false)

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                runCatching {
                    nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            val host = resolved.host?.hostAddress ?: return
                            val rawName = resolved.serviceName ?: "Android TV Remote"
                            val cleanName = rawName
                                .removeSuffix("._androidtvremote2._tcp.local.")
                                .removeSuffix("._androidtvremote2._tcp.")
                                .trim()
                                .ifBlank { "Android TV Remote" }
                            found.add(
                                DiscoveredTv(
                                    host = host,
                                    brand = Brand.ANDROID_TV2,
                                    name = cleanName,
                                    port = 6466,
                                    source = "mdns",
                                )
                            )
                        }
                    })
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
        }

        try {
            lock?.acquire()
            nsd.discoverServices("_androidtvremote2._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
            // Даём сервисам время анонсироваться и разрешиться.
            Thread.sleep(5_000)
            runCatching { nsd.stopServiceDiscovery(listener) }
            Thread.sleep(700)
        } catch (e: Exception) {
            AppLog.add("mDNS-скан Android TV Remote не удался: ${e.message}")
        } finally {
            runCatching { lock?.release() }
        }
        AppLog.add("mDNS Android TV Remote: найдено устройств — ${found.size}")
        found.toList()
    }

    /**
     * Полное сканирование: SSDP + mDNS + подсеть. [onProgress] получает (готовоХостов, всегоХостов).
     */
    suspend fun scan(context: Context, onProgress: (done: Int, total: Int) -> Unit): List<DiscoveredTv> =
        withContext(Dispatchers.IO) {
            val localIp = localIpv4(context)
            AppLog.add("Поиск ТВ: локальный адрес ${localIp?.hostAddress ?: "не определён"}")

            val results = mutableMapOf<String, DiscoveredTv>()
            // SSDP: звук multicast lock нужен на части телефонов — берём тихо.
            runCatching {
                val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val lock = wm?.createMulticastLock("tvpulte-ssdp")
                lock?.setReferenceCounted(false)
                try {
                    lock?.acquire()
                    for (tv in ssdpScan()) results[tv.host] = tv
                } finally {
                    runCatching { lock?.release() }
                }
            }
            AppLog.add("SSDP нашёл устройств: ${results.size}")

            // mDNS именно под Android TV Remote v2 — самый быстрый путь к DEXP и прочим Android TV.
            runCatching {
                for (tv in mdnsScan(context)) {
                    if (!results.containsKey(tv.host)) results[tv.host] = tv
                }
            }

            if (localIp == null) {
                onProgress(0, 0)
                return@withContext results.values.sortedBy { it.name.lowercase() }
            }

            val hosts = subnetHosts(localIp).filter { it != localIp.hostAddress }
            val semaphore = Semaphore(48)
            var done = 0
            val foundInSubnet = coroutineScope {
                hosts.map { host ->
                    async {
                        val openPorts = mutableSetOf<Int>()
                        probePorts.map { port ->
                            async {
                                semaphore.withPermit {
                                    if (tcpOpen(host, port)) port else null
                                }
                            }
                        }.awaitAll().filterNotNull().toSet().also { openPorts.addAll(it) }
                        val identified = if (openPorts.isNotEmpty()) {
                            withContext(Dispatchers.IO) { identify(host, openPorts) }
                        } else null
                        synchronized(results) {
                            done++
                            onProgress(done, hosts.size)
                            if (identified != null) {
                                val existing = results[host]
                                results[host] = when {
                                    existing == null -> identified
                                    existing.name.isBlank() || existing.name == existing.brand.displayName ->
                                        identified.copy(source = "ssdp+scan")
                                    identified.mac.isNotBlank() && existing.mac.isBlank() ->
                                        existing.copy(mac = identified.mac, model = identified.model.ifBlank { existing.model })
                                    else -> existing
                                }
                            }
                        }
                        identified
                    }
                }.awaitAll()
            }
            AppLog.add("Сканирование подсети завершено: найдено ТВ — ${results.size}")
            results.values.sortedBy { it.name.lowercase() }
        }

    /** Проверка одного ТВ перед открытием профиля в списке. */
    suspend fun isHostOnline(host: String, port: Int): Boolean = withContext(Dispatchers.IO) {
        if (host.isBlank()) return@withContext false
        val p = if (port > 0) port else 80
        tcpOpen(host, p, 900) || tcpOpen(host, 80, 700)
    }

}
