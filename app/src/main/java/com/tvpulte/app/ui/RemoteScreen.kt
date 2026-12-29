package com.tvpulte.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tvpulte.app.model.AppCatalog
import com.tvpulte.app.model.Brand
import com.tvpulte.app.model.ConnectionState
import com.tvpulte.app.model.RemoteKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
private fun PressableBox(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
    bg: Color,
    onClick: () -> Unit,
    repeat: Boolean = false,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    if (repeat) {
        val pressed by interaction.collectIsPressedAsState()
        LaunchedEffect(pressed) {
            if (pressed) {
                onClick()
                while (true) {
                    delay(260)
                    onClick()
                }
            }
        }
    }
    Box(
        modifier
            .clip(shape)
            .background(bg)
            .clickable(interactionSource = interaction, indication = null) { if (!repeat) onClick() },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** Плоская кнопка с текстовой подписью — как подписи на плитках штатного пульта. */
@Composable
private fun LabelButton(
    modifier: Modifier = Modifier,
    label: String,
    fontSize: Int = 13,
    onClick: () -> Unit,
) {
    PressableBox(
        modifier = modifier.height(46.dp),
        shape = RoundedCornerShape(14.dp),
        bg = Color(0xFF232B3D),
        onClick = onClick,
    ) {
        Text(label, fontSize = fontSize.sp, color = Color(0xFFE8ECF5), fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun IconPill(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    PressableBox(
        modifier = modifier.height(52.dp),
        shape = RoundedCornerShape(18.dp),
        bg = Color(0xFF232B3D),
        onClick = onClick,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = label, tint = Color(0xFFE8ECF5), modifier = Modifier.size(20.dp))
            Text(label, fontSize = 10.sp, color = Color(0xFFA7B0C4))
        }
    }
}

/**
 * Пульт в раскладке штатного Rubin RB-19SL2U (тот же порядок зон):
 * питание/вход/звук, цифровой блок, P.MODE/S.MODE, меню/выход,
 * D-pad с рокерами громкости и каналов по бокам, FAV/INFO,
 * AUDIO/SUBTITLE/P.SIZE/SLEEP, медиаблок с A-B и GOTO, цветные клавиши.
 *
 * Каждая кнопка ведёт в общий [RemoteKey], а протокол сам решает, есть ли
 * у неё аналог (у Android TV Remote v2 аналоги есть почти у всех).
 */
@Composable
fun RemoteScreen(
    state: AppUiState,
    onGoList: () -> Unit,
    onAdd: () -> Unit,
) {
    val profile = state.selectedProfile
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current

    if (profile == null) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                Icons.Filled.SettingsRemote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(72.dp),
            )
            Spacer(Modifier.height(16.dp))
            Text("Сначала выберите телевизор", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Text(
                "В списке «Мои ТВ» можно добавить телевизор любого бренда — по сети или по ИК-порту телефона.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = onAdd) { Text("Добавить телевизор") }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onGoList) { Text("К списку моих ТВ") }
        }
        return
    }

    val session = state.session
    val connState by session.state.collectAsState()
    val status by session.status.collectAsState()

    fun send(key: RemoteKey) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        scope.launch { session.sendKey(key) }
    }

    // При открытии пульта сразу подключаемся к выбранному ТВ.
    LaunchedEffect(profile.id) {
        if (connState == ConnectionState.DISCONNECTED || connState == ConnectionState.ERROR) {
            session.connect()
        }
    }

    var textInput by remember(profile.id) { mutableStateOf("") }

    val supportsApps = profile.brand != Brand.IR_UNIVERSAL && profile.brand != Brand.PANASONIC
    val supportsText = profile.brand == Brand.SAMSUNG || profile.brand == Brand.LG ||
        profile.brand == Brand.ROKU || profile.brand == Brand.ANDROID_TV || profile.brand == Brand.ANDROID_TV2

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Шапка: какой ТВ активен и статус соединения
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(brandColor(profile.brand)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    brandShort(profile.brand),
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    profile.name.ifBlank { profile.brand.displayName },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    "${profile.brand.displayName} · ${if (profile.brand == Brand.IR_UNIVERSAL) "ИК-режим" else profile.host}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onGoList) { Text("Сменить ТВ") }
        }

        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(
                        when (connState) {
                            ConnectionState.CONNECTED -> Color(0xFF3DDC84)
                            ConnectionState.CONNECTING, ConnectionState.WAITING_FOR_TV -> Color(0xFFFFC107)
                            ConnectionState.ERROR -> Color(0xFFFF5252)
                            ConnectionState.DISCONNECTED -> Color(0xFF8A93A6)
                        }
                    )
            )
            Spacer(Modifier.width(8.dp))
            Text(
                status,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (connState != ConnectionState.CONNECTED && profile.brand != Brand.IR_UNIVERSAL) {
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { scope.launch { session.connect() } },
                enabled = connState != ConnectionState.CONNECTING,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp),
            ) {
                Text(
                    when (connState) {
                        ConnectionState.WAITING_FOR_TV -> "Телевизор ждёт подтверждения — подключить ещё раз"
                        ConnectionState.CONNECTING -> "Подключение…"
                        else -> "Подключить"
                    }
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        // Корпус пульта (раскладка Rubin RB-19SL2U)
        Box(
            Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(40.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFF1B2233), Color(0xFF111623), Color(0xFF0C0F16))
                    )
                )
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), RoundedCornerShape(40.dp))
                .padding(horizontal = 18.dp, vertical = 20.dp),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 1) POWER | SOURCE | MUTE
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PressableBox(
                        modifier = Modifier.size(58.dp),
                        shape = CircleShape,
                        bg = Color(0xFFE53935),
                        onClick = { send(RemoteKey.POWER) },
                    ) {
                        Icon(
                            Icons.Filled.PowerSettingsNew,
                            contentDescription = "Питание",
                            tint = Color.White,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    PressableBox(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(24.dp),
                        bg = Color(0xFF232B3D),
                        onClick = { send(RemoteKey.SOURCE) },
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Filled.Cast,
                                contentDescription = "Вход",
                                tint = Color(0xFFE8ECF5),
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("SOURCE", fontSize = 13.sp, color = Color(0xFFE8ECF5), fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    PressableBox(
                        modifier = Modifier.size(58.dp),
                        shape = CircleShape,
                        bg = Color(0xFF2E7D32),
                        onClick = { send(RemoteKey.MUTE) },
                    ) {
                        Icon(
                            Icons.Filled.VolumeOff,
                            contentDescription = "Без звука",
                            tint = Color.White,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("POWER", fontSize = 9.sp, color = Color(0xFFA7B0C4), modifier = Modifier.padding(start = 14.dp))
                    Text("MUTE", fontSize = 9.sp, color = Color(0xFFA7B0C4), modifier = Modifier.padding(end = 16.dp))
                }

                // 2) Цифровой блок: 1–9, – 0 REPEAT
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val digitRows = listOf(
                        listOf("1", "2", "3"),
                        listOf("4", "5", "6"),
                        listOf("7", "8", "9"),
                    )
                    digitRows.forEach { row ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            row.forEach { digit ->
                                PressableBox(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp),
                                    shape = RoundedCornerShape(24.dp),
                                    bg = Color(0xFF232B3D),
                                    onClick = { send(digitKey(digit)) },
                                ) {
                                    Text(digit, fontSize = 18.sp, color = Color(0xFFE8ECF5))
                                }
                            }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PressableBox(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                            shape = RoundedCornerShape(24.dp),
                            bg = Color(0xFF232B3D),
                            onClick = { send(RemoteKey.DASH) },
                        ) {
                            Text("–", fontSize = 18.sp, color = Color(0xFFE8ECF5))
                        }
                        PressableBox(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                            shape = RoundedCornerShape(24.dp),
                            bg = Color(0xFF232B3D),
                            onClick = { send(RemoteKey.DIGIT_0) },
                        ) {
                            Text("0", fontSize = 18.sp, color = Color(0xFFE8ECF5))
                        }
                        PressableBox(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                            shape = RoundedCornerShape(24.dp),
                            bg = Color(0xFF232B3D),
                            onClick = { send(RemoteKey.LAST_CHANNEL) },
                        ) {
                            Text("REPEAT", fontSize = 11.sp, color = Color(0xFFE8ECF5), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                // 3) P.MODE | S.MODE
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    LabelButton(Modifier.weight(1f), "P.MODE") { send(RemoteKey.SETTINGS) }
                    LabelButton(Modifier.weight(1f), "S.MODE") { send(RemoteKey.AUDIO_TRACK) }
                }

                // 4) MENU | EXIT
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    LabelButton(Modifier.weight(1f), "MENU") { send(RemoteKey.MENU) }
                    LabelButton(Modifier.weight(1f), "EXIT") { send(RemoteKey.EXIT) }
                }

                // 5) VOL-рокер | D-pad | CH-рокер
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Rocker(
                        label = "VOL",
                        onPlus = { send(RemoteKey.VOL_UP) },
                        onMinus = { send(RemoteKey.VOL_DOWN) },
                    )
                    Box(
                        Modifier.size(216.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .clip(CircleShape)
                                .background(Color(0xFF202839))
                                .border(1.dp, Color(0xFF39445E), CircleShape)
                        )
                        PressableBox(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 8.dp)
                                .size(52.dp),
                            shape = CircleShape,
                            bg = Color.Transparent,
                            onClick = { send(RemoteKey.UP) },
                            repeat = true,
                        ) {
                            Icon(
                                Icons.Filled.KeyboardArrowUp,
                                contentDescription = "Вверх",
                                tint = Color.White,
                                modifier = Modifier.size(36.dp),
                            )
                        }
                        PressableBox(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 8.dp)
                                .size(52.dp),
                            shape = CircleShape,
                            bg = Color.Transparent,
                            onClick = { send(RemoteKey.DOWN) },
                            repeat = true,
                        ) {
                            Icon(
                                Icons.Filled.KeyboardArrowDown,
                                contentDescription = "Вниз",
                                tint = Color.White,
                                modifier = Modifier.size(36.dp),
                            )
                        }
                        PressableBox(
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .padding(start = 8.dp)
                                .size(52.dp),
                            shape = CircleShape,
                            bg = Color.Transparent,
                            onClick = { send(RemoteKey.LEFT) },
                            repeat = true,
                        ) {
                            Icon(
                                Icons.Filled.KeyboardArrowLeft,
                                contentDescription = "Влево",
                                tint = Color.White,
                                modifier = Modifier.size(36.dp),
                            )
                        }
                        PressableBox(
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .padding(end = 8.dp)
                                .size(52.dp),
                            shape = CircleShape,
                            bg = Color.Transparent,
                            onClick = { send(RemoteKey.RIGHT) },
                            repeat = true,
                        ) {
                            Icon(
                                Icons.Filled.KeyboardArrowRight,
                                contentDescription = "Вправо",
                                tint = Color.White,
                                modifier = Modifier.size(36.dp),
                            )
                        }
                        PressableBox(
                            modifier = Modifier.size(84.dp),
                            shape = CircleShape,
                            bg = MaterialTheme.colorScheme.primary,
                            onClick = { send(RemoteKey.ENTER) },
                        ) {
                            Text("OK", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }
                    Rocker(
                        label = "CH",
                        onPlus = { send(RemoteKey.CH_UP) },
                        onMinus = { send(RemoteKey.CH_DOWN) },
                    )
                }

                // 6) Назад / Домой / Гид / Поиск
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    IconPill(
                        Modifier.weight(1f),
                        Icons.AutoMirrored.Filled.ArrowBack,
                        "Назад",
                    ) { send(RemoteKey.BACK) }
                    IconPill(
                        Modifier.weight(1f),
                        Icons.Filled.Home,
                        "Домой",
                    ) { send(RemoteKey.HOME) }
                    PressableBox(
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp),
                        shape = RoundedCornerShape(18.dp),
                        bg = Color(0xFF232B3D),
                        onClick = { send(RemoteKey.GUIDE) },
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Filled.Menu, "Гид программ", tint = Color(0xFFE8ECF5), modifier = Modifier.size(20.dp))
                            Text("Гид", fontSize = 10.sp, color = Color(0xFFA7B0C4))
                        }
                    }
                    PressableBox(
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp),
                        shape = RoundedCornerShape(18.dp),
                        bg = Color(0xFF232B3D),
                        onClick = { send(RemoteKey.SEARCH) },
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                Icons.Filled.Cast, "Поиск",
                                tint = Color(0xFFE8ECF5), modifier = Modifier.size(20.dp),
                            )
                            Text("Поиск", fontSize = 10.sp, color = Color(0xFFA7B0C4))
                        }
                    }
                }

                // 7) FAV- | FAV | FAV+ | INFO
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LabelButton(Modifier.weight(1f), "FAV-", fontSize = 12) { send(RemoteKey.FAV_DOWN) }
                    LabelButton(Modifier.weight(1f), "FAV", fontSize = 12) { send(RemoteKey.FAVORITE) }
                    LabelButton(Modifier.weight(1f), "FAV+", fontSize = 12) { send(RemoteKey.FAV_UP) }
                    LabelButton(Modifier.weight(1f), "INFO", fontSize = 12) { send(RemoteKey.INFO) }
                }

                // 8) AUDIO | SUBTITLE | P.SIZE | SLEEP
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LabelButton(Modifier.weight(1f), "AUDIO", fontSize = 11) { send(RemoteKey.AUDIO_TRACK) }
                    LabelButton(Modifier.weight(1f), "SUBTITLE", fontSize = 10) { send(RemoteKey.SUBTITLE) }
                    LabelButton(Modifier.weight(1f), "P.SIZE", fontSize = 11) { send(RemoteKey.P_SIZE) }
                    LabelButton(Modifier.weight(1f), "SLEEP", fontSize = 11) { send(RemoteKey.SLEEP) }
                }

                // 9) Медиа: перемотка, play/pause, стоп, треки, A-B, GOTO
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PressableBox(
                        Modifier.size(52.dp), CircleShape, Color(0xFF232B3D),
                        onClick = { send(RemoteKey.REW) },
                    ) {
                        Icon(Icons.Filled.FastRewind, "Перемотка назад", tint = Color(0xFFE8ECF5))
                    }
                    PressableBox(
                        Modifier.size(68.dp), CircleShape, MaterialTheme.colorScheme.primary,
                        onClick = { send(RemoteKey.PLAY_PAUSE) },
                    ) {
                        Icon(
                            Icons.Filled.PlayArrow, "Играть / пауза",
                            tint = Color.White, modifier = Modifier.size(34.dp),
                        )
                    }
                    PressableBox(
                        Modifier.size(52.dp), CircleShape, Color(0xFF232B3D),
                        onClick = { send(RemoteKey.FF) },
                    ) {
                        Icon(Icons.Filled.FastForward, "Вперёд", tint = Color(0xFFE8ECF5))
                    }
                    PressableBox(
                        Modifier.size(52.dp), CircleShape, Color(0xFF232B3D),
                        onClick = { send(RemoteKey.STOP) },
                    ) {
                        Icon(Icons.Filled.Stop, "Стоп", tint = Color(0xFFE8ECF5))
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PressableBox(
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp),
                        shape = RoundedCornerShape(14.dp),
                        bg = Color(0xFF232B3D),
                        onClick = { send(RemoteKey.PREV) },
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.SkipPrevious, "Предыдущий", tint = Color(0xFFE8ECF5), modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("PREV", fontSize = 11.sp, color = Color(0xFFE8ECF5), fontWeight = FontWeight.SemiBold)
                        }
                    }
                    LabelButton(Modifier.weight(1f), "A-B") { send(RemoteKey.A_B) }
                    LabelButton(Modifier.weight(1f), "GOTO") { send(RemoteKey.GOTO) }
                    PressableBox(
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp),
                        shape = RoundedCornerShape(14.dp),
                        bg = Color(0xFF232B3D),
                        onClick = { send(RemoteKey.NEXT) },
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.SkipNext, "Следующий", tint = Color(0xFFE8ECF5), modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("NEXT", fontSize = 11.sp, color = Color(0xFFE8ECF5), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                // 10) Цветные клавиши
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    ColorDot(Color(0xFFE53935), "R") { send(RemoteKey.RED) }
                    ColorDot(Color(0xFF43A047), "G") { send(RemoteKey.GREEN) }
                    ColorDot(Color(0xFFFDD835), "Y") { send(RemoteKey.YELLOW) }
                    ColorDot(Color(0xFF1E88E5), "B") { send(RemoteKey.BLUE) }
                }

                // Фирменные команды
                when (profile.brand) {
                    Brand.PHILIPS -> {
                        PressableBox(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                            shape = RoundedCornerShape(16.dp),
                            bg = Color(0xFF3A2E12),
                            onClick = {
                                scope.launch { session.extraCommand("philips_ambilight") }
                            },
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Filled.Lightbulb,
                                    contentDescription = "Ambilight",
                                    tint = Color(0xFFFFC107),
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Ambilight вкл/выкл", color = Color(0xFFFFE082), fontSize = 14.sp)
                            }
                        }
                    }
                    Brand.SONY -> {
                        LabelButton(
                            Modifier.fillMaxWidth(),
                            "Выключить экран (Display)",
                        ) {
                            scope.launch { session.extraCommand("sony_picture_off") }
                        }
                    }
                    else -> Unit
                }

                // Печать текста с телефона в ТВ
                if (supportsText) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = textInput,
                            onValueChange = { textInput = it },
                            label = { Text("Текст для ТВ") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        PressableBox(
                            Modifier.size(48.dp),
                            CircleShape,
                            MaterialTheme.colorScheme.primary,
                            onClick = {
                                val t = textInput
                                if (t.isNotBlank()) {
                                    scope.launch { session.sendText(t) }
                                }
                            },
                        ) {
                            Icon(Icons.Filled.Send, "Отправить текст", tint = Color.White)
                        }
                    }
                }
            }
        }

        // Приложения
        if (supportsApps) {
            Spacer(Modifier.height(18.dp))
            Text(
                "Приложения на ТВ",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.Start),
            )
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(AppCatalog.shortcuts) { app ->
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(20.dp),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp, MaterialTheme.colorScheme.outline,
                        ),
                        modifier = Modifier
                            .width(92.dp)
                            .height(84.dp)
                            .clickable {
                                scope.launch { session.launchApp(app) }
                            },
                    ) {
                        Column(
                            Modifier
                                .fillMaxSize()
                                .padding(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                app.symbol.ifBlank { app.label.take(1) },
                                color = Color(app.colorHex),
                                fontWeight = FontWeight.Bold,
                                fontSize = 20.sp,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                app.label,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(18.dp))

        // Подсказка по настройке именно этого бренда на ТВ
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    "Как включить управление на ТВ",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    profile.brand.tvSetupHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (profile.brand == Brand.IR_UNIVERSAL) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Держите верхнюю кромку телефона направленной на телевизор. Громкость и каналы можно удерживать пальцем — повтор будет автоматическим.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    Modifier.padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Filled.VolumeUp,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "Удерживайте кнопки громкости, каналов и стрелки — команды повторяются сами.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Rocker(
    label: String,
    onPlus: () -> Unit,
    onMinus: () -> Unit,
) {
    Column(
        Modifier
            .width(62.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xFF232B3D))
            .border(1.dp, Color(0xFF39445E), RoundedCornerShape(24.dp)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PressableBox(
            modifier = Modifier
                .fillMaxWidth()
                .height(72.dp),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            bg = Color.Transparent,
            onClick = onPlus,
            repeat = true,
        ) {
            Icon(Icons.Filled.Add, contentDescription = "Больше", tint = Color.White, modifier = Modifier.size(26.dp))
        }
        Text(label, fontSize = 9.sp, color = Color(0xFFA7B0C4), fontWeight = FontWeight.SemiBold)
        PressableBox(
            modifier = Modifier
                .fillMaxWidth()
                .height(72.dp),
            shape = RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp),
            bg = Color.Transparent,
            onClick = onMinus,
            repeat = true,
        ) {
            Icon(Icons.Filled.Remove, contentDescription = "Меньше", tint = Color.White, modifier = Modifier.size(26.dp))
        }
    }
}

@Composable
private fun ColorDot(color: Color, letter: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(color)
            .border(2.dp, Color.White.copy(alpha = 0.25f), CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(letter, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
    }
}

private fun digitKey(digit: String): RemoteKey = when (digit) {
    "1" -> RemoteKey.DIGIT_1
    "2" -> RemoteKey.DIGIT_2
    "3" -> RemoteKey.DIGIT_3
    "4" -> RemoteKey.DIGIT_4
    "5" -> RemoteKey.DIGIT_5
    "6" -> RemoteKey.DIGIT_6
    "7" -> RemoteKey.DIGIT_7
    "8" -> RemoteKey.DIGIT_8
    "9" -> RemoteKey.DIGIT_9
    else -> RemoteKey.DIGIT_0
}
