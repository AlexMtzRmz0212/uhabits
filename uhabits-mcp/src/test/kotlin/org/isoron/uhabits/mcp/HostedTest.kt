package org.isoron.uhabits.mcp

import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.isoron.platform.io.JavaDatabaseOpener
import org.isoron.platform.io.migrateTo
import org.isoron.platform.io.query
import org.isoron.platform.io.setVersion
import org.isoron.uhabits.core.DATABASE_VERSION
import org.isoron.uhabits.core.database.HabitData
import org.isoron.uhabits.core.database.HabitRepository
import org.isoron.uhabits.core.sync.HttpSyncFolder
import org.isoron.uhabits.core.sync.SyncEngine
import org.isoron.uhabits.core.sync.SyncRepository
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URI
import java.net.URLEncoder
import java.nio.file.Files
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private const val PASSWORD = "a long test password"
private const val SECRET = "0123456789012345678901234567890123456789"
private const val CALLBACK = "https://claude.ai/api/mcp/auth_callback"
private const val SERVER = "server000001"

/** The hosted server against a real Postgres, over real HTTP. */
class HostedTest {
    private val postgres = EmbeddedPostgres.start()

    // The form Neon gives out, so that reading it is tested too.
    private val database = Database("postgresql://postgres:postgres@localhost:${postgres.port}/postgres?sslmode=disable")
    private val folder = PostgresSyncFolder(database)
    private val port = ServerSocket(0).use { it.localPort }
    private val base = "http://127.0.0.1:$port"
    private val cache = Files.createTempDirectory("myhabits-cache").toFile()
    private val today = HabitTools.parseDate("2026-12-20")

    private val server = embeddedServer(CIO, host = "127.0.0.1", port = port) {
        val store = HabitStore(folder, SERVER, { today }) { database.exclusive(it) }
        myHabits(HabitTools(store), Hosted(Auth(PASSWORD, SECRET, database), folder, SERVER, base))
    }

    @BeforeTest
    fun start() {
        server.start()
    }

    @AfterTest
    fun stop() {
        server.stop(0, 0)
        database.close()
        postgres.close()
        cache.deleteRecursively()
    }

    private class Reply(val status: Int, val body: String, val headers: Map<String, String>)

    private fun send(
        method: String,
        path: String,
        body: String? = null,
        type: String = "application/json",
        authorization: String? = null
    ): Reply {
        val connection = URI(base + path).toURL().openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Accept", "application/json, text/event-stream")
        authorization?.let { connection.setRequestProperty("Authorization", it) }
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", type)
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        val status = connection.responseCode
        val stream = if (status < 400) connection.inputStream else connection.errorStream
        val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
        val headers = connection.headerFields.filterKeys { it != null }
            .entries.associate { it.key.lowercase() to it.value.first() }
        return Reply(status, text, headers)
    }

    private fun form(vararg fields: Pair<String, String>) =
        fields.joinToString("&") { "${it.first}=${URLEncoder.encode(it.second, "UTF-8")}" }

    private fun json(text: String, key: String) =
        Json.parseToJsonElement(text).jsonObject.getValue(key).jsonPrimitive.content

    private fun post(path: String, vararg fields: Pair<String, String>) =
        send("POST", path, form(*fields), "application/x-www-form-urlencoded")

    private val callTool =
        """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"get_overview","arguments":{}}}"""

    private fun basic(password: String) = "Basic " + Base64.getEncoder().encodeToString("sync:$password".toByteArray())

    /** A device that syncs through the server. */
    private inner class Device(name: String) {
        val db = JavaDatabaseOpener().open(":memory:")

        init {
            db.setVersion(8)
            runBlocking {
                db.migrateTo(DATABASE_VERSION) { version ->
                    HostedTest::class.java.getResourceAsStream("/migrations/%02d.sql".format(version))!!
                        .bufferedReader().readText()
                }
            }
        }

        val sync = SyncRepository(db)
        private val engine = SyncEngine(db, sync, HttpSyncFolder(base, PASSWORD, cache.resolve(name)))

        fun sync() = engine.syncOnce()

        fun habits(): List<String> {
            val names = mutableListOf<String>()
            db.query("select name from Habits order by name") { names.add(it.getText(0)) }
            return names
        }
    }

    @Test
    fun testDevicesAndClaudeShareHabitsThroughTheServer() {
        val phone = Device("phone")
        HabitRepository(phone.db, phone.sync)
            .insert(HabitData(name = "Read", uuid = "u1", freqNum = 1, freqDen = 1))
        assertEquals(true, phone.sync().ownVerified)

        val desktop = Device("desktop")
        desktop.sync()
        assertEquals(listOf("Read"), desktop.habits())

        val store = HabitStore(folder, SERVER, { today }) { database.exclusive(it) }
        HabitTools(store).createHabit("yes_no", HabitFields(name = "Walk"))
        phone.sync()
        assertEquals(listOf("Read", "Walk"), phone.habits())
        // A second round with nothing new must not write again.
        assertEquals(false, phone.sync().wroteOwnFile)
    }

