package com.mplayer.local

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mplayer.local.ui.theme.HorizontalRule
import com.mplayer.local.ui.theme.MplayerTheme
import com.mplayer.local.ui.theme.MplayerType

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MplayerTheme {
                val c = MplayerTheme.colors
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(c.paper),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(text = "M_PLAYER", style = MplayerType.screenTitle, color = c.ink)
                        HorizontalRule()
                    }
                }
            }
        }
    }
}
