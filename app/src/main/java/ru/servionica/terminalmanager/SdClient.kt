package ru.servionica.terminalmanager

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class Terminal(val sysId: String, val values: Map<String, String>)
data class Movement(val fields: Map<String, String>)

class SdClient(context: Context) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false).build()
    private var authKey: String? = null
    private val prefs = EncryptedSharedPreferences.create(
        context,
        "credentials",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun remembered(): Pair<String, String>? {
        val u = prefs.getString("username", null) ?: return null
        val p = prefs.getString("password", null) ?: return null
        return u to p
    }

    fun remember(username: String, password: String, enabled: Boolean) {
        prefs.edit().apply {
            if (enabled) { putString("username", username); putString("password", password) }
            else { remove("username"); remove("password") }
        }.apply()
    }

    fun logout() { authKey = null; prefs.edit().clear().apply() }

    suspend fun login(baseUrl: String, username: String, password: String): String = withContext(Dispatchers.IO) {
        val body = JSONObject().put("username", username).put("password", password)
            .toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder().url("${baseUrl.trimEnd('/')}/v1/auth/login")
            .header("Accept", "application/json").post(body).build()
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) error("Вход не выполнен (HTTP ${r.code})")
            val root = JSONObject(text)
            val key = root.optJSONObject("data")?.optString("auth_key").orEmpty()
            if (root.optString("status") != "OK" || key.isBlank() || key == "null") error("SD не вернула ключ авторизации")
            authKey = key
            "Вход выполнен"
        }
    }

    suspend fun search(baseUrl: String, sn: String): List<Terminal> = withContext(Dispatchers.IO) {
        val key = authKey ?: error("Сессия истекла. Войдите снова.")
        val condition = "(s_nLIKE$sn)"
        val url = "${baseUrl.trimEnd('/')}/v1/list-filter/itsm_tchnsrv_zip?view=Default&condition=${URLEncoder.encode(condition, "UTF-8")}"
        val req = Request.Builder().url(url).header("Accept", "application/json")
            .header("X-Auth-Key", key).header("Authorization", "Bearer $key").get().build()
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (r.code == 401 || r.code == 403) { authKey = null; error("Сессия истекла. Войдите снова.") }
            if (!r.isSuccessful) error("Поиск не выполнен (HTTP ${r.code})")
            val root = JSONObject(text)
            if (root.optString("status") != "OK") error("SD вернула ошибку поиска")
            val rows = root.optJSONObject("data")?.optJSONArray("items") ?: return@withContext emptyList()
            (0 until rows.length()).mapNotNull { i ->
                val row = rows.optJSONObject(i) ?: return@mapNotNull null
                val values = linkedMapOf<String, String>()
                val fields = listOf("name", "article", "s_n", "search_code_ke", "c_ab_terminal_ucs_tid", "safekeeping", "without_kit", "not_workable", "multicard_gbl", "multicard_artikul")
                for (field in fields) {
                    val raw = row.optJSONObject(field)?.opt("value")
                    values[field] = when (raw) {
                        is JSONObject -> raw.optString("display_value", raw.optString("database_value"))
                        null, JSONObject.NULL -> ""
                        else -> raw.toString()
                    }
                }
                Terminal(row.optString("sys_id"), values)
            }
        }
    }

    suspend fun movements(baseUrl: String, terminal: Terminal): List<Movement> = withContext(Dispatchers.IO) {
        val key = authKey ?: error("Сессия истекла. Войдите снова.")
        // These IDs are the SD form and related-list element observed in the
        // terminal's own UI. They identify its "Перемещение ЗИП" related list.
        val url = "${baseUrl.trimEnd('/')}/v1/switch-related-list/itsm_tchnsrv_zip/${terminal.sysId}" +
            "?related_list_element_id=164389856891735164&form_id=164371098398263830&per_page=&page=1"
        val req = Request.Builder().url(url).header("Accept", "application/json")
            .header("X-Auth-Key", key).header("Authorization", "Bearer $key").get().build()
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (r.code == 401 || r.code == 403) { authKey = null; error("Сессия истекла. Войдите снова.") }
            if (!r.isSuccessful) error("Историю операций не удалось загрузить (HTTP ${r.code})")
            val root = JSONObject(text)
            if (root.optString("status") != "OK") error("SD вернула ошибку при загрузке операций")
            val data = root.optJSONObject("data") ?: JSONObject()
            val dictionary = data.optJSONObject("dictionary")
            val columns = dictionary?.optJSONArray("columns")
            val labels = mutableMapOf<String, String>()
            if (columns != null) for (i in 0 until columns.length()) {
                val col = columns.optJSONObject(i) ?: continue
                val name = col.optString("db_column_name")
                if (name.isNotBlank()) labels[name] = col.optString("label").ifBlank { name }
            }
            val rows = data.optJSONArray("items") ?: data.optJSONObject("data")?.optJSONArray("items")
                ?: return@withContext emptyList()
            (0 until rows.length()).mapNotNull { i ->
                val row = rows.optJSONObject(i) ?: return@mapNotNull null
                val fields = linkedMapOf<String, String>()
                val keys = row.keys()
                while (keys.hasNext()) {
                    val name = keys.next()
                    if (name.startsWith("__") || name == "sys_id") continue
                    val value = unwrap(row.opt(name))
                    if (value.isNotBlank()) fields[labels[name] ?: name] = value
                }
                if (fields.isEmpty()) null else Movement(fields)
            }
        }
    }

    private fun unwrap(value: Any?): String = when (value) {
        null, JSONObject.NULL -> ""
        is JSONObject -> {
            val nested = value.opt("value")
            if (nested is JSONObject) nested.optString("display_value", nested.optString("database_value"))
            else if (nested != null && nested != JSONObject.NULL) nested.toString()
            else value.optString("display_value", "")
        }
        else -> value.toString()
    }
}
