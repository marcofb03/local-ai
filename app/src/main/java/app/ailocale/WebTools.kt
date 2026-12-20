package app.ailocale

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Lets the model pull information IN from the web. Only the search query and the page
 * addresses leave the phone; the conversation and the model stay local.
 * Search: Google (official API, if the user added a key) or DuckDuckGo (no account needed).
 */
class WebTools {
    var googleKey = ""
    var googleCx = ""

    val names = setOf("web_search", "open_page")

    fun run(name: String, argsJson: String): String = try {
        val a = if (argsJson.isBlank()) JSONObject() else JSONObject(argsJson)
        when (name) {
            "web_search" -> search(a.getString("query"))
            "open_page" -> openPage(a.getString("url"))
            else -> "unknown tool: $name"
        }
    } catch (e: Exception) { "error: ${e.message}" }

    private fun search(q: String): String {
        if (!online()) return "The phone is offline: no internet connection. Answer from your own knowledge."
        if (googleKey.isNotBlank() && googleCx.isNotBlank()) {
            try { return google(q) } catch (_: Exception) { /* daily limit or bad key: fall back */ }
        }
        return duckduckgo(q)
    }

    private fun google(q: String): String {
        val url = "https://www.googleapis.com/customsearch/v1?num=5&key=${enc(googleKey)}&cx=${enc(googleCx)}&q=${enc(q)}"
        val items = JSONObject(get(url)).optJSONArray("items") ?: return "No results."
        return (0 until items.length()).joinToString("\n\n") { i ->
            val it = items.getJSONObject(i)
            "${i + 1}. ${it.optString("title")}\n${it.optString("link")}\n${it.optString("snippet")}"
        } + "\n\n(source: Google)"
    }

    private fun duckduckgo(q: String): String {
        val html = get("https://html.duckduckgo.com/html/?q=${enc(q)}")
        val links = Regex("""<a[^>]+class="result__a"[^>]+href="([^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL).findAll(html).toList()
        val snippets = Regex("""class="result__snippet"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL).findAll(html).map { clean(it.groupValues[1]) }.toList()
        if (links.isEmpty()) return "No results."
        return links.take(5).mapIndexed { i, m ->
            var href = m.groupValues[1]
            Regex("""uddg=([^&]+)""").find(href)?.let { href = URLDecoder.decode(it.groupValues[1], "UTF-8") }
            if (href.startsWith("//")) href = "https:$href"
            "${i + 1}. ${clean(m.groupValues[2])}\n$href\n${snippets.getOrElse(i) { "" }}"
        }.joinToString("\n\n") + "\n\n(source: DuckDuckGo)"
    }

    private fun online(): Boolean = try {
        java.net.InetAddress.getByName("duckduckgo.com"); true
    } catch (_: Exception) { false }

    private fun openPage(url: String): String {
        if (!online()) return "The phone is offline: no internet connection."
        require(url.startsWith("http://") || url.startsWith("https://")) { "not a web address" }
        val html = get(url)
        val title = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).find(html)?.groupValues?.get(1)?.let(::clean) ?: ""
        val body = html
            .replace(Regex("""(?is)<(script|style|noscript|svg|header|footer|nav|form)[^>]*>.*?</\1>"""), " ")
            .replace(Regex("""(?i)<br\s*/?>|</p>|</h\d>|</li>|</div>"""), "\n")
        val text = clean(body).lines().map { it.trim() }.filter { it.length > 30 }.joinToString("\n")
        // keep it short: the model's memory (context) is small on a phone
        return "Page: $title\n$url\n\n" + text.take(5000)
    }

    private fun get(url: String): String {
        var u = url
        repeat(5) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 5000; c.readTimeout = 8000   // fail fast when offline
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) LocalAI/0.1")
            c.setRequestProperty("Accept-Language", "en,it;q=0.8")
            val code = c.responseCode
            if (code in 300..399) { u = URL(URL(u), c.getHeaderField("Location")).toString(); c.disconnect(); return@repeat }
            if (code !in 200..299) { c.disconnect(); error("HTTP $code") }
            val bytes = c.inputStream.use { it.readBytes() }.let { if (it.size > 1_500_000) it.copyOf(1_500_000) else it }
            c.disconnect()
            return String(bytes, Charsets.UTF_8)
        }
        error("too many redirects")
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun clean(html: String) = html
        .replace(Regex("<[^>]+>"), " ")
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#x27;", "'").replace("&#39;", "'")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
        .replace(Regex("[ \\t]+"), " ").replace(Regex("\\n\\s*\\n+"), "\n").trim()

    val schema: JSONArray by lazy {
        fun tool(n: String, d: String, props: Map<String, String>, req: List<String>) = JSONObject()
            .put("type", "function")
            .put("function", JSONObject().put("name", n).put("description", d).put("parameters",
                JSONObject().put("type", "object")
                    .put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, JSONObject().put("type", "string").put("description", v)) } })
                    .put("required", JSONArray(req))))
        JSONArray()
            .put(tool("web_search", "Search the web for up-to-date information (news, facts, prices, events). Returns titles, links and snippets.",
                mapOf("query" to "what to search for"), listOf("query")))
            .put(tool("open_page", "Read the text of a web page, e.g. one of the links returned by web_search.",
                mapOf("url" to "full https:// address"), listOf("url")))
    }
}
