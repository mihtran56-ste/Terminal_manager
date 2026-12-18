package ru.servionica.terminalmanager

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.scaleIn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

private const val SD_URL = "https://sd.servionica.ru"
private val dateTimeFormat = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")
private val dateOnlyFormat = DateTimeFormatter.ofPattern("dd.MM.yyyy")

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(primary = Color(0xFF176B5B), secondary = Color(0xFF526C64)),
                motionScheme = MotionScheme.expressive()
            ) {
                App()
            }
        }
    }
}

@Composable
private fun App() {
    val context = LocalContext.current
    val client = remember { SdClient(context.applicationContext) }
    val remembered = remember { client.remembered() }
    var username by remember { mutableStateOf(remembered?.first.orEmpty()) }
    var password by remember { mutableStateOf(remembered?.second.orEmpty()) }
    var saveCredentials by remember { mutableStateOf(remembered != null) }
    var loggedIn by remember { mutableStateOf(false) }
    var sn by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Terminal>>(emptyList()) }
    var histories by remember { mutableStateOf<Map<String, List<Movement>>>(emptyMap()) }
    var linkedRequests by remember { mutableStateOf<Map<String, List<RequestTicket>>>(emptyMap()) }
    var loadingHistory by remember { mutableStateOf<String?>(null) }
    var loadingRequests by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var showAbout by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val appVersion = remember {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }

    LaunchedEffect(Unit) {
        val saved = remembered
        if (saved != null) {
            busy = true
            try {
                message = client.login(SD_URL, saved.first, saved.second)
                loggedIn = true
            } catch (e: Exception) {
                message = e.message ?: "Не удалось войти автоматически. Проверьте подключение и войдите вручную."
                client.remember("", "", false)
                username = saved.first
                password = ""
                saveCredentials = false
            } finally { busy = false }
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Учёт POS-оборудования", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = { showAbout = true }) { Text("О приложении") }
            }
            Text("Данные ServiceDesk • только просмотр", style = MaterialTheme.typography.bodyMedium, color = Color(0xFF60716B))
            if (!loggedIn) {
                ElevatedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Вход", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        OutlinedTextField(username, { username = it }, label = { Text("Логин") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(password, { password = it }, label = { Text("Пароль") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(saveCredentials, { saveCredentials = it })
                            Text("Запомнить логин и пароль")
                        }
                        Button(enabled = !busy && username.isNotBlank() && password.isNotBlank(), onClick = {
                            scope.launch {
                                busy = true; message = ""
                                try {
                                    message = client.login(SD_URL, username.trim(), password)
                                    client.remember(username.trim(), password, saveCredentials)
                                    loggedIn = true
                                } catch (e: Exception) { message = e.message ?: "Не удалось подключиться к ServiceDesk" }
                                finally { busy = false }
                            }
                        }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Подключение…" else "Войти") }
                    }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Вход выполнен", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
                    Text(username, style = MaterialTheme.typography.bodyMedium, color = Color(0xFF60716B))
                }
                OutlinedTextField(sn, { sn = it }, label = { Text("🔍 Серийный номер или ID терминала") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                val searchInteraction = remember { MutableInteractionSource() }
                val searchPressed by searchInteraction.collectIsPressedAsState()
                val searchScale by animateFloatAsState(
                    targetValue = if (searchPressed) 0.97f else 1f,
                    animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                    label = "searchButtonPress"
                )
                Button(enabled = !busy && sn.isNotBlank(), interactionSource = searchInteraction, onClick = {
                    scope.launch {
                        busy = true; message = ""; results = emptyList()
                        try {
                            results = client.search(SD_URL, sn.trim())
                            if (results.isEmpty()) message = "По этому серийному номеру или ID ничего не найдено"
                        } catch (e: Exception) {
                            message = e.message ?: "Не удалось выполнить поиск"
                            if (message.contains("Войдите снова")) loggedIn = false
                        } finally { busy = false }
                    }
                }, modifier = Modifier.fillMaxWidth().graphicsLayer { scaleX = searchScale; scaleY = searchScale }) { Text(if (busy) "Ищем…" else "🔍 Найти терминал") }
                OutlinedButton(onClick = {
                    client.logout(); username = ""; password = ""; saveCredentials = false
                    loggedIn = false; results = emptyList(); histories = emptyMap(); linkedRequests = emptyMap()
                    message = "Вы вышли из ServiceDesk"
                }, modifier = Modifier.fillMaxWidth()) { Text("Выйти") }

                results.forEach { terminal ->
                    AnimatedVisibility(
                        visible = true,
                        enter = scaleIn(initialScale = 0.96f, animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec())
                    ) {
                        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                Text(terminal.values["name"].orEmpty().ifBlank { "POS-терминал" }, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                                InfoRow("Серийный номер", terminal.values["s_n"], valueStyle = MaterialTheme.typography.headlineSmallEmphasized, labelStyle = MaterialTheme.typography.labelMedium, valueColor = MaterialTheme.colorScheme.onSurface)
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                                InfoRow("🏷️ Артикул", terminal.values["article"], valueStyle = MaterialTheme.typography.bodySmall)
                                InfoRow("🔍 Код поиска", terminal.values["search_code_ke"], valueStyle = MaterialTheme.typography.bodySmall)
                                InfoRow("🆔 ID терминала", terminal.values["c_ab_terminal_ucs_tid"].takeUnless { it.isNullOrBlank() } ?: terminal.lookupId, valueStyle = MaterialTheme.typography.bodySmall)
                                InfoRow("👥 Группа", terminal.values["multicard_gbl"], valueStyle = MaterialTheme.typography.bodySmall)
                                InfoRow("📊 Статус ТМЦ", terminal.values["state"], valueStyle = MaterialTheme.typography.bodySmall)

                            if (terminal.isCatalogRecord) {
                                HorizontalDivider(color = Color(0xFFE6ECE9))
                                ActionButton(
                                    text = if (loadingHistory == terminal.sysId) "Загружаем операции…" else "🔧 Показать операции",
                                    enabled = loadingHistory == null
                                ) {
                                    scope.launch {
                                        loadingHistory = terminal.sysId; message = ""
                                        try {
                                            val entries = client.movements(SD_URL, terminal)
                                            histories = histories + (terminal.sysId to entries)
                                            if (entries.isEmpty()) message = "Операций по этому терминалу не найдено"
                                        } catch (e: Exception) {
                                            message = e.message ?: "Не удалось загрузить операции"
                                            if (message.contains("Войдите снова")) loggedIn = false
                                        } finally { loadingHistory = null }
                                    }
                                }
                                histories[terminal.sysId]?.forEachIndexed { index, movement ->
                                    MovementCard(index + 1, movement)
                                }
                            }

                            HorizontalDivider(color = Color(0xFFE6ECE9))
                            ActionButton(
                                text = if (loadingRequests == terminal.sysId) "Загружаем заявки…" else "📋 Показать связанные заявки",
                                enabled = loadingRequests == null
                            ) {
                                scope.launch {
                                    loadingRequests = terminal.sysId; message = ""
                                    try {
                                        val entries = client.requests(SD_URL, terminal)
                                        linkedRequests = linkedRequests + (terminal.sysId to entries)
                                        if (entries.isEmpty()) message = "Связанных заявок не найдено"
                                    } catch (e: Exception) {
                                        message = e.message ?: "Не удалось загрузить заявки"
                                        if (message.contains("Войдите снова")) loggedIn = false
                                    } finally { loadingRequests = null }
                                }
                            }
                            linkedRequests[terminal.sysId]?.forEachIndexed { index, ticket -> RequestCard(index + 1, ticket) }
                        }
                    }
                }
            }
            }
            if (message.isNotBlank()) {
                Text(message, color = if (message.contains("выполнен")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            }
            Text("Пароль хранится на устройстве только при включённой настройке «Запомнить».", style = MaterialTheme.typography.bodySmall, color = Color(0xFF718079))
        }
    }
    if (showAbout) {
        AlertDialog(
            onDismissRequest = { showAbout = false },
            title = { Text("О приложении") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Учёт POS-оборудования")
                    Text("Версия: $appVersion")
                    Text("Поиск оборудования в ServiceDesk по серийному номеру или ID терминала.")
                }
            },
            confirmButton = { TextButton(onClick = { showAbout = false }) { Text("Закрыть") } }
        )
    }
}

