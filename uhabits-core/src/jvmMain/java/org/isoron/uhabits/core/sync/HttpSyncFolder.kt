package org.isoron.uhabits.core.sync

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The sync files kept on the user's own server instead of in a shared folder.
 *
 * A round reads every device's file, so each one is kept in [cacheDir] and only downloaded again
 * when the server has a newer version.
 */
class HttpSyncFolder(address: String, password: String, cacheDir: File) : SyncFolder {
    private val base = checkAddress(address)
    private val authorization = "Basic " + Base64.getEncoder().encodeToString("sync:$password".toByteArray())
    private val cache = File(cacheDir, SyncEngine.hash(base)).apply { mkdirs() }

    /** Versions of the files, from the last listing. */
    private var versions: Map<String, Long> = emptyMap()

    override fun listFiles(): List<String> {
        val listing = request("GET", "/sync/files").body.toString(Charsets.UTF_8)
        versions = listing.lineSequence().filter { it.isNotBlank() }.associate {
            val fields = it.split('\t')
            fields[0] to fields[1].toLong()
        }
        return versions.keys.toList()
    }

    override fun lastModified(name: String): Long? = versions[name]

    override fun read(name: String): String? = try {
        val content = File(cache, name)
        val version = File(cache, "$name.version")
        val wanted = versions[name]
        val current = wanted != null && content.isFile && version.isFile && version.readText() == wanted.toString()
        val bytes = if (current) {
            content.readBytes()
        } else {
            val reply = request("GET", "/sync/files/${encode(name)}")
            version.delete()
            content.writeBytes(reply.body)
            reply.modified?.let { version.writeText(it) }
            reply.body
        }
        GZIPInputStream(bytes.inputStream()).use { it.readBytes().toString(Charsets.UTF_8) }
    } catch (e: IOException) {
        File(cache, "$name.version").delete()
        null
    }

    override fun write(name: String, text: String) {
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        // Forget the cached copy first, so that reading back asks the server what it really has.
        File(cache, "$name.version").delete()
        val reply = request("PUT", "/sync/files/${encode(name)}", bytes.toByteArray())
        versions = versions + (name to reply.body.toString(Charsets.UTF_8).trim().toLong())
    }

    private class Reply(val body: ByteArray, val modified: String?)

    private fun request(method: String, path: String, body: ByteArray? = null): Reply {
        val connection = URI(base + path).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = CONNECT_TIMEOUT
            connection.readTimeout = READ_TIMEOUT
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Authorization", authorization)
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.setRequestProperty("Content-Type", "application/octet-stream")
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            if (status == HttpURLConnection.HTTP_UNAUTHORIZED) throw IOException("The server refused the password")
            if (status != HttpURLConnection.HTTP_OK) throw IOException("The server answered $status")
            val bytes = connection.inputStream.use { it.readBytes() }
            return Reply(bytes, connection.getHeaderField("X-Modified"))
        } finally {
            connection.disconnect()
        }
    }

    private fun encode(name: String) = URLEncoder.encode(name, "UTF-8").replace("+", "%20")

    companion object {
        private const val CONNECT_TIMEOUT = 15_000

        /** Long enough for a server that was asleep to start. */
        private const val READ_TIMEOUT = 60_000

        /**
         * The address without a trailing slash. The password travels with every request, so only
         * https is accepted, except for a server on the same computer.
         */
        fun checkAddress(address: String): String {
            val trimmed = address.trim().trimEnd('/')
            val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
            val uri = runCatching { URI(withScheme) }.getOrNull()
            val local = uri?.host in setOf("localhost", "127.0.0.1")
            require(uri?.host != null && (uri.scheme == "https" || (uri.scheme == "http" && local))) {
                "The server address must start with https://"
            }
            return withScheme
        }
    }
}
