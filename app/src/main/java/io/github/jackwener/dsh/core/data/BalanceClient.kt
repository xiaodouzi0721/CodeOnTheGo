package io.github.jackwener.dsh.core.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.booleanOrNull
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The DeepSeek account balance (`GET /user/balance`), so the settings screen can answer "还够用吗"
 * without opening a browser. It needs only the API key this app already stores; nothing new is sent
 * anywhere: the key goes to the same host the engine talks to, over https, with a short timeout.
 */
@Singleton
class BalanceClient @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secrets: SecretStore,
) {
    /** One per-currency bucket: `total` is what is left, `granted`/`toppedUp` explain where it comes from. */
    data class Bucket(val currency: String, val total: String, val granted: String?, val toppedUp: String?)

    data class Balance(val available: Boolean, val buckets: List<Bucket>)

    /** `null` when no key is stored — the caller says "先填 Key" instead of showing an error. */
    suspend fun fetch(): Result<Balance?> = withContext(Dispatchers.IO) {
        runCatching {
            val key = secrets.read()?.trim()?.takeIf { it.isNotEmpty() } ?: return@runCatching null
            val text = get(ENDPOINT, key)
            parse(text)
        }
    }

    private fun get(url: String, key: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 12_000
        c.readTimeout = 12_000
        c.instanceFollowRedirects = false
        c.setRequestProperty("Accept", "application/json")
        c.setRequestProperty("Authorization", "Bearer $key")
        c.setRequestProperty("User-Agent", "DSH-Studio-Android")
        try {
            val code = c.responseCode
            if (code == 401 || code == 403) throw IllegalStateException("API Key 无效或没有权限（HTTP $code）")
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            return c.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
        } finally {
            c.disconnect()
        }
    }

    private fun parse(text: String): Balance {
        val root = Json.parseToJsonElement(text) as? JsonObject ?: throw IllegalStateException("返回的不是 JSON")
        val available = (root["is_available"] as? JsonPrimitive)?.booleanOrNull ?: true
        val infos = (root["balance_infos"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { o ->
            fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            Bucket(
                currency = s("currency") ?: "CNY",
                total = s("total_balance") ?: "0",
                granted = s("granted_balance"),
                toppedUp = s("topped_up_balance"),
            )
        }
        return Balance(available, infos)
    }

    private companion object {
        /** DeepSeek's balance endpoint (same host the engine uses for chat completions). */
        const val ENDPOINT = "https://api.deepseek.com/user/balance"
    }
}
