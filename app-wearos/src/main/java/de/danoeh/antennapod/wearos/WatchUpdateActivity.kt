package de.danoeh.antennapod.wearos

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.dynamicColorScheme
import de.danoeh.antennapod.ui.common.R as CommonR
import de.danoeh.antennapod.wearos.composable.PlusBlue
import de.danoeh.antennapod.wearos.sync.WatchUpdate
import kotlinx.coroutines.launch

class WatchUpdateActivity : ComponentActivity() {
    private var allowed by mutableStateOf(true)
    private var requested by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = dynamicColorScheme(this) ?: MaterialTheme.colorScheme) {
                val confirmation by WatchUpdate.confirmation.collectAsState()
                val installing by WatchUpdate.installing.collectAsState()
                LaunchedEffect(confirmation, requested) {
                    val intent = confirmation
                    if (requested && intent != null) {
                        requested = false
                        startActivity(intent)
                    }
                }
                LaunchedEffect(confirmation, installing) {
                    if (!WatchUpdate.isStaged(this@WatchUpdateActivity)) {
                        finish()
                    }
                }
                when {
                    !allowed -> UpdateScreen(
                        title = stringResource(CommonR.string.plus_wear_update_allow),
                        text = stringResource(CommonR.string.plus_wear_update_allow_text),
                        button = stringResource(CommonR.string.plus_wear_update_open_settings),
                        onClick = { openPermissionSettings() }
                    )
                    installing -> UpdateScreen(
                        title = stringResource(CommonR.string.plus_wear_update_installing),
                        text = null,
                        button = null,
                        onClick = { }
                    )
                    else -> UpdateScreen(
                        title = stringResource(CommonR.string.plus_wear_update_ready),
                        text = stringResource(
                            CommonR.string.plus_wear_update_ready_text,
                            WatchUpdate.stagedBuild(this@WatchUpdateActivity)
                        ),
                        button = stringResource(CommonR.string.plus_wear_update_install),
                        onClick = { install() }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        allowed = packageManager.canRequestPackageInstalls()
        if (!WatchUpdate.isStaged(this)) {
            finish()
        }
    }

    private fun install() {
        requested = true
        if (WatchUpdate.confirmation.value == null) {
            WatchUpdate.scope.launch { WatchUpdate.install(applicationContext) }
        }
    }

    private fun openPermissionSettings() {
        val app = Uri.parse("package:$packageName")
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, app))
        } catch (e: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app))
        }
    }
}

@Composable
private fun UpdateScreen(title: String, text: String?, button: String?, onClick: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().background(Color.Black).padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_plus_watch),
            contentDescription = null,
            tint = PlusBlue,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(text = title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (text != null) {
            Text(text = text, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        }
        if (button != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Button(
                onClick = onClick,
                colors = ButtonDefaults.buttonColors(containerColor = PlusBlue, contentColor = Color.White)
            ) {
                Text(button)
            }
        }
    }
}
