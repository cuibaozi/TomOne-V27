package com.tomone.companion.data

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import java.net.URLEncoder

data class ApiResult(
    val ok: Boolean,
    val code: Int = 0,
    val body: String = "",
    val error: String = "",
)

class TomApiClient {
    private fun busyMessage(body: String) = when (body.trim()) {
        "CAST_ACTIVE" -> "正在投屏，请先停止投屏后再操作"
        "REPEATER_ACTIVE" -> "复读机正在使用麦克风，请先关闭复读机"
        "WEATHER_BUSY" -> "天气正在更新，请稍后重试"
        else -> "设备忙，请稍后再试"
    }

    suspend fun fetchStatus(host: String, timeoutMs: Int = 2500): Result<TomStatus> =
        withContext(Dispatchers.IO) {
            if (host.isBlank()) return@withContext Result.failure(IllegalArgumentException("未设置设备 IP"))
            var conn: HttpURLConnection? = null
            try {
                conn = (URL("http://$host:8080/api/status").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    useCaches = false
                    setRequestProperty("Connection", "close")
                }
                val code = conn.responseCode
                val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (code == 200 && text.contains("\"fw\"")) {
                    Result.success(TomStatus.fromJson(text, host))
                } else {
                    Result.failure(RuntimeException("HTTP $code ${text.take(80)}"))
                }
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                conn?.disconnect()
            }
        }

    suspend fun sendCommand(host: String, token: String, cmd: String): ApiResult =
        withContext(Dispatchers.IO) {
            if (host.isBlank()) return@withContext ApiResult(false, error = "请先连接汤姆猫")
            var conn: HttpURLConnection? = null
            try {
                val enc = URLEncoder.encode(cmd, "UTF-8")
                conn = (URL("http://$host:8080/api/cmd?c=$enc").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 3500
                    readTimeout = 4500
                    useCaches = false
                    setRequestProperty("Connection", "close")
                    if (token.isNotBlank()) setRequestProperty("X-Tom-Token", token)
                }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty().trim()
                when {
                    code == 401 -> ApiResult(false, code, body, "Token 不正确，请喊汤姆猫「显示配对码」查看")
                    code == 409 -> ApiResult(false, code, body, busyMessage(body))
                    code == 200 && body.startsWith("OK") -> ApiResult(true, code, body)
                    code == 200 -> ApiResult(false, code, body, "设备返回: $body")
                    else -> ApiResult(false, code, body, "HTTP $code $body")
                }
            } catch (e: Exception) {
                ApiResult(false, error = e.message ?: "连接失败")
            } finally {
                conn?.disconnect()
            }
        }

    suspend fun toggleChat(host: String, token: String): ApiResult =
        withContext(Dispatchers.IO) {
            if (host.isBlank()) return@withContext ApiResult(false, error = "请先连接汤姆猫")
            var conn: HttpURLConnection? = null
            try {
                conn = (URL("http://$host:8080/api/toggle").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 3000
                    readTimeout = 4000
                    setRequestProperty("Connection", "close")
                    if (token.isNotBlank()) setRequestProperty("X-Tom-Token", token)
                }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty().trim()
                if (code == 401) ApiResult(false, code, body, "Token 不正确")
                else if (code == 409) ApiResult(false, code, body, busyMessage(body))
                else if (code == 200 && body == "OK") ApiResult(true, code, body)
                else ApiResult(false, code, body, "设备未确认对话请求 (HTTP $code)")
            } catch (e: Exception) {
                ApiResult(false, error = e.message ?: "连接失败")
            } finally {
                conn?.disconnect()
            }
        }

    suspend fun pushLcdJpeg(host: String, token: String, jpegBytes: ByteArray): ApiResult =
        withContext(Dispatchers.IO) {
            if (host.isBlank()) return@withContext ApiResult(false, error = "请先连接汤姆猫")
            var conn: HttpURLConnection? = null
            try {
                conn = (URL("http://$host:8080/api/lcd/jpeg").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 4000
                    readTimeout = 6000
                    setFixedLengthStreamingMode(jpegBytes.size)
                    setRequestProperty("Connection", "close")
                    setRequestProperty("Content-Type", "image/jpeg")
                    if (token.isNotBlank()) setRequestProperty("X-Tom-Token", token)
                }
                conn.outputStream.use { it.write(jpegBytes) }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty().trim()
                if (code == 401) ApiResult(false, code, body, "Token 不正确")
                else ApiResult(code == 200, code, body, if (code == 200) "" else "HTTP $code $body")
            } catch (e: Exception) {
                ApiResult(false, error = e.message ?: "推图失败")
            } finally {
                conn?.disconnect()
            }
        }

