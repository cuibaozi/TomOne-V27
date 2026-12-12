package com.tomone.companion.cast

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class ResolvedVideo(
    val streamUrl: String,
    val title: String,
    val headers: Map<String, String>,
    val sourceLabel: String = "",
    val backupUrls: List<String> = emptyList(),
)

/**
 * 纯手机端在线视频解析器：
 *  1. B站全格式支持：分享文案（含标题+链接）、b23.tv 短链、bilibili.com / m.bilibili.com 链接、裸 BV 号 / av 号、分 P (?p=2)
 *     自动调用公开 html5 MP4 接口提取音画合一 360P/480P 直链并携带 Referer，零电脑依赖、极速低流量！
 *  2. 任意 HTTP/HTTPS 直链视频（.mp4 / .mov / .mkv / .webm / .m3u8）。
 */
object OnlineVideoResolver {
    const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; OnePlus 11) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val B23_REGEX = Regex("""https?://(?:www\.)?b23\.tv/[0-9A-Za-z]+""")
    private val BVID_REGEX = Regex("""BV[0-9A-Za-z]{10}""")
    private val AVID_URL_REGEX = Regex("""bilibili\.com/video/av(\d+)""", RegexOption.IGNORE_CASE)
    private val AVID_BARE_REGEX = Regex("""^\s*av(\d+)\s*$""", RegexOption.IGNORE_CASE)
    private val PAGE_REGEX = Regex("""[?&]p=(\d+)""")
    private val HTTP_URL_REGEX = Regex("""https?://[^\s"'<>]+""")

    fun resolve(rawInput: String, track: (HttpURLConnection?) -> Unit = {}): ResolvedVideo {
        val text = rawInput.trim()
        if (text.isEmpty()) {
            throw IllegalArgumentException("请输入 MP4/M3U8 直链，或直接粘贴 B站分享链接 / BV号")
        }

        // 1. Expand b23.tv short link if present (handles full Bilibili App share text!)
        var working = text
        val b23Match = B23_REGEX.find(text)
        if (b23Match != null) {
            val expanded = expandRedirectUrl(b23Match.value, track)
            if (expanded.isNotBlank()) {
                working = "$working $expanded"
            }
        }

        // 2. Check for Bilibili BV ID or av ID
        val bvid = BVID_REGEX.find(working)?.value
        val avid = if (bvid == null) {
            AVID_URL_REGEX.find(working)?.groupValues?.getOrNull(1)
                ?: AVID_BARE_REGEX.find(text)?.groupValues?.getOrNull(1)
        } else null
        val pageNum = PAGE_REGEX.find(working)?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceAtLeast(1) ?: 1

        if (bvid != null || avid != null) {
            return resolveBilibili(bvid, avid, pageNum, track)
        }

        // 3. Direct HTTP/HTTPS stream URL (extract URL even if pasted with surrounding text)
        val url = HTTP_URL_REGEX.find(working)?.value
            ?: throw IllegalArgumentException("未识别到有效链接，支持粘贴 B站分享链接/BV号 或 http(s):// MP4/M3U8 直链")

        val lower = url.lowercase()
        when {
            lower.contains("douyin.com") || lower.contains("iesdouyin.com") ->
                throw IllegalArgumentException("抖音分享链接为网页格式暂不支持直解，可先保存到手机相册再用「本地视频投屏」")
            lower.contains("xiaohongshu.com") || lower.contains("xhslink.com") ->
                throw IllegalArgumentException("小红书分享链接为网页格式暂不支持直解，可先保存视频再用「本地视频投屏」")
            lower.contains("youtube.com/watch") || lower.contains("youtu.be/") ->
                throw IllegalArgumentException("YouTube 网页链接需经电脑脚本解析，手机端目前支持 B站链接/BV号 与直链 MP4/M3U8")
            lower.contains("bilibili.com/bangumi") ->
                throw IllegalArgumentException("B站番剧/电影受版权接口限制，请粘贴普通 UP 主视频（BV号）链接")
        }

        val label = url.substringAfterLast('/').substringBefore('?').ifBlank { "在线视频流" }
        val headers = mutableMapOf("User-Agent" to MOBILE_UA)
        if (lower.contains("bilivideo.") || lower.contains("hdslb.com") || lower.contains("bilibili.com")) {
            headers["Referer"] = "https://www.bilibili.com/"
        }
        return ResolvedVideo(
            streamUrl = url,
            title = label,
            headers = headers,
            sourceLabel = "网络直链",
        )
    }

    private fun resolveBilibili(bvid: String?, avid: String?, page: Int, track: (HttpURLConnection?) -> Unit): ResolvedVideo {
        val viewQuery = if (bvid != null) "bvid=$bvid" else "aid=$avid"
        val viewJson = fetchJson("https://api.bilibili.com/x/web-interface/view?$viewQuery", track)
        val viewCode = viewJson.optInt("code", -1)
        if (viewCode != 0) {
            val msg = viewJson.optString("message", "稿件不可见或已失效")
            throw IllegalStateException("B站视频信息获取失败：$msg ($viewCode)")
        }
        val data = viewJson.optJSONObject("data")
            ?: throw IllegalStateException("B站视频信息为空")

        val realBvid = data.optString("bvid", bvid.orEmpty())
        val rawTitle = data.optString("title", realBvid).trim()
        var cid = data.optLong("cid", 0L)
        var title = rawTitle

        val pages = data.optJSONArray("pages")
        if (pages != null && pages.length() > 0) {
            val idx = (page - 1).coerceIn(0, pages.length() - 1)
            val pObj = pages.optJSONObject(idx)
            if (pObj != null) {
                val pCid = pObj.optLong("cid", 0L)
                if (pCid > 0L) cid = pCid
                if (pages.length() > 1) {
                    val part = pObj.optString("part", "").trim()
                    title = if (part.isNotEmpty()) "P$page $part · $rawTitle" else "P$page $rawTitle"
                }
            }
        }
        if (realBvid.isEmpty() || cid <= 0L) {
            throw IllegalStateException("无法获取该 B站视频的播放轨道 (cid)")
        }

        // Request muxed MP4 (audio+video in one stream) via platform=html5 (no WBI/login required, ~380kbps ideal for 256x128!)
        val candidates = listOf(
            "https://api.bilibili.com/x/player/playurl?bvid=$realBvid&cid=$cid&qn=32&fnval=1&platform=html5&high_quality=1",
            "https://api.bilibili.com/x/player/playurl?bvid=$realBvid&cid=$cid&qn=16&fnval=1&platform=html5",
        )
        var streamUrl = ""
        val backups = mutableListOf<String>()
        var lastErr = ""

        for (apiUrl in candidates) {
            try {
                val pJson = fetchJson(apiUrl, track)
                if (pJson.optInt("code", -1) != 0) {
                    lastErr = pJson.optString("message", "playurl error")
                    continue
                }
                val durl = pJson.optJSONObject("data")?.optJSONArray("durl")
                if (durl != null && durl.length() > 0) {
                    val first = durl.optJSONObject(0)
                    val u = first?.optString("url", "").orEmpty()
                    if (u.startsWith("http")) {
                        streamUrl = u
                        val bArr = first?.optJSONArray("backup_url")
                        if (bArr != null) {
                            for (i in 0 until bArr.length()) {
                                val bu = bArr.optString(i, "")
                                if (bu.startsWith("http")) backups.add(bu)
                            }
                        }
                        break
                    }
                }
            } catch (e: Exception) {
                lastErr = e.message ?: "网络请求失败"
            }
        }

        if (streamUrl.isEmpty()) {
            throw IllegalStateException("未能解析 B站直链${if (lastErr.isNotBlank()) "（$lastErr）" else ""}，可能为大会员/版权受限视频")
        }

        return ResolvedVideo(
            streamUrl = streamUrl,
            title = title,
            headers = mapOf(
                "User-Agent" to MOBILE_UA,
                "Referer" to "https://www.bilibili.com/",
            ),
            sourceLabel = "B站 $realBvid",
            backupUrls = backups,
        )
    }

    private fun expandRedirectUrl(shortUrl: String, track: (HttpURLConnection?) -> Unit): String {
        var current = shortUrl
        repeat(4) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = 6000
                    readTimeout = 6000
                    setRequestProperty("User-Agent", MOBILE_UA)
                    setRequestProperty("Connection", "close")
                }
                track(conn)
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (loc.isEmpty()) return current
                    current = if (loc.startsWith("http")) loc else URL(URL(current), loc).toString()
                    if (BVID_REGEX.containsMatchIn(current)) return current
                } else {
                    return current
                }
            } catch (_: Exception) {
                return current
            } finally {
                track(null)
                conn?.disconnect()
            }
        }
        return current
    }

    private fun fetchJson(urlStr: String, track: (HttpURLConnection?) -> Unit): JSONObject {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
                useCaches = false
                setRequestProperty("User-Agent", MOBILE_UA)
                setRequestProperty("Referer", "https://www.bilibili.com/")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Connection", "close")
            }
            track(conn)
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299 || body.isBlank()) {
                throw IllegalStateException("HTTP $code")
            }
            return JSONObject(body)
        } finally {
            track(null)
            conn?.disconnect()
        }
    }
}
