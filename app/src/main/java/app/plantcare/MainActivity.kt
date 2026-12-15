package app.plantcare

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import android.os.Build
import app.plantcare.ui.AddPlantScreen
import app.plantcare.ui.PlantListScreen
import app.plantcare.ui.SettingsScreen

class MainActivity : ComponentActivity() {
    private val viewModel: PlantViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        viewModel.attach(GoogleAuth(this))

        setContent {
            PlantTheme {
                val firstScreen = if (viewModel.state.value.settings.isSheetConfigured) Screen.LIST else Screen.SETTINGS
                var screen by rememberSaveable { mutableStateOf(firstScreen) }
                BackHandler(enabled = screen != Screen.LIST) { screen = Screen.LIST }
                when (screen) {
                    Screen.LIST -> PlantListScreen(
                        viewModel = viewModel,
                        onAdd = { screen = Screen.ADD },
                        onSettings = { screen = Screen.SETTINGS },
                    )
                    Screen.ADD -> AddPlantScreen(viewModel = viewModel, onDone = { screen = Screen.LIST })
                    Screen.SETTINGS -> SettingsScreen(viewModel = viewModel, onDone = { screen = Screen.LIST })
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.startAutoRefresh()
    }

    override fun onStop() {
        super.onStop()
        viewModel.stopAutoRefresh()
    }
}

enum class Screen { LIST, ADD, SETTINGS }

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