@Composable
private fun ActionButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) { Text(text) }
}

@Composable
private fun EmphasizedValue(label: String, value: String?) {
    if (value.isNullOrBlank() || value.equals("null", ignoreCase = true)) return
    Column(Modifier.fillMaxWidth().background(Color(0xFFEAF4F0), RoundedCornerShape(14.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Color(0xFF557267))
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Color(0xFF145746))
    }
}

@Composable
private fun InfoRow(
    label: String,
    value: String?,
    valueStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyLarge,
    labelStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.labelMedium,
    valueColor: Color = MaterialTheme.colorScheme.onSurfaceVariant
) {
    if (value.isNullOrBlank() || value.equals("null", ignoreCase = true)) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = valueStyle, color = valueColor, lineHeight = 22.sp)
    }
}

@Composable
private fun MovementCard(index: Int, movement: Movement) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(15.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFF7F9F8))) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text("🔧 Операция $index", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            movement.fields.forEach { (field, value) ->
                val label = movementLabel(field) ?: return@forEach
                InfoRow(label, prettifyValue(field, value))
            }
        }
    }
}

@Composable
private fun RequestCard(index: Int, ticket: RequestTicket) {
    val number = ticket.fields["number"].orEmpty().ifBlank { "Заявка $index" }
    val fieldOrder = listOf(
        "assigned_user", "short_description", "multicard_request_type", "multicard_name_client",
        "multicard_pos", "multicard_terminal_address", "ab_spot_address", "multicard_deadline",
        "resolved_at", "multicard_closing_date", "planning_state", "sys_created_at", "multicard_state",
        "state", "hold_code", "multicard_id_terminal"
    )
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(15.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFF7F9F8))) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("📋 Заявка $number", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            fieldOrder.forEach { key ->
                val value = ticket.fields[key]
                val label = requestLabel(key) ?: return@forEach
                InfoRow(label, prettifyValue(key, value))
            }
        }
    }
}