    /** Starts the real program the way a host does, with nothing but environment variables. */
    @Test
    fun testTheProgramStartsFromItsSettings() {
        val other = ServerSocket(0).use { it.localPort }
        val java = System.getProperty("java.home") + "/bin/java"
        val log = cache.resolve("server.log")
        val builder = ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), "org.isoron.uhabits.mcp.MainKt")
            .redirectErrorStream(true)
            .redirectOutput(log)
        builder.environment().putAll(
            mapOf(
                "DATABASE_URL" to "postgresql://postgres:postgres@localhost:${postgres.port}/postgres",
                "MYHABITS_PASSWORD" to PASSWORD,
                "SESSION_SECRET" to SECRET,
                "MYHABITS_HOST" to "127.0.0.1",
                "PORT" to other.toString()
            )
        )
        val process = builder.start()
        try {
            val folder = HttpSyncFolder("http://127.0.0.1:$other", PASSWORD, cache.resolve("program"))
            val deadline = System.currentTimeMillis() + 30_000
            while (runCatching { folder.listFiles() }.isFailure) {
                assertTrue(process.isAlive && System.currentTimeMillis() < deadline, log.readText())
                Thread.sleep(200)
            }
            folder.write("abc.sync.gz", "hello")
            assertEquals("hello", folder.read("abc.sync.gz"))
        } finally {
            process.destroy()
            process.waitFor()
        }
    }

    @Test
    fun testNothingAnswersWithoutSigningIn() {
        val mcp = send("POST", "/mcp", callTool)
        assertEquals(401, mcp.status)
        assertTrue("oauth-protected-resource" in mcp.headers.getValue("www-authenticate"))
        for (path in listOf("/mcp/", "//mcp", "/mcp?x=1")) assertEquals(401, send("POST", path, callTool).status, path)
        assertEquals(401, send("POST", "/mcp", callTool, authorization = "Bearer made.up").status)
        assertEquals(401, send("GET", "/sync/files").status)
        assertEquals(401, send("GET", "/sync/files", authorization = basic("wrong password")).status)
        assertEquals(200, send("GET", "/sync/files", authorization = basic(PASSWORD)).status)
    }

    @Test
    fun testServerFileAndOddNamesCannotBeWrittenFromOutside() {
        for (name in listOf("$SERVER.sync.gz", "notes.txt")) {
            val reply = send("PUT", "/sync/files/$name", "x", authorization = basic(PASSWORD))
            assertEquals(403, reply.status, name)
        }
        assertFailsWith<IllegalArgumentException> { HttpSyncFolder("http://example.com", PASSWORD, cache) }
    }

    @Test
    fun testClaudeSignsInAndGetsTokens() {
        assertEquals(200, send("GET", "/.well-known/oauth-protected-resource/mcp").status)
        assertEquals(200, send("GET", "/.well-known/oauth-authorization-server").status)
        assertEquals(400, send("POST", "/oauth/register", """{"redirect_uris":["https://evil.example/cb"]}""").status)

        val registered = send("POST", "/oauth/register", """{"redirect_uris":["$CALLBACK"]}""")
        assertEquals(201, registered.status)
        val clientId = json(registered.body, "client_id")
        val verifier = "a-code-verifier-that-is-long-enough-to-be-real"
        val fields = arrayOf(
            "client_id" to clientId,
            "redirect_uri" to CALLBACK,
            "state" to "s1",
            "code_challenge" to Auth.sha256(verifier),
            "action" to "allow"
        )
        assertEquals(401, post("/oauth/authorize", *fields, "password" to "wrong password").status)
        val allowed = post("/oauth/authorize", *fields, "password" to PASSWORD)
        assertEquals(303, allowed.status)
        val location = allowed.headers.getValue("location")
        assertTrue(location.startsWith(CALLBACK) && "state=s1" in location, location)
        val code = location.substringAfter("code=").substringBefore('&')

        val exchange = arrayOf(
            "grant_type" to "authorization_code",
            "client_id" to clientId,
            "redirect_uri" to CALLBACK,
            "code" to code,
            "code_verifier" to verifier
        )
        val tokens = post("/oauth/token", *exchange)
        assertEquals(200, tokens.status, tokens.body)
        assertEquals(400, post("/oauth/token", *exchange).status, "a code works once")

        val access = json(tokens.body, "access_token")
        val overview = send("POST", "/mcp", callTool, authorization = "Bearer $access")
        assertEquals(200, overview.status)
        assertTrue("2026-12-20" in overview.body)

        val refresh = arrayOf(
            "grant_type" to "refresh_token",
            "client_id" to clientId,
            "refresh_token" to json(tokens.body, "refresh_token")
        )
        assertEquals(200, post("/oauth/token", *refresh).status)
        assertEquals(400, post("/oauth/token", *refresh).status, "a refresh token works once")

        // After the password changes, nothing made under the old one works.
        val changed = Auth("another long password", SECRET, database)
        assertEquals(false, changed.isAccessToken(access))
    }
}
