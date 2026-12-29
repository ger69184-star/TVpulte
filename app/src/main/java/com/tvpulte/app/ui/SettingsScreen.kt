package com.tvpulte.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tvpulte.app.data.AppLog
import com.tvpulte.app.model.Brand
import com.tvpulte.app.remote.Discovery
import com.tvpulte.app.remote.RemoteFactory

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            content()
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(150.dp),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
fun SettingsScreen(state: AppUiState) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val logLines by AppLog.lines.collectAsState()
    val hasIr = remember { RemoteFactory.hasIrEmitter(context) }
    val localIp = remember {
        Discovery.localIpv4(context.applicationContext)?.hostAddress ?: "не определён"
    }
    var confirmClearPairing by remember { mutableStateOf(false) }

    val selected = state.selectedProfile

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            "Настройки",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )

        SectionCard("Телефон и сеть") {
            InfoRow("ИК-излучатель", if (hasIr) "есть — ИК-режим доступен" else "нет — только сетевой режим")
            InfoRow("IP телефона", localIp)
            Text(
                "Сетевые протоколы работают только в той же локальной сети, что и телевизор. " +
                    "Если роутер включает изоляцию клиентов Wi-Fi или гостевую сеть — пульт не увидит ТВ.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionCard("Выбранный телевизор") {
            if (selected == null) {
                Text(
                    "Телевизор не выбран. Добавьте ТВ на вкладке «Добавить».",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                InfoRow("Название", selected.name.ifBlank { selected.brand.displayName })
                InfoRow("Бренд", selected.brand.displayName)
                if (selected.brand != Brand.IR_UNIVERSAL) {
                    InfoRow("Адрес", selected.host)
                    if (selected.model.isNotBlank()) InfoRow("Модель", selected.model)
                    if (selected.mac.isNotBlank()) InfoRow("MAC", selected.mac)
                } else {
                    InfoRow("ИК-набор", selected.irCodeSet)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (selected.isPaired()) Icons.Filled.CheckCircle else Icons.Filled.Info,
                        contentDescription = null,
                        tint = if (selected.isPaired()) {
                            androidx.compose.ui.graphics.Color(0xFF3DDC84)
                        } else {
                            MaterialTheme.colorScheme.tertiary
                        },
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (selected.isPaired()) {
                            "Сопряжение выполнено и сохранено"
                        } else {
                            "Сопряжение ещё не выполнено — закончится при первом подключении"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                val hasSecrets = selected.token.isNotBlank() || selected.clientKey.isNotBlank() ||
                    selected.psk.isNotBlank()
                if (hasSecrets) {
                    OutlinedButton(
                        onClick = { confirmClearPairing = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.LinkOff, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Сбросить ключи сопряжения")
                    }
                    Text(
                        "Приложение забудет токены этого ТВ. При следующем подключении телевизор снова попросит подтверждение (Allow/PIN).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        SectionCard("Журнал диагностики") {
            Text(
                "Последние команды и ответы телевизора. Если что-то не работает — пришлите этот журнал разработчику, по нему сразу видно, на каком шаге обрыв.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Surface(
                color = MaterialTheme.colorScheme.background,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(12.dp)) {
                    if (logLines.isEmpty()) {
                        Text(
                            "Журнал пуст — попробуйте подключить телевизор на вкладке «Пульт».",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                        )
                    } else {
                        logLines.takeLast(120).forEach { line ->
                            Text(
                                line,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = {
                        clipboard.setText(AnnotatedString(logLines.joinToString("\n")))
                    },
                    enabled = logLines.isNotEmpty(),
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Копировать")
                }
                OutlinedButton(
                    onClick = { AppLog.clear() },
                    enabled = logLines.isNotEmpty(),
                ) {
                    Icon(Icons.Filled.DeleteSweep, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Очистить")
                }
            }
        }

        SectionCard("Какие телевизоры поддерживаются") {
            Brand.entries.forEach { brand ->
                InfoRow(brand.displayName, brand.hint)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "Для Hisense и Toshiba на VIDAA работает локальный MQTT старых прошивок; новым прошивкам нужен клиентский сертификат приложения RemoteNOW, который нельзя встроить в сторонний пульт. " +
                    "Android-модели Hisense/Sony/TCL/Philips при этом управляются по ADB, а любой ТВ — по ИК, если у телефона есть излучатель.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionCard("Ограничения и честности ради") {
            val bullets = listOf(
                "Единого протокола «для всех ТВ» не существует: приложение объединяет фирменные локальные протоколы каждого вендора и ИК-режим.",
                "Включение по сети (Wake-on-LAN) работает только если на ТВ включён сетевой standby — подсказка есть на экране пульта.",
                "Google TV с «Беспроводной отладкой» Android 12+ использует временный порт: для ADB нужен классический порт 5555 (режим отладки по сети).",
                "Samsung хранит только один токен удалённого управления: после сопряжения с этим пультом другие приложения могут потерять доступ.",
                "Philips на некоторых новых моделях отключает JointSpace по умолчанию — тогда используйте режим Android TV по ADB.",
                "Ключи сопряжения хранятся в памяти приложения на телефоне. Не ставьте этот телефон в чужие руки.",
                "Версия 1.0.0. Протоколы неофициальные (реверс-инжиниринг публичных интерфейсов ТВ), поэтому прошивка ТВ может что-то поменять — журнал диагностики поможет понять, что именно.",
            )
            bullets.forEach { text ->
                Row {
                    Text("•  ", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }

    if (confirmClearPairing && selected != null) {
        AlertDialog(
            onDismissRequest = { confirmClearPairing = false },
            title = { Text("Сбросить сопряжение?") },
            text = {
                Text("Токены телевизора «${selected.name}» будут удалены из приложения. Телевизор при следующем подключении снова покажет запрос на сопряжение.")
            },
            confirmButton = {
                TextButton(onClick = {
                    state.clearPairing(selected)
                    state.session.disconnect()
                    confirmClearPairing = false
                }) {
                    Text("Сбросить")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearPairing = false }) {
                    Text("Отмена")
                }
            },
        )
    }
}