    suspend fun exitLiveLcd(host: String, token: String): ApiResult =
        withContext(Dispatchers.IO) {
            if (host.isBlank()) return@withContext ApiResult(false, error = "请先连接汤姆猫")
            var conn: HttpURLConnection? = null
            try {
                conn = (URL("http://$host:8080/api/lcd/exit").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 3000
                    readTimeout = 4000
                    setRequestProperty("Connection", "close")
                    if (token.isNotBlank()) setRequestProperty("X-Tom-Token", token)
                }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty().trim()
                ApiResult(code == 200, code, body, if (code == 200) "" else "HTTP $code")
            } catch (e: Exception) {
                ApiResult(false, error = e.message ?: "退出失败")
            } finally {
                conn?.disconnect()
            }
        }

    suspend fun saveUserQr(
        host: String,
        token: String,
        payload: String,
        label: String,
        bothEyes: Boolean,
        slot: Int = 1,
        showNow: Boolean = true,
    ): ApiResult = withContext(Dispatchers.IO) {
        if (host.isBlank()) return@withContext ApiResult(false, error = "请先连接汤姆猫")
        val sNum = slot.coerceIn(1, 3)
        var conn: HttpURLConnection? = null
        try {
            val encLbl = URLEncoder.encode(label.ifBlank { "SCAN ME" }, "UTF-8")
            val b = if (bothEyes) "1" else "0"
            val s = if (showNow) "1" else "0"
            val bytes = payload.trim().toByteArray(Charsets.UTF_8)
            conn = (URL("http://$host:8080/api/qr?slot=$sNum&label=$encLbl&both=$b&show=$s").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 4000
                readTimeout = 6000
                setFixedLengthStreamingMode(bytes.size)
                setRequestProperty("Connection", "close")
                setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                if (token.isNotBlank()) setRequestProperty("X-Tom-Token", token)
            }
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty().trim()
            when {
                code == 401 -> ApiResult(false, code, body, "Token 不正确，请先核对配对码")
                code == 409 -> ApiResult(false, code, body, busyMessage(body))
                code == 200 && body == "OK" -> ApiResult(true, code, body)
                body == "QR_SAVE_FAILED" -> ApiResult(false, code, body, "机身未能保存二维码，请重试")
                else -> ApiResult(false, code, body, "机身未确认保存 (HTTP $code)")
            }
        } catch (e: Exception) {
            ApiResult(false, error = e.message ?: "上传二维码失败")
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun clearUserQr(host: String, token: String, slot: Int): ApiResult = withContext(Dispatchers.IO) {
        if (host.isBlank()) return@withContext ApiResult(false, error = "请先连接汤姆猫")
        val sNum = slot.coerceIn(1, 3)
        var conn: HttpURLConnection? = null
        try {
            conn = (URL("http://$host:8080/api/qr?slot=$sNum&clear=1").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 3500
                readTimeout = 4500
                setFixedLengthStreamingMode(0)
                setRequestProperty("Connection", "close")
                if (token.isNotBlank()) setRequestProperty("X-Tom-Token", token)
            }
            conn.outputStream.use { }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty().trim()
            when {
                code == 401 -> ApiResult(false, code, body, "Token 不正确")
                code == 200 && body == "OK CLEARED" -> ApiResult(true, code, body)
                else -> ApiResult(false, code, body, "机身未确认清空槽位 #$sNum，请核实后再操作")
            }
        } catch (e: Exception) {
            ApiResult(false, error = e.message ?: "清空二维码失败")
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun fetchUserQrInfo(host: String, token: String): ApiResult = withContext(Dispatchers.IO) {
        if (host.isBlank()) return@withContext ApiResult(false, error = "未设置 IP")
        var conn: HttpURLConnection? = null
        try {
            conn = (URL("http://$host:8080/api/qr").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 2500
                readTimeout = 3000
                useCaches = false
                setRequestProperty("Connection", "close")
                if (token.isNotBlank()) setRequestProperty("X-Tom-Token", token)
            }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty().trim()
            ApiResult(code == 200, code, body, if (code == 200) "" else "HTTP $code")
        } catch (e: Exception) {
            ApiResult(false, error = e.message ?: "查询失败")
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun factoryResetPersonalData(host: String, token: String): ApiResult = withContext(Dispatchers.IO) {
        if (host.isBlank()) return@withContext ApiResult(false, error = "请先连接汤姆猫")
        var conn: HttpURLConnection? = null
        try {
            conn = (URL("http://$host:8080/api/factory_reset").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 4000
                readTimeout = 8000
                setFixedLengthStreamingMode(0)
                setRequestProperty("Connection", "close")
                if (token.isNotBlank()) setRequestProperty("X-Tom-Token", token)
            }
            conn.outputStream.use { }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty().trim()
            when {
                code == 401 -> ApiResult(false, code, body, "Token 不正确，请先核对配对码")
                code == 409 -> ApiResult(false, code, body, busyMessage(body))
                code == 200 && body == "OK RESET_REBOOTING" -> ApiResult(true, code, body)
                else -> {
                    val reason = when (body) {
                        "QR_1_CLEAR_FAILED" -> "微信码清理失败"
                        "QR_2_CLEAR_FAILED" -> "收款码清理失败"
                        "QR_3_CLEAR_FAILED" -> "主页码清理失败"
                        "WEATHER_CLEAR_FAILED" -> "定位缓存清理失败"
                        "WIFI_CLEAR_FAILED" -> "Wi-Fi 清理失败"
                        "PAIRING_RESET_FAILED" -> "配对信息重置失败"
                        "REBOOT_FAILED" -> "设备未能自动重启"
                        else -> "机身未确认重置 (HTTP $code)"
                    }
                    ApiResult(false, code, body, "$reason，请核实后再送人")
                }
            }
        } catch (e: Exception) {
            ApiResult(false, error = "未收到清理确认，请核实设备状态后再送人")
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun streamBinaryPost(
        urlStr: String,
        token: String,
        inputStream: InputStream,
        totalBytes: Long,
        readTimeoutMs: Int = 90000,
        onProgress: (Float) -> Unit,
    ): ApiResult = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 8000
                readTimeout = readTimeoutMs
                setRequestProperty("Connection", "close")
                setRequestProperty("Content-Type", "application/octet-stream")
                if (token.isNotBlank()) setRequestProperty("X-Tom-Token", token)
                require(totalBytes > 0) { "文件为空或长度未知，无法上传" }
                setFixedLengthStreamingMode(totalBytes)
            }
            val buf = ByteArray(8192)
            var sent = 0L
            BufferedOutputStream(conn.outputStream, 16384).use { out ->
                while (true) {
                    val r = inputStream.read(buf)
                    if (r <= 0) break
                    out.write(buf, 0, r)
                    sent += r
                    if (totalBytes > 0) {
                        onProgress((sent.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
                    }
                }
                out.flush()
            }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty().trim()
            when {
                code == 401 -> ApiResult(false, code, body, "Token 校验失败 (401)")
                code == 200 -> ApiResult(true, code, body)
                else -> ApiResult(false, code, body, "HTTP $code: $body")
            }
        } catch (e: Exception) {
            ApiResult(false, error = e.message ?: "传输失败")
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * 1~2 秒并发扫描当前手机所在 Wi-Fi 网段的 1..254，自动发现所有 TomOne 一体机。
     */
    suspend fun discoverLanDevices(context: Context): List<DiscoveredDevice> = withContext(Dispatchers.IO) {
        val prefix = detectLanPrefix(context) ?: return@withContext emptyList()
        val sem = Semaphore(48)
        coroutineScope {
            (1..254).map { lastOctet ->
                async {
                    sem.withPermit {
                        val ip = "$prefix.$lastOctet"
                        val st = fetchStatus(ip, timeoutMs = 450).getOrNull()
                        if (st != null && st.fw.contains("TomOne", ignoreCase = true)) {
                            DiscoveredDevice(ip = ip, fw = st.fw, batPct = st.batPct)
                        } else null
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    @Suppress("DEPRECATION")
    private fun detectLanPrefix(context: Context): String? {
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val host = addr.hostAddress ?: continue
                        if (host.startsWith("192.168.") || host.startsWith("10.") || host.startsWith("172.")) {
                            val parts = host.split('.')
                            if (parts.size == 4) return "${parts[0]}.${parts[1]}.${parts[2]}"
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val ip = wm?.connectionInfo?.ipAddress ?: 0
            if (ip != 0) "${ip and 0xFF}.${(ip shr 8) and 0xFF}.${(ip shr 16) and 0xFF}" else null
        } catch (_: Exception) {
            null
        }
    }
}
