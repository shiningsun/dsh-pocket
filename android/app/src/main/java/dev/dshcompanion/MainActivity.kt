package dev.dshcompanion

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // The service's notification was blocked until now; starting again posts it.
        if (granted) startForegroundService(Intent(this, EventService::class.java))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handle(intent)
        setContent {
            val context = LocalContext.current
            val colors = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            MaterialTheme(colorScheme = colors) {
                Surface {
                    val connection by model.app.connection.collectAsStateWithLifecycle()
                    val selected by model.selected.collectAsStateWithLifecycle()
                    LaunchedEffect(connection?.url) { if (connection != null) listen() }
                    val adding by model.adding.collectAsStateWithLifecycle()
                    val session = selected
                    when {
                        connection == null || adding -> SetupScreen(model, another = connection != null)
                        else -> MainScreen(model, session)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (model.app.connection.value != null) listen()
        model.app.retryNow()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        intent.getStringExtra(EXTRA_SESSION)?.takeIf { it.isNotEmpty() }?.let(model::open)
        val approval = intent.getStringExtra(EXTRA_APPROVAL) ?: return
        if (model.app.link.value.link == Link.READY && approval !in model.app.attention.value.approvals) {
            model.say("That request is no longer available.")
        }
    }

    private fun listen() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        startForegroundService(Intent(this, EventService::class.java))
    }

    fun stopListening() {
        stopService(Intent(this, EventService::class.java))
    }
}
