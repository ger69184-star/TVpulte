package com.tvpulte.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tvpulte.app.model.Brand
import com.tvpulte.app.model.TvProfile
import com.tvpulte.app.remote.Discovery
import com.tvpulte.app.remote.DiscoveredTv
import com.tvpulte.app.remote.RemoteFactory
import kotlinx.coroutines.launch


/** Собственный чип выбора бренда: без экспериментальных API Material3. */
@Composable
private fun FilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
) {
    val bg = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val fg = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(
        Modifier
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(50))
            .background(bg)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(50),
            )
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides fg) {
            label()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddTvScreen(
    state: AppUiState,
    onSaved: () -> Unit,
    onCancel: () -> Unit,
) {
    val editing = state.editingProfile
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hasIr = remember { RemoteFactory.hasIrEmitter(context) }

    var brand by remember(editing?.id) { mutableStateOf(editing?.brand ?: Brand.SAMSUNG) }
    var name by remember(editing?.id) { mutableStateOf(editing?.name ?: "") }
    var host by remember(editing?.id) { mutableStateOf(editing?.host ?: "") }
    var portText by remember(editing?.id) {
        mutableStateOf(if ((editing?.port ?: 0) > 0) editing!!.port.toString() else "")
    }
    var mac by remember(editing?.id) { mutableStateOf(editing?.mac ?: "") }
    var model by remember(editing?.id) { mutableStateOf(editing?.model ?: "") }
    var token by remember(editing?.id) { mutableStateOf(editing?.token ?: "") }
    var clientKey by remember(editing?.id) { mutableStateOf(editing?.clientKey ?: "") }
    var psk by remember(editing?.id) { mutableStateOf(editing?.psk ?: "") }
    var irSet by remember(editing?.id) { mutableStateOf(editing?.irCodeSet ?: "samsung") }
    var errorText by remember(editing?.id) { mutableStateOf<String?>(null) }

    var scanning by remember { mutableStateOf(false) }
    var scanFinished by remember { mutableStateOf(false) }
    var progressDone by remember { mutableStateOf(0) }
    var progressTotal by remember { mutableStateOf(0) }
    var results by remember { mutableStateOf<List<DiscoveredTv>>(emptyList()) }

    fun addDiscovered(found: DiscoveredTv) {
        val profile = TvProfile(
            name = found.name.ifBlank { found.brand.displayName },
            brand = found.brand,
            host = found.host,
            port = found.port,
            mac = found.mac,
            model = found.model,
        )
        state.saveProfile(profile)
        state.selectProfile(profile)
        onSaved()
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            if (editing != null) "Редактировать ТВ" else "Добавить телевизор",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )

        // Авто-поиск
        if (editing == null) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Найти телевизоры в сети",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Телевизор должен быть включён и находиться в той же сети Wi-Fi, что и телефон. " +
                            "Приложение проверит порты ТВ-протоколов и само определит марку.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Spacer(Modifier.height(12.dp))
                    if (scanning) {
                        LinearProgressIndicator(
                            progress = {
                                if (progressTotal > 0) progressDone.toFloat() / progressTotal else 0f
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (progressTotal > 0) "Проверено хостов: $progressDone / $progressTotal" else "Сканирование…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    } else {
                        Button(
                            onClick = {
                                scanning = true
                                scanFinished = false
                                results = emptyList()
                                progressDone = 0
                                progressTotal = 0
                                scope.launch {
                                    val found = Discovery.scan(context) { done, total ->
                                        progressDone = done
                                        progressTotal = total
                                    }
                                    results = found
                                    scanning = false
                                    scanFinished = true
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Найти телевизоры в сети")
                        }
                    }
                }
            }

            if (scanFinished && results.isEmpty() && !scanning) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "По сети ничего не нашлось. Частые причины: телевизор выключен или спит с закрытыми сетевыми портами, " +
                            "телефон в гостевой сети, а роутер изолирует устройства друг от друга. " +
                            "Включите ТВ, проверьте сеть — или добавьте его вручную по IP ниже.",
                        Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            results.forEach { found ->
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(brandColor(found.brand)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                brandShort(found.brand),
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = if (brandShort(found.brand).length > 1) 13.sp else 18.sp,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                found.name.ifBlank { found.brand.displayName },
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                "${found.brand.displayName} · ${found.host}" +
                                    if (found.port > 0) ":${found.port}" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (found.model.isNotBlank()) {
                                Text(
                                    found.model,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Button(onClick = { addDiscovered(found) }) {
                            Text("Добавить")
                        }
                    }
                }
            }
        }

        // Ручное добавление / редактирование
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = MaterialTheme.shapes.extraLarge,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    if (editing != null) "Настройки телевизора" else "Вручную по марке и IP",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Brand.entries.forEach { b ->
                        FilterChip(
                            selected = brand == b,
                            onClick = { brand = b },
                            label = { Text(b.displayName) },
                        )
                    }
                }
                Text(
                    brand.hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Название") },
                    placeholder = { Text("Например: Гостиная") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (brand == Brand.IR_UNIVERSAL) {
                    Text(
                        "ИК-набор кодов под ваш телевизор:",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            "samsung" to "Samsung",
                            "lg" to "LG",
                            "sony" to "Sony (SIRC)",
                            "tcl" to "TCL",
                        ).forEach { (code, label) ->
                            FilterChip(
                                selected = irSet == code,
                                onClick = { irSet = code },
                                label = { Text(label) },
                            )
                        }
                    }
                    if (!hasIr) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                Modifier.padding(12.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Icon(
                                    Icons.Filled.Warning,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "На этом телефоне нет ИК-излучателя, поэтому ИК-режим не заработает. " +
                                        "ИК-пульты встроены во многие модели Xiaomi/Poco/Huawei/Honor и старые Samsung. " +
                                        "Для этого телефона используйте сетевой режим.",
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it },
                        label = { Text("IP телевизора") },
                        placeholder = { Text("192.168.1.50") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = portText,
                        onValueChange = { portText = it.filter { c -> c.isDigit() } },
                        label = { Text("Порт (необязательно)") },
                        placeholder = { Text(brand.defaultPort.toString()) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = mac,
                        onValueChange = { mac = it },
                        label = { Text("MAC-адрес (для включения по сети)") },
                        placeholder = { Text("AA:BB:CC:DD:EE:FF") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = model,
                        onValueChange = { model = it },
                        label = { Text("Модель (необязательно)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    when (brand) {
                        Brand.SONY -> {
                            OutlinedTextField(
                                value = psk,
                                onValueChange = { psk = it },
                                label = { Text("Pre-Shared Key (IP Control)") },
                                supportingText = { Text("Тот же ключ, что задан в настройках сети ТВ") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = token,
                                onValueChange = { token = it },
                                label = { Text("Cookie сессии (если сопрягали по PIN)") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Brand.SAMSUNG -> {
                            OutlinedTextField(
                                value = token,
                                onValueChange = { token = it },
                                label = { Text("Token сопряжения (если уже есть)") },
                                supportingText = { Text("Обычно не нужен: приложение само получит token при первом подключении") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Brand.LG -> {
                            OutlinedTextField(
                                value = clientKey,
                                onValueChange = { clientKey = it },
                                label = { Text("Client-key (если уже есть)") },
                                supportingText = { Text("Получается при сопряжении по PIN с экрана ТВ") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Brand.PHILIPS -> {
                            OutlinedTextField(
                                value = clientKey,
                                onValueChange = { clientKey = it },
                                label = { Text("Device ID (если уже есть)") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = token,
                                onValueChange = { token = it },
                                label = { Text("Auth key (если уже есть)") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Brand.HISENSE -> {
                            OutlinedTextField(
                                value = clientKey,
                                onValueChange = { clientKey = it },
                                label = { Text("Client ID (если уже есть)") },
                                supportingText = { Text("Формат <mac>\$normal. Если пусто — сгенерируется автоматически") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Brand.ANDROID_TV -> {
                            Text(
                                "ADB-ключ телефона создастся автоматически при первом подключении и сохранится. " +
                                    "На экране ТВ нужно будет разрешить отладку с этого телефона.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Brand.ANDROID_TV2 -> {
                            Text(
                                "Это родной протокол Android TV Remote: при первом подключении ТВ покажет код " +
                                    "сопряжения из 6 символов — его нужно ввести в приложении. Ключ и сертификат " +
                                    "создадутся и сохранятся автоматически. Отладка ADB не нужна.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        else -> Unit
                    }
                }

                Text(
                    brand.tvSetupHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (!errorText.isNullOrBlank()) {
                    Text(
                        errorText ?: "",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = onCancel) {
                        Text("Отмена")
                    }
                    Button(
                        onClick = {
                            if (brand != Brand.IR_UNIVERSAL && host.isBlank()) {
                                errorText = "Укажите IP-адрес телевизора или запустите авто-поиск выше."
                                return@Button
                            }
                            if (brand == Brand.IR_UNIVERSAL && !hasIr) {
                                errorText = "На этом телефоне нет ИК-излучателя — выберите сетевой режим."
                                return@Button
                            }
                            errorText = null
                            val base = editing ?: TvProfile()
                            val finalName = name.ifBlank {
                                if (host.isNotBlank()) "${brand.displayName} (${host.trim()})"
                                else brand.displayName
                            }
                            val profile = base.copy(
                                name = finalName,
                                brand = brand,
                                host = host.trim(),
                                port = portText.toIntOrNull() ?: 0,
                                mac = mac.trim(),
                                model = model.trim(),
                                token = when (brand) {
                                    Brand.SAMSUNG, Brand.SONY, Brand.PHILIPS -> token
                                    else -> base.token
                                },
                                clientKey = when (brand) {
                                    Brand.LG, Brand.PHILIPS, Brand.HISENSE -> clientKey
                                    else -> base.clientKey
                                },
                                psk = if (brand == Brand.SONY) psk else base.psk,
                                irCodeSet = irSet,
                            )
                            val wasEditing = editing != null
                            state.saveProfile(profile)
                            if (!wasEditing) state.selectProfile(profile)
                            state.editingId = null
                            onSaved()
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (editing != null) "Сохранить" else "Добавить ТВ")
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}
