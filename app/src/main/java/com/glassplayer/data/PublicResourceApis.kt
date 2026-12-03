package com.glassplayer.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 资源搜索的数据来源，界面上用来区分结果出处；home 是长按来源名时打开的官网。 */
enum class ResourceSource(val label: String, val home: String) {
    MIPAN("觅盘", "https://www.mipan.so"),
    GUGESO("谷哥搜", "https://gugeso.com"),
    KKSO("KK搜", "https://kkso.net"),
    PANPANSOU("盘盘搜", "https://panpansou.com"),
    PANSOUDE("Pansou.de", "https://pansou.de"),
    ZHONGCHUANG("中创盘搜", "https://www.zhongchuangwl.com"),
    PANPANSOU_CN("盘盘搜CN", "http://panpansou.cn"),
    QUANPAN("全盘搜", "https://quanpan.xyz"),
    GETHING("Gething", "http://gething.cn"),
    PSOU("Psou", "https://www.psou.cc"),
}

/**
 * 四个公开分享站的接口封装：
 * - 谷哥搜 / KK网盘搜 / 盘盘搜：GET /api/other/web_search（SSE），返回的是加密路径，
 *   再调谷哥搜 /api/other/decrypt_urls 批量解密成 pan.quark.cn 链接。
 * - Pansou.de：POST /api/v1/search/stream（NDJSON），直接返回真实链接。
 */
object PublicResourceApis {

    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    fun search(source: ResourceSource, keyword: String): List<ResourceLink> = when (source) {
        ResourceSource.MIPAN -> MipanApi.search(keyword).links
        ResourceSource.GUGESO -> searchSite("https://gugeso.com", source.label, keyword)
        ResourceSource.KKSO -> searchSite("https://kkso.net", source.label, keyword)
        ResourceSource.PANPANSOU -> searchSite("https://panpansou.com", source.label, keyword)
        ResourceSource.PANSOUDE -> searchPansouDe(source.label, keyword)
        ResourceSource.ZHONGCHUANG -> searchZhongchuang(source.label, keyword)
        // 这两个站只有 http 能通（https 返回 503），前端同为 pansou-front：
        // 搜索给的是加密串，解密走 POST /api/other/save_url
        ResourceSource.PANPANSOU_CN -> searchPansouFront("http://panpansou.cn", source.label, keyword)
        ResourceSource.GETHING -> searchPansouFront("http://gething.cn", source.label, keyword)
        ResourceSource.QUANPAN -> searchQuanpan(source.label, keyword)
        ResourceSource.PSOU -> searchPsou(source.label, keyword)
    }

    /** 三个同源站点同时有「本地搜」和「全网搜」。网站默认展示本地搜，质量明显更高。 */
    private fun searchSite(host: String, site: String, keyword: String): List<ResourceLink> {
        // 本地搜（HTML）和全网搜（SSE）互相独立，并行跑，慢的那路不再拖住快的
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        val localFuture = pool.submit(java.util.concurrent.Callable {
            runCatching { searchLocalHtml(host, site, keyword) }.getOrElse { emptyList() }
        })
        val remoteFuture = pool.submit(java.util.concurrent.Callable {
            runCatching { searchSse(host, site, keyword) }.getOrElse { emptyList() }
        })
        return try {
            (localFuture.get() + remoteFuture.get()).distinctBy { it.url }
        } finally {
            pool.shutdown()
        }
    }

    /**
     * 解析站点服务端渲染的「本地搜」结果页：/s/<关键词>.html。
     * 页面里每条资源都有一个 copyText($event,'标题','链接','提取码') 调用，直接正则提取。
     */
    private fun searchLocalHtml(host: String, site: String, keyword: String): List<ResourceLink> {
        val url = "$host/s/${URLEncoder.encode(keyword, "UTF-8")}.html"
        val conn = open(url, "GET")
        conn.setRequestProperty("Accept", "text/html,application/xhtml+xml")
        conn.setRequestProperty("Referer", "$host/")
        val html = try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            runCatching { conn.disconnect() }
        }
        if (html.isBlank()) return emptyList()