private fun requestLabel(key: String): String? = when (key) {
    "assigned_user" -> "👤 Ответственный"
    "short_description" -> "📝 Описание заявки"
    "multicard_request_type" -> "🔧 Тип операции"
    "multicard_name_client" -> "🏢 Клиент"
    "multicard_pos" -> "💳 Номер POS"
    "multicard_terminal_address" -> "📍 Адрес установки"
    "ab_spot_address" -> "📍 Адрес торговой точки"
    "multicard_deadline" -> "⏰ Срок выполнения"
    "resolved_at" -> "✅ Завершена"
    "multicard_closing_date" -> "✅ Дата закрытия"
    "planning_state" -> "📌 Статус выезда"
    "sys_created_at" -> "📅 Создана"
    "hold_code" -> "⏸️ Причина приостановки"
    "state", "multicard_state" -> "📊 Статус заявки"
    "multicard_id_terminal" -> "🆔 ID терминала"
    else -> null
}

private fun movementLabel(raw: String): String? {
    val key = raw.trim().lowercase()
    val direct = when (key) {
        "number", "номер заявки" -> "📋 Номер заявки"
        "assigned_user", "исполнитель" -> "👤 Ответственный"
        "sys_created_by", "кем создано" -> "👤 Кто оформил"
        "sys_created_at", "когда создано" -> "📅 Дата операции"
        "operation_type", "тип операции" -> "🔧 Операция"
        "zip", "зип" -> "💳 POS-терминал"
        "zip_donor", "зип донор" -> "🔁 Оборудование-донор"
        "write_off_quantity", "кол-во списания" -> "📦 Количество"
        "write_off_warehouse", "склад списания" -> "📍 Склад списания"
        "receipt_warehouse", "склад поступления" -> "📍 Склад поступления"
        "counterparty_warehouse", "склад контрагент" -> "🏢 Склад контрагента"
        "request_number", "номер списания" -> "🧾 Номер операции"
        "related_activity", "ддс бюджета заявки.связанная активность" -> "🔗 Связанная активность"
        else -> null
    }
    if (direct != null) return direct
    // Keep an already localized label supplied by SD; hide technical identifiers.
    if (raw.any { it in 'А'..'я' } && !raw.contains('_') && raw.length < 64) return raw
    return null
}

