package com.nasmusicdrop.app.data.network

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object HttpClientHelper {

    fun getText(
        urlStr: String,
        timeoutMs: Int = 9000,
        userAgent: String = "MusicDrop/1.4 (Android)",
        extraHeaders: Map<String, String> = emptyMap()
    ): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("User-Agent", userAgent)
            extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    fun getTextIfOk(
        urlStr: String,
        timeoutMs: Int = 6000,
        userAgent: String = "NASMusicDrop/1.0 (Android)"
    ): String? {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("User-Agent", userAgent)
        }
        try {
            if (conn.responseCode == 200) {
                return conn.inputStream.bufferedReader().use { it.readText() }
            }
            return null
        } finally {
            conn.disconnect()
        }
    }

    fun getJson(
        urlStr: String,
        timeoutMs: Int = 9000,
        userAgent: String = "MusicDrop/1.4 (Android)"
    ): JSONObject {
        return JSONObject(getText(urlStr, timeoutMs, userAgent))
    }

    fun followRedirects(
        startUrl: String,
        maxRedirects: Int = 6,
        timeoutMs: Int = 8000,
        userAgent: String = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
    ): String {
        var currentUrl = startUrl
        var redirects = 0
        while (redirects < maxRedirects) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", userAgent)
            }
            try {
                val status = conn.responseCode
                if (status in 300..399) {
                    val newUrl = conn.getHeaderField("Location") ?: break
                    currentUrl = newUrl
                    redirects++
                } else {
                    break
                }
            } finally {
                conn.disconnect()
            }
        }
        return currentUrl
    }
}