        val out = ArrayList<ResourceLink>()
        val regex = Regex("""copyText\([^,]*,'(.*?)','(https?://[^']+)','([^']*)'\)""", RegexOption.DOT_MATCHES_ALL)
        regex.findAll(html).forEach { m ->
            val title = unescapeHtml(m.groupValues[1]).replace("\\/", "/")
            val rawUrl = unescapeHtml(m.groupValues[2]).replace("\\/", "/")
            if (!rawUrl.startsWith("http")) return@forEach
            val type = typeFromUrl(rawUrl)
            if (type != "quark") return@forEach
            val start = m.range.first
            val blockStart = maxOf(
                html.lastIndexOf("<div class=\"g-result-item\"", start),
                html.lastIndexOf("<div class=\"item\"", start),
                start - 2000,
            )
            val block = html.substring(maxOf(blockStart, 0), start)
            val date = Regex("""data-date=["']([^"']+)["']""").findAll(block).lastOrNull()?.groupValues?.get(1)
                ?: Regex("""class=["']type time["']>([^<]+)""").findAll(block).lastOrNull()?.groupValues?.get(1)
                ?: ""
            var password = unescapeHtml(m.groupValues[3])
            if (password.isBlank()) {
                Regex("""[?&]pwd=([A-Za-z0-9]+)""").find(rawUrl)?.let { password = it.groupValues[1] }
            }
            out += ResourceLink(
                type = type,
                url = rawUrl,
                password = password,
                note = title.ifBlank { "未命名资源" },
                datetime = date,
                source = "本地资源",
                site = site,
            )
        }
        return out.distinctBy { it.url }
    }

    private fun typeFromUrl(url: String): String = when {
        url.contains("pan.quark.cn") -> "quark"
        url.contains("pan.baidu.com") -> "baidu"
        url.contains("aliyundrive.com") || url.contains("alipan.com") -> "aliyun"
        url.contains("cloud.189.cn") -> "tianyi"
        url.contains("xunlei.com") -> "xunlei"
        url.contains("123pan.com") -> "123"
        url.contains("115.com") -> "115"
        else -> "quark"
    }

    private fun unescapeHtml(s: String): String {
        var out = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
            .replace("\u00A0", " ").replace("\u3000", " ")
        Regex("""&#(\d+);""").findAll(out).forEach { m ->
            out = out.replace(m.value, m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: m.value)
        }
        return out.trim()
    }

    private fun searchSse(host: String, site: String, keyword: String): List<ResourceLink> {
        val url = "$host/api/other/web_search?title=${URLEncoder.encode(keyword, "UTF-8")}" +
            "&is_type=0&is_show=0&batch=1"
        val conn = open(url, "GET")
        conn.setRequestProperty("Accept", "text/event-stream")
        conn.setRequestProperty("Referer", "$host/")

        val raw = ArrayList<RawItem>()
        try {
            conn.inputStream.bufferedReader().use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    val payload = line.removePrefix("data:").trim()
                    if (payload.contains("[DONE]")) break
                    val json = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                    if (json.optString("type") == "progress" || json.optString("type") == "cache_start") continue
                    val title = json.optString("title").ifBlank { json.optString("name") }
                    val link = json.optString("url")
                    if (title.isBlank() || link.isBlank()) continue
                    if (json.has("check_valid") && !json.optBoolean("check_valid", true)) continue
                    raw += RawItem(
                        title = title,
                        url = link,
                        password = json.optString("code").ifBlank { json.optString("password") },
                        datetime = json.optString("datetime").takeIf { it.isNotBlank() } ?: nowIso(),
                        type = json.optInt("is_type", 0),
                    )
                }
            }
        } catch (_: Throwable) {
            // 流被服务端提前掐断时保留已读到的结果
        } finally {
            runCatching { conn.disconnect() }
        }

        if (raw.isEmpty()) return emptyList()
        val decryptIndexes = raw.indexOfFirst { !it.url.startsWith("http") }
        if (decryptIndexes >= 0) {
            val encrypted = raw.filter { !it.url.startsWith("http") }.map { it.url }
            val decrypted = decryptUrls(encrypted)
            var cursor = 0
            raw.forEachIndexed { index, item ->
                if (!item.url.startsWith("http")) {
                    raw[index] = item.copy(url = decrypted.getOrNull(cursor).orEmpty())
                    cursor++
                }
            }
        }
        return raw.mapNotNull { item ->
            if (!item.url.startsWith("http")) return@mapNotNull null
            ResourceLink(
                type = panType(item.type),
                url = item.url,
                password = item.password,
                note = item.title,
                datetime = item.datetime,
                source = "sse",
                site = site,
            )
        }
    }

    private fun decryptUrls(encrypted: List<String>): List<String?> {
        if (encrypted.isEmpty()) return emptyList()
        val out = ArrayList<String?>()
        encrypted.chunked(50).forEach { batch ->
            // 文档明确要求表单编码 + 重复的 urls[] 字段；JSON 在部分部署会返回 400。
            val body = batch.joinToString("&") {
                "urls%5B%5D=" + URLEncoder.encode(it, "UTF-8")
            }
            val conn = open("https://gugeso.com/api/other/decrypt_urls", "POST")
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
            conn.setRequestProperty("Referer", "https://gugeso.com/")
            conn.doOutput = true
            val parsed = try {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val text = conn.inputStream.bufferedReader().use(BufferedReader::readText)
                JSONObject(text).optJSONObject("data")?.optJSONArray("urls")
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { conn.disconnect() }
            }
            if (parsed == null) {
                repeat(batch.size) { out.add(null) }
            } else {
                for (i in batch.indices) out.add(parsed.optString(i).takeIf { it.isNotBlank() })
            }
        }
        return out
    }

    private fun searchPansouDe(site: String, keyword: String): List<ResourceLink> {
        val body = JSONObject()
            .put("keyword", keyword)
            .put("platform", "quark")
            .put("maxResults", 100)
            .toString()
        val conn = open("https://pansou.de/api/v1/search/stream", "POST")
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        conn.doOutput = true
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

        val out = ArrayList<ResourceLink>()
        try {
            conn.inputStream.bufferedReader().use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    val json = runCatching { JSONObject(line) }.getOrNull() ?: continue
                    val event = json.optString("event")
                    if (event == "done") break
                    if (event != "candidate") continue
                    val results = json.optJSONArray("results") ?: continue
                    for (i in 0 until results.length()) {
                        val item = results.optJSONObject(i) ?: continue
                        val url = item.optString("url")
                        if (!url.startsWith("http")) continue
                        if (out.size >= 100) break
                        out += ResourceLink(
                            type = "quark",
                            url = url,
                            password = item.optString("password"),
                            note = item.optString("title").ifBlank { "未命名资源" },
                            datetime = item.optString("datetime").takeIf { it.isNotBlank() } ?: nowIso(),
                            source = item.optString("source"),
                            site = site,
                        )
                    }
                }
            }
        } catch (_: Throwable) {
            // 流中断时保留已拿到的候选
        } finally {
            runCatching { conn.disconnect() }
        }
        return out
    }

    // ===== 中创盘搜（zhongchuangwl）：一个 GET 直接拿到带真实夸克链接的 HTML 片段 =====
    private fun searchZhongchuang(site: String, keyword: String): List<ResourceLink> {
        val url = "https://api.699337.xyz:9443/api/zyk_pan.php?kw=" +
            URLEncoder.encode(keyword, "UTF-8") + "&type=quark"
        val conn = open(url, "GET")
        conn.setRequestProperty("Accept", "*/*")
        conn.setRequestProperty("Referer", "https://www.zhongchuangwl.com/")
        val raw = try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            runCatching { conn.disconnect() }
        }
        if (raw.isBlank()) return emptyList()
        // 返回体是 JS 字符串字面量（标题还是 \uXXXX 转义），先还原再按 <h2><a href="…">标题</a> 提取
        var text = raw.replace("\\/", "/").replace("\\\"", "\"")
            .replace("\\n", "\n").replace("\\t", " ").replace("\\r", "")
        text = Regex("""\\u([0-9a-fA-F]{4})""").replace(text) { m ->
            m.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: m.value
        }
        val regex = Regex(
            """<h2[^>]*>\s*<a[^>]*href="(https?://pan\.quark\.cn/s/[A-Za-z0-9]+)"[^>]*>(.*?)</a>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        val out = ArrayList<ResourceLink>()
        regex.findAll(text).forEach { m ->
            val link = m.groupValues[1]
            val title = unescapeHtml(m.groupValues[2].replace(Regex("<[^>]+>"), "")).trim()
            out += ResourceLink(
                type = "quark",
                url = link,
                password = Regex("""[?&]pwd=([A-Za-z0-9]+)""").find(link)?.groupValues?.get(1).orEmpty(),
                note = title.ifBlank { "未命名资源" },
                datetime = nowIso(),
                source = "站内搜",
                site = site,
            )
        }
        return out.distinctBy { it.url }
    }

    // ===== pansou-front 家族（panpansou.cn / gething.cn）：加密串 + save_url 解密 =====
    private fun searchPansouFront(host: String, site: String, keyword: String): List<ResourceLink> {
        val enc = URLEncoder.encode(keyword, "UTF-8")
        val pending = LinkedHashMap<String, PendingItem>()

        runCatching {
            val conn = open("$host/api/other/web_search?title=$enc&is_type=0&is_show=0&batch=1", "GET")
            conn.setRequestProperty("Accept", "text/event-stream")
            conn.setRequestProperty("Referer", "$host/")
            try {
                conn.inputStream.bufferedReader().use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (!line.startsWith("data:")) continue
                        val payload = line.removePrefix("data:").trim()
                        if (payload.contains("[DONE]")) break
                        val json = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                        val title = json.optString("title")
                        val link = json.optString("url")
                        if (title.isBlank() || link.isBlank()) continue
                        // 站点自检已判定失效的直接丢掉
                        if (json.optString("verification_status") == "failed") continue
                        pending[link] = PendingItem(
                            title = title,
                            url = link,
                            password = json.optString("code"),
                            datetime = json.optString("datetime"),
                        )
                    }
                }
            } finally {
                runCatching { conn.disconnect() }
            }
        }

        runCatching {
            val conn = open("$host/api/other/local_search_check?title=$enc", "GET")
            conn.setRequestProperty("Referer", "$host/")
            val text = try {
                conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                runCatching { conn.disconnect() }
            }
            val arr = JSONObject(text).optJSONObject("data")?.optJSONArray("items") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val link = item.optString("url")
                val title = item.optString("title")
                if (link.isBlank() || title.isBlank()) continue
                if (pending.containsKey(link)) continue
                pending[link] = PendingItem(
                    title = title,
                    url = link,
                    password = item.optString("code"),
                    datetime = item.optString("datetime"),
                )
            }
        }

        if (pending.isEmpty()) return emptyList()
        val resolved = parallelResolve(pending.values.take(80).toList(), threads = 8) { item ->
            val plain = if (item.url.startsWith("http")) item.url else decryptPansouFront(host, item.url)
            if (plain.isNullOrBlank() || !plain.contains("pan.quark.cn", true)) return@parallelResolve null
            ResourceLink(
                type = "quark",
                url = plain,
                password = item.password,
                note = item.title,
                datetime = item.datetime.replace(" ", "T").ifBlank { nowIso() },
                source = "本地+全网",
                site = site,
            )
        }
        return resolved.distinctBy { it.url }
    }

    /** 前端实现就是 POST /api/other/save_url，body 里的 url 还要再 encodeURIComponent 一次。 */
    private fun decryptPansouFront(host: String, encrypted: String): String? {
        val body = JSONObject()
            .put("url", URLEncoder.encode(encrypted, "UTF-8"))
            .put("title", "")
            .toString()
        val conn = open("$host/api/other/save_url", "POST")
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        conn.setRequestProperty("Referer", "$host/")
        conn.doOutput = true
        return try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val text = conn.inputStream.bufferedReader().use(BufferedReader::readText)
            val json = JSONObject(text)
            if (json.optInt("code") != 200) return null
            json.optJSONObject("data")?.optString("url")?.takeIf { it.startsWith("http") }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    // ===== 全盘搜（quanpan.xyz）：取 X-QP-K token 后 POST /api/search =====
    private fun searchQuanpan(site: String, keyword: String): List<ResourceLink> {
        val tokenConn = open("https://quanpan.xyz/api/auth/token", "GET")
        tokenConn.setRequestProperty("Referer", "https://quanpan.xyz/")
        val token = try {
            val text = tokenConn.inputStream.bufferedReader().use { it.readText() }
            JSONObject(text).optJSONObject("data")?.optString("token").orEmpty()
        } catch (_: Throwable) {
            ""
        } finally {
            runCatching { tokenConn.disconnect() }
        }
        if (token.isBlank()) error("全盘搜取 token 失败")

        val body = JSONObject()
            .put("kw", keyword)
            .put("res", "merge")
            .put("src", "all")
            .put("cloud_types", JSONArray().put("quark"))
            .toString()
        val conn = open("https://quanpan.xyz/api/search", "POST")
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        conn.setRequestProperty("X-QP-K", token)
        conn.setRequestProperty("Referer", "https://quanpan.xyz/")
        conn.doOutput = true
        val text = try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            conn.inputStream.bufferedReader().use(BufferedReader::readText)
        } finally {
            runCatching { conn.disconnect() }
        }
        val quark = JSONObject(text).optJSONObject("data")
            ?.optJSONObject("merged_by_type")?.optJSONArray("quark") ?: return emptyList()
        val out = ArrayList<ResourceLink>()
        for (i in 0 until quark.length()) {
            val item = quark.optJSONObject(i) ?: continue
            val link = item.optString("url")
            if (!link.contains("pan.quark.cn", true)) continue
            out += ResourceLink(
                type = "quark",
                url = link,
                password = item.optString("password"),
                note = item.optString("note").ifBlank {
                    item.optString("title").ifBlank { "未命名资源" }
                },
                datetime = item.optString("datetime").ifBlank { nowIso() },
                source = item.optString("source").ifBlank { "站内搜" },
                site = site,
            )
        }
        return out.distinctBy { it.url }
    }

    // ===== Psou（psou.cc）：search_start → search_poll → 逐条 extract，extract 成功即视为有效 =====
    private fun searchPsou(site: String, keyword: String): List<ResourceLink> {
        val sid = postForm("https://www.psou.cc/api/front/search_start", mapOf("title" to keyword))
            ?.optJSONObject("data")?.optString("sid").orEmpty()
        if (sid.isBlank()) error("Psou 建搜索任务失败")

        // 轮询到 done 为止（实测一次搜索 300-600 条，8 轮×900ms 只能抓到零头）。
        // 前几轮 sleep 短一点让首屏快出结果；抓不到新东西且仍未 done 时逐步放宽间隔。
        val items = ArrayList<JSONObject>()
        val seen = HashSet<String>()
        var lastCount = -1
        var idleRounds = 0
        for (round in 0 until 24) {
            val poll = if (round == 0) {
                Thread.sleep(400)
                postForm("https://www.psou.cc/api/front/search_poll", mapOf("sid" to sid))
            } else {
                Thread.sleep(if (items.size == lastCount) 900L else 500L)
                postForm("https://www.psou.cc/api/front/search_poll", mapOf("sid" to sid))
            }?.optJSONObject("data")
            if (poll != null) {
                val arr = poll.optJSONArray("items")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val key = obj.optString("url")
                        if (seen.add(key)) items += obj
                    }
                }
                if (poll.optBoolean("done")) break
            }
            // 连续 4 轮没新数据也没 done，就当服务端卡住，尽早收工
            idleRounds = if (items.size == lastCount) idleRounds + 1 else 0
            lastCount = items.size
            if (idleRounds >= 4) break
        }
        if (items.isEmpty()) return emptyList()

        // is_type=0 才是夸克（实测 1=阿里 2=百度 4=UC），别的盘 extract 也过不了夸克校验，
        // 直接跳过，省掉一半以上的 extract 请求 —— 这是最大的提速点。
        // 同标题的候选只 extract 一条（原站同一部剧几百条里标题高度重复），
        // 解出来失效再退回下一条由后续轮次补。
        val quarkItems = items.filter { it.optInt("is_type", 0) == 0 }
        val picked = quarkItems
            .distinctBy { it.optString("title").trim().lowercase() to it.optString("url") }
            .take(120)
        val resolved = parallelResolve(picked, threads = 8) { item ->
            val encUrl = item.optString("url")
            if (encUrl.isBlank()) return@parallelResolve null
            val resp = postForm(
                "https://www.psou.cc/api/front/extract",
                mapOf(
                    "url" to encUrl,
                    "title" to item.optString("title"),
                    "code" to item.optString("code"),
                    "source_id" to item.optString("source_id", "0"),
                ),
            ) ?: return@parallelResolve null
            // extract 是服务端回源校验，失败即代表这条分享已经不存在
            val plain = resp.optJSONObject("data")?.optString("url").orEmpty()
            if (!plain.contains("pan.quark.cn", true)) return@parallelResolve null
            ResourceLink(
                type = "quark",
                url = plain,
                password = item.optString("code"),
                note = item.optString("title").ifBlank { "未命名资源" },
                datetime = item.optString("datetime").replace(" ", "T").ifBlank { nowIso() },
                source = item.optString("source").ifBlank { "站内搜" },
                site = site,
            )
        }
        return resolved.distinctBy { it.url }
    }

    private fun postForm(url: String, params: Map<String, String>): JSONObject? {
        val body = params.entries.joinToString("&") { (k, v) ->
            URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
        }
        val conn = open(url, "POST")
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
        conn.setRequestProperty("Referer", "https://www.psou.cc/")
        conn.doOutput = true
        return try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            JSONObject(conn.inputStream.bufferedReader().use(BufferedReader::readText))
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    /** 小并发跑逐条解密/提取，避免逐条串行把搜索拖成十几秒。 */
    private fun <T> parallelResolve(
        items: List<T>,
        threads: Int = 4,
        block: (T) -> ResourceLink?,
    ): List<ResourceLink> {
        if (items.isEmpty()) return emptyList()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(threads)
        return try {
            pool.invokeAll(items.map { item -> java.util.concurrent.Callable { block(item) } })
                .mapNotNull { future -> runCatching { future.get() }.getOrNull() }
        } finally {
            pool.shutdown()
        }
    }

    private data class PendingItem(
        val title: String,
        val url: String,
        val password: String,
        val datetime: String,
    )

    private data class RawItem(
        val title: String,
        val url: String,
        val password: String,
        val datetime: String,
        val type: Int,
    )

    private fun panType(type: Int): String = when (type) {
        1 -> "baidu"
        2 -> "xunlei"
        3 -> "uc"
        else -> "quark"
    }

    private fun nowIso(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date())

    private fun open(url: String, method: String): HttpURLConnection {
        val conn = (java.net.URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            // 握手给足余量；读超时收紧到 12s：SSE 流/解密接口慢成砖时宁可早失败重试，
            // 也不让单条请求把整个搜索拖住
            connectTimeout = 8_000
            readTimeout = 12_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", "application/json, text/event-stream")
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
        }
        return conn
    }
}
