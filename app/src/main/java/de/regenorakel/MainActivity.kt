package de.regenorakel

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import de.regenorakel.ui.theme.RegenorakelTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            RegenorakelTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    RadarMapScreen()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        RadarWidgetUpdateWorker.enqueueImmediate(this)
    }
}