private fun prettifyValue(field: String, raw: String?): String? {
    if (raw.isNullOrBlank() || raw.equals("null", ignoreCase = true)) return null
    val value = raw.trim()
    val dateFields = setOf("multicard_deadline", "resolved_at", "multicard_closing_date", "sys_created_at", "когда создано", "дата операции")
    if (field in dateFields || field.lowercase().contains("дата")) return formatDate(value)
    val normalized = value.lowercase()
    val translated = when (normalized) {
        "install" -> "Установка"
        "serviceStd".lowercase() -> "Сервисное обслуживание"
        "returnEquip".lowercase() -> "Возврат оборудования"
        "dismantle" -> "Демонтаж"
        "closed", "closed_complete", "закрыта", "закрыто" -> "Закрыта"
        "in_progress", "in progress", "в работе" -> "В работе"
        "resolved", "выполнена" -> "Выполнена"
        "open", "открыта" -> "Открыта"
        "cancelled", "canceled", "отменена" -> "Отменена"
        "finished", "completed", "выезд завершён", "выезд завершен" -> "Выезд завершён"
        "not_required", "не требуется планирование" -> "Не требуется планирование"
        else -> value
    }
    val statusFields = setOf("state", "multicard_state", "planning_state")
    if (field in statusFields && translated == value && value.any { it in 'A'..'Z' || it in 'a'..'z' } && value.none { it in '\u0400'..'\u04FF' }) return null
    return translated
}

private fun formatDate(value: String): String {
    val zone = ZoneId.systemDefault()
    val localPatterns = listOf("dd.MM.yyyy HH:mm:ss", "dd.MM.yyyy HH:mm", "dd.MM.yyyy")
    for (pattern in localPatterns) {
        try {
            val formatter = DateTimeFormatter.ofPattern(pattern)
            val parsed = if (pattern == "dd.MM.yyyy") LocalDate.parse(value, formatter).atStartOfDay(zone)
                else LocalDateTime.parse(value, formatter).atZone(zone)
            return if (pattern == "dd.MM.yyyy") parsed.format(dateOnlyFormat) else parsed.format(dateTimeFormat)
        } catch (_: DateTimeParseException) { }
    }
    val localUtcPatterns = listOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm")
    for (pattern in localUtcPatterns) {
        try {
            val parsed = LocalDateTime.parse(value, DateTimeFormatter.ofPattern(pattern)).atZone(ZoneOffset.UTC).withZoneSameInstant(zone)
            return parsed.format(dateTimeFormat)
        } catch (_: DateTimeParseException) { }
    }
    try { return Instant.parse(value).atZone(zone).format(dateTimeFormat) } catch (_: DateTimeParseException) { }
    try { return OffsetDateTime.parse(value).atZoneSameInstant(zone).format(dateTimeFormat) } catch (_: DateTimeParseException) { }
    return value
}
