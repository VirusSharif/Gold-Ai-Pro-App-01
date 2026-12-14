package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.Modifier
import com.example.ui.GoldAiProApp
import com.example.ui.theme.GoldAiProTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.parseColor("#080A0E")),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.parseColor("#10141C"))
        )
        setContent {
            GoldAiProTheme {
                Box(modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                    GoldAiProApp()
                }
            }
        }
    }
}
