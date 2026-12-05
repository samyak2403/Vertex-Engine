package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.data.AppContainer
import com.example.ui.navigation.VertexEngineApp
import com.example.ui.theme.ThemeMode
import com.example.ui.theme.VertexEngineTheme

class MainActivity : ComponentActivity() {

    private val appContainer by lazy { AppContainer(applicationContext) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            var themeMode by remember { mutableStateOf(ThemeMode.DARK) }
            VertexEngineTheme(themeMode = themeMode) {
                VertexEngineApp(
                    container = appContainer,
                    onThemeModeChanged = { themeMode = it }
                )
            }
        }
    }
}
