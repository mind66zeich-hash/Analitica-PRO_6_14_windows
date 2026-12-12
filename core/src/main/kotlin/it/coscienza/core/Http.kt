package it.coscienza.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Intestazioni con nomi in minuscolo. */
class HttpResponse(val code: Int, val body: String, val headers: Map<String, String>)

interface HttpTransport {
    /** Lancia IOException per errori di rete e timeout; i codici HTTP di errore tornano come risposta normale. */
    suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?, timeoutMs: Int): HttpResponse
}

/** Implementazione con HttpURLConnection: identica su JVM e Android, nessuna dipendenza esterna. */
class JavaHttpTransport(private val maxBodyBytes: Int = 8 * 1024 * 1024) : HttpTransport {

    override suspend fun request(
        method: String, url: String, headers: Map<String, String>, body: String?, timeoutMs: Int
    ): HttpResponse = withContext(Dispatchers.IO) {
        var current = url
        var redirects = 0
        while (true) {
            val conn = URL(current).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = method
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.instanceFollowRedirects = false
                for ((k, v) in headers) conn.setRequestProperty(k, v)
                if (body != null) {
                    conn.doOutput = true
                    conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
                val code = conn.responseCode
                if (code in intArrayOf(301, 302, 303, 307, 308) && redirects < 4) {
                    val location = conn.getHeaderField("Location")
                    if (location != null) {
                        current = URL(URL(current), location).toString()
                        redirects++
                        continue
                    }
                }
                val stream = if (code >= 400) conn.errorStream else conn.inputStream
                val text = if (stream == null) "" else readLimited(stream)
                val hdrs = HashMap<String, String>()
                for ((k, v) in conn.headerFields) {
                    if (k != null && v != null && v.isNotEmpty()) hdrs[k.lowercase()] = v[0]
                }
                return@withContext HttpResponse(code, text, hdrs)
            } finally {
                conn.disconnect()
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException("unreachable")
    }

    private fun readLimited(stream: java.io.InputStream): String {
        stream.use { s ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = s.read(buf)
                if (n < 0) break
                if (out.size() + n > maxBodyBytes) throw java.io.IOException("Risposta troppo grande")
                out.write(buf, 0, n)
            }
            return String(out.toByteArray(), Charsets.UTF_8)
        }
    }
}
