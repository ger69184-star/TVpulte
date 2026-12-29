package com.tvpulte.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tvpulte.app.model.Brand
import com.tvpulte.app.model.TvProfile
import com.tvpulte.app.remote.Discovery
import com.tvpulte.app.remote.RemoteFactory

fun brandColor(brand: Brand): Color = when (brand) {
    Brand.SAMSUNG -> Color(0xFF2F6BFF)
    Brand.LG -> Color(0xFFD62F4F)
    Brand.SONY -> Color(0xFF5A5A5A)
    Brand.PHILIPS -> Color(0xFF0098D8)
    Brand.PANASONIC -> Color(0xFF005EB8)
    Brand.HISENSE -> Color(0xFF6DBE45)
    Brand.ROKU -> Color(0xFF6C3CE9)
    Brand.ANDROID_TV -> Color(0xFF2FA866)
    Brand.ANDROID_TV2 -> Color(0xFF1DB954)
    Brand.IR_UNIVERSAL -> Color(0xFFE07B00)
}

fun brandShort(brand: Brand): String = when (brand) {
    Brand.LG -> "LG"
    Brand.ANDROID_TV -> "TV"
    Brand.ANDROID_TV2 -> "ATV"
    Brand.IR_UNIVERSAL -> "IR"
    Brand.SONY -> "S"
    else -> brand.displayName.firstOrNull()?.toString() ?: "TV"
}

@Composable
fun TvListScreen(
    state: AppUiState,
    onOpenRemote: () -> Unit,
    onAdd: () -> Unit,
    onEdit: (TvProfile) -> Unit,
) {
    var deleting by remember { mutableStateOf<TvProfile?>(null) }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            text = "Мои телевизоры",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (state.profiles.isEmpty()) {
                "Добавьте ТВ вашей марки — пульт сам выберет протокол: Samsung, LG, Sony, Philips, Panasonic, Hisense, Roku, Android TV или обычный ИК."
            } else {
                "Телефон и телевизор должны быть в одной домашней сети Wi-Fi (для ИК-режима сеть не нужна)."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))

        if (state.profiles.isEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        Icons.Filled.SettingsRemote,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(72.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Пока нет ни одного ТВ",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Нажмите «Найти телевизор» — приложение просканирует сеть и само определит марку. " +
                            "Если ТВ не найдётся (например, он в режиме сна с закрытыми портами), можно добавить его вручную по IP.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = onAdd) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Найти телевизор")
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(state.profiles, key = { it.id }) { profile ->
                    TvCard(
                        profile = profile,
                        selected = profile.id == state.selectedId,
                        onClick = {
                            state.selectProfile(profile)
                            onOpenRemote()
                        },
                        onEdit = { onEdit(profile) },
                        onDelete = { deleting = profile },
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onAdd,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Добавить телевизор")
            }
        }
    }

    deleting?.let { profile ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Удалить ТВ?") },
            text = {
                Text("Телевизор «${profile.name.ifBlank { profile.brand.displayName }}» и его ключи сопряжения будут удалены из приложения.")
            },
            confirmButton = {
                TextButton(onClick = {
                    state.deleteProfile(profile)
                    deleting = null
                }) {
                    Text("Удалить")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text("Отмена") }
            },
        )
    }
}

@Composable
private fun TvCard(
    profile: TvProfile,
    selected: Boolean,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    var online by remember(profile.id, profile.host, profile.port) { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(profile.id, profile.host, profile.port) {
        online = if (profile.brand == Brand.IR_UNIVERSAL) {
            RemoteFactory.hasIrEmitter(context)
        } else {
            Discovery.isHostOnline(profile.host, profile.effectivePort())
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() },
    ) {
        Row(
            Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(brandColor(profile.brand)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    brandShort(profile.brand),
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    profile.name.ifBlank { profile.brand.displayName },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                val secondLine = when {
                    profile.brand == Brand.IR_UNIVERSAL ->
                        "ИК-набор: ${profile.irCodeSet}"
                    profile.model.isNotBlank() ->
                        "${profile.model} · ${profile.host}"
                    else -> profile.host
                }
                Text(
                    secondLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    profile.brand.hint +
                        if (selected) " · выбран" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box(
                Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(
                        when (online) {
                            true -> Color(0xFF3DDC84)
                            false -> Color(0xFF8A93A6)
                            null -> Color(0xFF39445E)
                        }
                    )
            )
            IconButton(onClick = onEdit) {
                Icon(
                    Icons.Filled.Edit,
                    contentDescription = "Редактировать",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = "Удалить",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
