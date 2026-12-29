package com.tvpulte.app.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.tvpulte.app.data.TvRepository
import com.tvpulte.app.model.Brand
import com.tvpulte.app.model.ConnectionState
import com.tvpulte.app.model.TvProfile
import com.tvpulte.app.remote.RemoteSession
import kotlinx.coroutines.launch

private enum class Tab { TVS, REMOTE, ADD, SETTINGS }

/**
 * Состояние приложения на уровне экрана: список ТВ, выбор, сессия пульта.
 * Живёт в единственном экземпляре на всё окно (remember в корне).
 */
class AppUiState(context: Context) {
    private val appContext: Context = context.applicationContext
    private val repository = TvRepository(appContext)

    val profiles = mutableStateListOf<TvProfile>().apply { addAll(repository.loadAll()) }

    var selectedId by mutableStateOf(TvRepository.loadSelectedId(appContext))
    var editingId by mutableStateOf<String?>(null)

    val session = RemoteSession(appContext) { updated ->
        val idx = profiles.indexOfFirst { it.id == updated.id }
        if (idx >= 0) profiles[idx] = updated else profiles.add(updated)
        repository.saveAll(profiles)
    }

    val selectedProfile: TvProfile?
        get() = profiles.firstOrNull { it.id == selectedId }

    val editingProfile: TvProfile?
        get() = profiles.firstOrNull { it.id == editingId }

    init {
        selectedProfile?.let { session.select(it) }
    }

    fun selectProfile(profile: TvProfile) {
        selectedId = profile.id
        TvRepository.saveSelectedId(appContext, profile.id)
        session.select(profile)
    }

    fun saveProfile(profile: TvProfile) {
        repository.upsert(profile, profiles)
        if (selectedId == profile.id) {
            session.select(profile)
        }
    }

    fun deleteProfile(profile: TvProfile) {
        repository.delete(profile, profiles)
        if (selectedId == profile.id) {
            val next = profiles.firstOrNull()
            selectedId = next?.id
            TvRepository.saveSelectedId(appContext, next?.id)
            if (next != null) session.select(next) else session.close()
        }
        if (editingId == profile.id) editingId = null
    }

    fun clearPairing(profile: TvProfile) {
        val cleared = profile.copy(
            token = "", clientKey = "", psk = "",
            atvPrivateKey = "", atvCert = "",
        )
        saveProfile(cleared)
    }
}

@Composable
fun TvApp() {
    val context = LocalContext.current
    val state = remember { AppUiState(context) }
    var tab by remember { mutableStateOf(Tab.TVS) }
    var pinDialogOpen by remember { mutableStateOf(false) }

    val pinCounter by state.session.pinRequestCounter.collectAsState()
    val connState by state.session.state.collectAsState()

    LaunchedEffect(pinCounter) {
        if (pinCounter > 0 && connState == ConnectionState.WAITING_FOR_TV) {
            pinDialogOpen = true
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                NavigationBarItem(
                    selected = tab == Tab.TVS,
                    onClick = { tab = Tab.TVS },
                    icon = { Icon(Icons.Filled.Tv, contentDescription = "Мои ТВ") },
                    label = { Text("Мои ТВ") },
                )
                NavigationBarItem(
                    selected = tab == Tab.REMOTE,
                    onClick = { tab = Tab.REMOTE },
                    icon = { Icon(Icons.Filled.SettingsRemote, contentDescription = "Пульт") },
                    label = { Text("Пульт") },
                )
                NavigationBarItem(
                    selected = tab == Tab.ADD,
                    onClick = {
                        state.editingId = null
                        tab = Tab.ADD
                    },
                    icon = { Icon(Icons.Filled.Add, contentDescription = "Добавить") },
                    label = { Text("Добавить") },
                )
                NavigationBarItem(
                    selected = tab == Tab.SETTINGS,
                    onClick = { tab = Tab.SETTINGS },
                    icon = { Icon(Icons.Filled.Settings, contentDescription = "Настройки") },
                    label = { Text("Настройки") },
                )
            }
        },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when (tab) {
                Tab.TVS -> TvListScreen(
                    state = state,
                    onOpenRemote = { tab = Tab.REMOTE },
                    onAdd = {
                        state.editingId = null
                        tab = Tab.ADD
                    },
                    onEdit = { profile ->
                        state.editingId = profile.id
                        tab = Tab.ADD
                    },
                )
                Tab.REMOTE -> RemoteScreen(
                    state = state,
                    onGoList = { tab = Tab.TVS },
                    onAdd = { tab = Tab.ADD },
                )
                Tab.ADD -> AddTvScreen(
                    state = state,
                    onSaved = { tab = Tab.REMOTE },
                    onCancel = { tab = Tab.TVS },
                )
                Tab.SETTINGS -> SettingsScreen(state = state)
            }
        }
    }

    if (pinDialogOpen) {
        PinDialog(
            state = state,
            onDismiss = { pinDialogOpen = false },
        )
    }
}

@Composable
private fun PinDialog(state: AppUiState, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val error by state.session.pinError.collectAsState()
    val profileForDialog = state.selectedProfile
    val isAtvRemote = profileForDialog?.brand == Brand.ANDROID_TV2
    val pinValid = if (isAtvRemote) {
        pin.trim().uppercase().let { code ->
            code.length == 6 && code.all { it in '0'..'9' || it in 'A'..'F' }
        }
    } else {
        pin.length >= 4
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Код с экрана ТВ") },
        text = {
            Column {
                val profile = state.selectedProfile
                Text(
                    if (isAtvRemote) {
                        "Телевизор показывает код сопряжения из 6 символов (буквы и цифры, например A3F9C2). Введите его точно как на экране — после этого телефон и ТВ запомнят друг друга."
                    } else if (profile != null) {
                        "Телевизор «${profile.name}» показывает PIN-код на экране. Введите его здесь — приложение сохранит ключ сопряжения и больше не будет спрашивать."
                    } else {
                        "Телевизор показывает PIN-код на экране. Введите его здесь."
                    }
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = pin,
                    onValueChange = { v ->
                        pin = if (isAtvRemote) {
                            v.filter { it.isLetterOrDigit() }.uppercase().take(6)
                        } else {
                            v.filter { it.isDigit() }.take(8)
                        }
                    },
                    label = { Text(if (isAtvRemote) "Код сопряжения (6 символов)" else "PIN-код") },
                    placeholder = { Text(if (isAtvRemote) "Например, A3F9C2" else "") },
                    singleLine = true,
                    // Код Android TV не прячем: его нужно сверять с экраном буква в букву.
                    visualTransformation = if (isAtvRemote) {
                        androidx.compose.ui.text.input.VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (isAtvRemote) KeyboardType.Ascii else KeyboardType.NumberPassword
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!error.isNullOrBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = error ?: "",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (busy) {
                    Spacer(Modifier.height(8.dp))
                    Text("Отправляем код телевизору…")
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = pinValid && !busy,
                onClick = {
                    busy = true
                    scope.launch {
                        val ok = state.session.pairWithPin(pin)
                        busy = false
                        if (ok) {
                            pin = ""
                            onDismiss()
                        }
                    }
                },
            ) {
                Text("Подключить")
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) {
                Text("Позже")
            }
        },
    )
}
