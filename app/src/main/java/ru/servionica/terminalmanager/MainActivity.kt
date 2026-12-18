package ru.servionica.terminalmanager

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private const val SD_URL = "https://sd.servionica.ru"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme(colorScheme = lightColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF176B5B))) { App() } }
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
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        val saved = remembered
        if (saved != null) {
            busy = true
            try {
                message = client.login(SD_URL, saved.first, saved.second)
                loggedIn = true
            } catch (e: Exception) {
                message = e.message ?: "Не удалось автоматически войти. Проверьте подключение и войдите вручную."
                client.remember("", "", false)
                username = saved.first
                password = ""
                saveCredentials = false
            } finally { busy = false }
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Учёт POS-оборудования", style = MaterialTheme.typography.headlineSmall)
            Text("ServiceDesk • только просмотр", style = MaterialTheme.typography.bodyMedium)
            if (!loggedIn) {
                OutlinedTextField(username, { username = it }, label = { Text("Логин SD") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(password, { password = it }, label = { Text("Пароль SD") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(saveCredentials, { saveCredentials = it })
                    Text("Запомнить логин и пароль")
                }
                Button(enabled = !busy && username.isNotBlank() && password.isNotBlank(), onClick = {
                    scope.launch {
                        busy = true; message = ""
                        try { message = client.login(SD_URL, username.trim(), password); client.remember(username.trim(), password, saveCredentials); loggedIn = true }
                        catch (e: Exception) { message = e.message ?: "Не удалось подключиться к ServiceDesk" }
                        finally { busy = false }
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Подключение…" else "Войти") }
            } else {
                Text("Вход выполнен как $username", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(sn, { sn = it }, label = { Text("Серийный номер (SN)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Button(enabled = !busy && sn.isNotBlank(), onClick = {
                    scope.launch {
                        busy = true; message = ""; results = emptyList()
                        try { results = client.search(SD_URL, sn.trim()); if (results.isEmpty()) message = "Совпадений не найдено" }
                        catch (e: Exception) { message = e.message ?: "Ошибка поиска"; if (message.contains("Войдите снова")) loggedIn = false }
                        finally { busy = false }
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Поиск…" else "Найти оборудование") }
                OutlinedButton(onClick = { client.logout(); username = ""; password = ""; saveCredentials = false; loggedIn = false; results = emptyList(); message = "Сессия завершена" }, modifier = Modifier.fillMaxWidth()) { Text("Выйти") }
                results.forEach { terminal ->
                    ElevatedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(terminal.values["name"].orEmpty().ifBlank { "Оборудование" }, style = MaterialTheme.typography.titleMedium)
                            InfoRow("S/N", terminal.values["s_n"])
                            InfoRow("Артикул", terminal.values["article"])
                            InfoRow("Код поиска", terminal.values["search_code_ke"])
                            InfoRow("ID терминала в SVBO", terminal.values["c_ab_terminal_ucs_tid"])
                            InfoRow("Группа", terminal.values["multicard_gbl"])
                            OutlinedButton(enabled = loadingHistory == null, onClick = {
                                scope.launch {
                                    loadingHistory = terminal.sysId
                                    message = ""
                                    try {
                                        val entries = client.movements(SD_URL, terminal)
                                        histories = histories + (terminal.sysId to entries)
                                        if (entries.isEmpty()) message = "Операций в связанном списке не найдено"
                                    } catch (e: Exception) {
                                        message = e.message ?: "Не удалось загрузить историю"
                                        if (message.contains("Войдите снова")) loggedIn = false
                                    } finally { loadingHistory = null }
                                }
                            }) { Text(if (loadingHistory == terminal.sysId) "Загружаю операции…" else "Показать операции") }
                            histories[terminal.sysId]?.forEachIndexed { index, movement ->
                                HorizontalDivider()
                                Text("Операция ${index + 1}", style = MaterialTheme.typography.titleSmall)
                                movement.fields.forEach { (label, value) -> InfoRow(label, value) }
                            }
                            OutlinedButton(enabled = loadingRequests == null, onClick = {
                                scope.launch {
                                    loadingRequests = terminal.sysId
                                    message = ""
                                    try {
                                        val entries = client.requests(SD_URL, terminal)
                                        linkedRequests = linkedRequests + (terminal.sysId to entries)
                                        if (entries.isEmpty()) message = "Связанных заявок по этому SN не найдено"
                                    } catch (e: Exception) {
                                        message = e.message ?: "Не удалось загрузить заявки"
                                        if (message.contains("Войдите снова")) loggedIn = false
                                    } finally { loadingRequests = null }
                                }
                            }) { Text(if (loadingRequests == terminal.sysId) "Загружаю заявки…" else "Показать заявки по SN") }
                            linkedRequests[terminal.sysId]?.forEachIndexed { index, ticket ->
                                HorizontalDivider()
                                val requestTitle = ticket.fields.entries.firstOrNull { it.key.contains("номер", ignoreCase = true) }?.value
                                    ?: ticket.fields["number"]
                                    ?: "Заявка ${index + 1}"
                                Text(requestTitle, style = MaterialTheme.typography.titleSmall)
                                ticket.fields.forEach { (label, value) ->
                                    if (!label.contains("номер", ignoreCase = true) && label != "number") InfoRow(label, value)
                                }
                            }
                        }
                    }
                }
            }
            if (message.isNotBlank()) Text(message, color = if (message.contains("выполнен")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            Text("Пароль хранится на устройстве только при включённой настройке «Запомнить».", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String?) {
    if (!value.isNullOrBlank()) Text("$label: $value", style = MaterialTheme.typography.bodyMedium)
}
