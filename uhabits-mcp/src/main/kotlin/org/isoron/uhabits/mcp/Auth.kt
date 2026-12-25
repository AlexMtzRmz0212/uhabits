package org.isoron.uhabits.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * One person, one password. The apps send the password itself; Claude gets tokens of its own after
 * the password is typed once on the sign-in page (OAuth, ported from ProjectsTracker).
 *
 * Changing the password disconnects Claude, and so does changing [secret].
 */
class Auth(private val password: String, private val secret: String, private val database: Database) {
    class Grant(val redirectUri: String, val challenge: String)

    /** Marks tokens with the password they were made under, without giving the password away. */
    private val passwordVersion = base64(hmac("password-version", password)).take(16)

    fun isPassword(attempt: String): Boolean =
        MessageDigest.isEqual(hmac("password", attempt), hmac("password", password))

    // --- signed values: client ids and access tokens --------------------------------------------

    fun seal(kind: String, claims: JsonObject): String {
        val payload = base64(claims.toString().toByteArray())
        return "$payload.${base64(hmac(kind, payload))}"
    }

    /** The claims of a value this server signed as [kind] and that has not expired, or null. */
    fun unseal(kind: String, value: String): JsonObject? {
        val payload = value.substringBefore('.')
        val signature = value.substringAfter('.', "")
        if (!MessageDigest.isEqual(signature.toByteArray(), base64(hmac(kind, payload)).toByteArray())) return null
        val claims = Json.parseToJsonElement(Base64.getUrlDecoder().decode(payload).toString(Charsets.UTF_8))
            .jsonObject
        val expires = claims["exp"]?.jsonPrimitive?.longOrNull
        return claims.takeIf { expires == null || expires > now() }
    }

    fun accessClaims(): Map<String, Any> = mapOf("ver" to passwordVersion, "exp" to now() + ACCESS_SECONDS)

    fun isAccessToken(token: String): Boolean =
        unseal("access", token)?.get("ver")?.jsonPrimitive?.content == passwordVersion

    // --- codes and refresh tokens: random, work once, only their hashes are stored --------------

    fun issue(kind: String, clientId: String, lifetime: Long, redirectUri: String = "", challenge: String = ""): String {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val value = base64(bytes)
        database.use { connection ->
            connection.prepareStatement("delete from oauth_grants where expires <= ?").use {
                it.setLong(1, now())
                it.executeUpdate()
            }
            connection.prepareStatement(
                "insert into oauth_grants (token_hash, kind, password_version, client_hash, redirect_uri, " +
                    "challenge, expires) values (?, ?, ?, ?, ?, ?, ?)"
            ).use {
                it.setString(1, sha256(value))
                it.setString(2, kind)
                it.setString(3, passwordVersion)
                it.setString(4, sha256(clientId))
                it.setString(5, redirectUri)
                it.setString(6, challenge)
                it.setLong(7, now() + lifetime)
                it.executeUpdate()
            }
        }
        return value
    }

    /** Takes a code or refresh token out of the database, so that only its first use counts. */
    fun take(kind: String, value: String, clientId: String): Grant? = database.use { connection ->
        connection.prepareStatement(
            "delete from oauth_grants where token_hash = ? and kind = ? and client_hash = ? and " +
                "password_version = ? and expires > ? returning redirect_uri, challenge"
        ).use {
            it.setString(1, sha256(value))
            it.setString(2, kind)
            it.setString(3, sha256(clientId))
            it.setString(4, passwordVersion)
            it.setLong(5, now())
            it.executeQuery().use { rows ->
                if (rows.next()) Grant(rows.getString(1), rows.getString(2)) else null
            }
        }
    }

    private fun hmac(kind: String, value: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec("myhabits-$kind:$secret".toByteArray(), "HmacSHA256"))
        return mac.doFinal(value.toByteArray())
    }

    private fun now() = System.currentTimeMillis() / 1000

    companion object {
        const val ACCESS_SECONDS = 60L * 60
        const val CODE_SECONDS = 5L * 60

        /** Counted from the last use: each refresh token is replaced by a new one. */
        const val REFRESH_SECONDS = 90L * 24 * 60 * 60

        fun base64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        fun sha256(text: String): String =
            base64(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()))
    }
}
