package org.isoron.uhabits.mcp

import java.net.URI
import java.net.URLDecoder
import java.sql.Connection
import java.sql.DriverManager
import java.util.Properties

/**
 * The hosted server's Postgres database. [url] is what hosts such as Neon give out
 * (`postgresql://user:password@host/name?sslmode=require`), or a `jdbc:` address.
 */
class Database(private val url: String) : AutoCloseable {
    private var shared: Connection? = null

    init {
        use { connection ->
            connection.createStatement().use {
                it.execute(
                    """
                    create table if not exists sync_files (
                        name text primary key,
                        content bytea not null,
                        modified bigint not null
                    )
                    """
                )
                it.execute(
                    """
                    create table if not exists oauth_grants (
                        token_hash text primary key,
                        kind text not null,
                        password_version text not null,
                        client_hash text not null,
                        redirect_uri text not null,
                        challenge text not null,
                        expires bigint not null
                    )
                    """
                )
            }
        }
    }

    /** Runs [block] on the connection kept open between requests, reopening it if the database closed it. */
    @Synchronized
    fun <T> use(block: (Connection) -> T): T {
        val connection = shared?.takeIf { it.isValid(3) } ?: connect().also {
            shared?.close()
            shared = it
        }
        return block(connection)
    }

    /**
     * Runs [block] while no other copy of the server is inside this function. The lock belongs to a
     * transaction on a connection of its own, which also works behind a connection pooler.
     */
    fun <T> exclusive(block: () -> T): T = connect().use { lock ->
        lock.autoCommit = false
        lock.createStatement().use { it.execute("select pg_advisory_xact_lock($LOCK_ID)") }
        val result = block()
        lock.commit()
        result
    }

    @Synchronized
    override fun close() {
        shared?.close()
        shared = null
    }

    private fun connect(): Connection {
        if (url.startsWith("jdbc:")) return DriverManager.getConnection(url)
        val uri = URI(url)
        require(uri.scheme == "postgres" || uri.scheme == "postgresql") { "DATABASE_URL must be a Postgres address" }
        val properties = Properties()
        // A pooled address shares connections between clients, so nothing may be prepared on one.
        properties["prepareThreshold"] = "0"
        uri.rawUserInfo?.let { info ->
            properties["user"] = decode(info.substringBefore(':'))
            properties["password"] = decode(info.substringAfter(':', ""))
        }
        uri.rawQuery?.split('&')?.forEach { pair ->
            val name = pair.substringBefore('=')
            // Neon adds channel_binding, which the Java driver spells differently.
            if (name == "sslmode") properties[name] = decode(pair.substringAfter('='))
        }
        val port = if (uri.port > 0) ":${uri.port}" else ""
        return DriverManager.getConnection("jdbc:postgresql://${uri.host}$port${uri.path}", properties)
    }

    private fun decode(text: String) = URLDecoder.decode(text.replace("+", "%2B"), "UTF-8")

    private companion object {
        const val LOCK_ID = 7_240_112L
    }
}
