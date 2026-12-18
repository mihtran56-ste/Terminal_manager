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

data class Terminal(
    val sysId: String,
    val values: Map<String, String>,
    val lookupId: String? = null,
    val isCatalogRecord: Boolean = true
)
data class Movement(val fields: Map<String, String>)
data class RequestTicket(val sysId: String, val fields: Map<String, String>)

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

    suspend fun search(baseUrl: String, query: String): List<Terminal> = withContext(Dispatchers.IO) {
        val key = authKey ?: error("Сессия истекла. Войдите снова.")
        suspend fun findAssets(condition: String): List<Terminal> {
            val url = "${baseUrl.trimEnd('/')}/v1/list-filter/itsm_tchnsrv_zip?view=Default&condition=${URLEncoder.encode(condition, "UTF-8")}"
            val req = Request.Builder().url(url).header("Accept", "application/json")
                .header("X-Auth-Key", key).header("Authorization", "Bearer $key").get().build()
            return http.newCall(req).execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (r.code == 401 || r.code == 403) { authKey = null; error("Сессия истекла. Войдите снова.") }
                if (!r.isSuccessful) error("Поиск не выполнен (HTTP ${r.code})")
                val root = JSONObject(text)
                if (root.optString("status") != "OK") error("SD вернула ошибку поиска")
                val rows = root.optJSONObject("data")?.optJSONArray("items") ?: return@use emptyList()
                (0 until rows.length()).mapNotNull { i ->
                    val row = rows.optJSONObject(i) ?: return@mapNotNull null
                    val values = linkedMapOf<String, String>()
                    val fields = listOf("name", "article", "s_n", "search_code_ke", "c_ab_terminal_ucs_tid", "safekeeping", "without_kit", "not_workable", "multicard_gbl", "multicard_artikul", "state")
                    for (field in fields) values[field] = unwrap(row.opt(field))
                    Terminal(row.optString("sys_id"), values)
                }
            }
        }

        // Сначала ищем карточку оборудования по S/N или по ID в самом справочнике.
        val directAssets = findAssets("(s_nLIKE$query^ORc_ab_terminal_ucs_tidLIKE$query)")
        if (directAssets.isNotEmpty()) {
            return@withContext directAssets.map { terminal ->
                val id = terminal.values["c_ab_terminal_ucs_tid"].orEmpty()
                terminal.copy(lookupId = id.takeIf { it.isNotBlank() && it.contains(query, ignoreCase = true) })
            }
        }

        // В SD ID часто заполнен только в заявках, а в карточке оборудования пуст.
        // Находим заявки по ID и по их POS-номерам возвращаем карточки из справочника.
        val encodedIdCondition = URLEncoder.encode("(multicard_id_terminalLIKE$query)", "UTF-8")
        val requestsUrl = "${baseUrl.trimEnd('/')}/v1/list-filter/itsm_request?view=Default&condition=$encodedIdCondition&per_page=50"
        val requestRows = http.newCall(Request.Builder().url(requestsUrl).header("Accept", "application/json")
            .header("X-Auth-Key", key).header("Authorization", "Bearer $key").get().build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (r.code == 401 || r.code == 403) { authKey = null; error("Сессия истекла. Войдите снова.") }
            if (!r.isSuccessful) error("Поиск по ID не выполнен (HTTP ${r.code})")
            val root = JSONObject(text)
            if (root.optString("status") != "OK") error("SD вернула ошибку поиска по ID")
            root.optJSONObject("data")?.optJSONArray("items")
        }
        if (requestRows == null || requestRows.length() == 0) return@withContext emptyList()

        val serialNumbers = (0 until requestRows.length()).mapNotNull { i ->
            val row = requestRows.optJSONObject(i) ?: return@mapNotNull null
            unwrap(row.opt("multicard_pos")).takeIf { it.isNotBlank() }
        }.distinct()
        val assetsById = linkedMapOf<String, Terminal>()
        for (serial in serialNumbers) {
            for (asset in findAssets("(s_nLIKE$serial)")) assetsById.putIfAbsent(asset.sysId, asset)
        }
        if (assetsById.isEmpty()) {
            // Заявки по ID существуют, но отдельной записи оборудования в каталоге нет.
            return@withContext listOf(Terminal("id:$query", mapOf("c_ab_terminal_ucs_tid" to query), lookupId = query, isCatalogRecord = false))
        }
        assetsById.values.map { it.copy(lookupId = query) }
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

    suspend fun requests(baseUrl: String, terminal: Terminal): List<RequestTicket> = withContext(Dispatchers.IO) {
        val key = authKey ?: error("Сессия истекла. Войдите снова.")
        // The SD list UI confirms multicard_pos and closing-date descending.
        // Do not carry over its example's group, state, or location filters.
        val filters = buildList {
            terminal.values["s_n"].orEmpty().takeIf { it.isNotBlank() }?.let { add("multicard_posLIKE$it") }
            terminal.lookupId?.takeIf { it.isNotBlank() }?.let { add("multicard_id_terminalLIKE$it") }
        }
        if (filters.isEmpty()) error("Для этой карточки нет номера S/N или ID для поиска заявок")
        val condition = "(${filters.joinToString("^OR")})^ORDERBYDESCmulticard_closing_date"
        val encoded = URLEncoder.encode(condition, "UTF-8")
        val all = mutableListOf<RequestTicket>()
        val seen = mutableSetOf<String>()
        var page = 1
        var total = Int.MAX_VALUE
        val pageSize = 50
        while (all.size < total && page <= 40) {
            val url = "${baseUrl.trimEnd('/')}/v1/list-filter/itsm_request?view=Default&condition=$encoded&per_page=$pageSize&page=$page"
            val req = Request.Builder().url(url).header("Accept", "application/json")
                .header("X-Auth-Key", key).header("Authorization", "Bearer $key").get().build()
            http.newCall(req).execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (r.code == 401 || r.code == 403) { authKey = null; error("Сессия истекла. Войдите снова.") }
                if (!r.isSuccessful) error("Заявки не удалось загрузить (HTTP ${r.code})")
                val root = JSONObject(text)
                if (root.optString("status") != "OK") error("SD вернула ошибку при поиске заявок")
                val data = root.optJSONObject("data") ?: JSONObject()
                val pagination = data.optJSONObject("pagination")
                if (pagination != null) {
                    total = pagination.optInt("total", 0)
                    if (pagination.optInt("per_page", pageSize) <= 0) total = 0
                } else if (page == 1) total = data.optJSONArray("items")?.length() ?: 0
                val rows = data.optJSONArray("items") ?: return@use
                if (rows.length() == 0) { total = all.size; return@use }
                val visibleFields = setOf(
                    "number", "assigned_user", "short_description", "multicard_request_type",
                    "multicard_name_client", "multicard_pos", "multicard_terminal_address",
                    "multicard_deadline", "resolved_at", "multicard_closing_date", "sys_created_at",
                    "planning_state", "ab_spot_address", "hold_code", "state", "multicard_state",
                    "multicard_comment_ing", "multicard_id_terminal"
                )
                for (i in 0 until rows.length()) {
                    val row = rows.optJSONObject(i) ?: continue
                    val sysId = row.optString("sys_id")
                    if (sysId.isNotBlank() && !seen.add(sysId)) continue
                    val fields = linkedMapOf<String, String>()
                    val keys = row.keys()
                    while (keys.hasNext()) {
                        val name = keys.next()
                        if (name !in visibleFields) continue
                        val value = unwrap(row.opt(name))
                        if (value.isNotBlank()) fields[name] = value
                    }
                    if (fields.isNotEmpty()) {
                        all += RequestTicket(sysId, fields)
                    }
                }
            }
            page++
        }
        all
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
