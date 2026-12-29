package org.shiroka.bot

import android.net.Uri
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.nio.charset.StandardCharsets

internal object MarketCheck {
    fun run(dashboard: String): String {
        if (dashboard.isEmpty()) return "请先启动服务"
        var conn: HttpURLConnection? = null
        return try {
            val uri = Uri.parse(dashboard)
            val endpoint = URL("http", "127.0.0.1", uri.port, "/api/v1/plugin-market/plugins?refresh=1")
            conn = (endpoint.openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 3000
                readTimeout = 25000
                setRequestProperty("Authorization", "Bearer ${uri.getQueryParameter("token").orEmpty()}")
            }
            val status = conn.responseCode
            val body = if (status == 200) conn.inputStream else conn.errorStream
                ?: return "市场 HTTP $status"
            val data = StringBuilder()
            BufferedReader(InputStreamReader(body, StandardCharsets.UTF_8)).use { reader ->
                while (data.length < 8_000_000) {
                    val line = reader.readLine() ?: break
                    data.append(line)
                }
            }
            val result = JSONObject(data.toString())
            if (status == 200) {
                "市场刷新成功 · ${result.getJSONArray("plugins").length()} 个插件"
            } else {
                val message = result.optString("message", "")
                    .take(160)
                    .replace(Regex("(?i)token=.*"), "***")
                "市场 HTTP $status · $message"
            }
        } catch (e: Exception) {
            "市场检测失败 · ${e.javaClass.simpleName}"
        } finally {
            conn?.disconnect()
        }
    }
}
