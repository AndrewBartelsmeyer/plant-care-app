package app.plantcare

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import android.os.Build
import app.plantcare.ui.AddPlantScreen
import app.plantcare.ui.EditPlantScreen
import app.plantcare.ui.PlantDetailScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.plantcare.ui.PlantListScreen
import app.plantcare.ui.PlantPopup
import app.plantcare.ui.SettingsScreen

class MainActivity : ComponentActivity() {
    private val viewModel: PlantViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        viewModel.attach(GoogleAuth(this))

        setContent {
            PlantTheme {
                var screen by rememberSaveable { mutableStateOf(Screen.LIST) }
                // ID of the plant "New plant like this" was opened from, if any.
                var addLikeId by rememberSaveable { mutableStateOf<String?>(null) }
                BackHandler(enabled = screen != Screen.LIST) {
                    screen = if (screen == Screen.EDIT) Screen.DETAIL else Screen.LIST
                }
                // Kept here so the list keeps its scroll position while other screens are open.
                val roomListState = rememberLazyListState()
                val flatListState = rememberLazyListState()

                when (screen) {
                    Screen.LIST, Screen.DETAIL, Screen.EDIT -> Box(Modifier.fillMaxSize()) {
                        val popupOpen = screen != Screen.LIST
                        val blur by animateDpAsState(if (popupOpen) 10.dp else 0.dp, label = "listBlur")
                        PlantListScreen(
                            viewModel = viewModel,
                            onAdd = { addLikeId = null; screen = Screen.ADD },
                            onSettings = { screen = Screen.SETTINGS },
                            onOpen = { viewModel.select(it); screen = Screen.DETAIL },
                            roomListState = roomListState,
                            flatListState = flatListState,
                            active = !popupOpen,
                            modifier = Modifier.blur(blur),
                        )
                        PlantPopup(
                            visible = popupOpen,
                            // Tapping outside closes the details, but never discards unsaved edits.
                            onDismiss = if (screen == Screen.DETAIL) ({ screen = Screen.LIST }) else null,
                        ) {
                            if (screen == Screen.EDIT) {
                                val st by viewModel.state.collectAsStateWithLifecycle()
                                val key by viewModel.selected.collectAsStateWithLifecycle()
                                val plant = viewModel.findSelected(st.plants, key)
                                if (plant == null) LaunchedEffect(Unit) { screen = Screen.LIST }
                                else EditPlantScreen(viewModel = viewModel, plant = plant, onDone = { screen = Screen.DETAIL })
                            } else {
                                PlantDetailScreen(
                                    viewModel = viewModel,
                                    onBack = { screen = Screen.LIST },
                                    onEdit = { screen = Screen.EDIT },
                                    onAddLike = { addLikeId = it.id; screen = Screen.ADD },
                                )
                            }
                        }
                    }
                    Screen.ADD -> {
                        val st by viewModel.state.collectAsStateWithLifecycle()
                        AddPlantScreen(
                            viewModel = viewModel,
                            template = st.plants.find { it.id == addLikeId },
                            onDone = { screen = Screen.LIST },
                        )
                    }
                    Screen.SETTINGS -> SettingsScreen(viewModel = viewModel, onDone = { screen = Screen.LIST })
                }
            }
        }
    }
}

enum class Screen { LIST, ADD, SETTINGS, DETAIL, EDIT }

@Composable
fun PlantTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme(primary = Color(0xFF81C784))
        else -> lightColorScheme(primary = Color(0xFF2E7D32))
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
