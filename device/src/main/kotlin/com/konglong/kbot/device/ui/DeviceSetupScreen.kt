package com.konglong.kbot.device.ui

import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.Icons
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.konglong.kbot.device.DeviceModule
import com.konglong.kbot.device.R
import com.konglong.kbot.device.bubble.BubbleToggleCard

/** 引导用户开启无障碍、通知权限的页面。签名不要改。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceSetupScreen(module: DeviceModule, onBack: () -> Unit) {
    val context = LocalContext.current
    val a11yOn by module.accessibilityEnabled.collectAsState()
    var notifGranted by remember { mutableStateOf(notificationsGranted(context)) }

    // 从系统设置回来时重新检查通知权限（无障碍状态本身是实时的流）
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) notifGranted = notificationsGranted(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val askNotif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notifGranted = it }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.device_setup_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.device_setup_back)) } },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.device_setup_intro), style = MaterialTheme.typography.bodyMedium)

            PermissionCard(
                title = stringResource(R.string.device_setup_a11y_title),
                status = stringResource(if (a11yOn) R.string.device_setup_a11y_on else R.string.device_setup_a11y_off),
                granted = a11yOn,
                why = stringResource(R.string.device_setup_a11y_why),
            ) {
                if (!a11yOn) {
                    Text(stringResource(R.string.device_setup_a11y_steps), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.device_setup_a11y_button)) }
                }
            }

            PermissionCard(
                title = stringResource(R.string.device_setup_notif_title),
                status = stringResource(if (notifGranted) R.string.device_setup_notif_on else R.string.device_setup_notif_off),
                granted = notifGranted,
                why = stringResource(R.string.device_setup_notif_why),
            ) {
                if (!notifGranted) {
                    Button(
                        onClick = { if (Build.VERSION.SDK_INT >= 33) askNotif.launch(Manifest.permission.POST_NOTIFICATIONS) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.device_setup_notif_button)) }
                    OutlinedButton(
                        onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.device_setup_notif_settings)) }
                }
            }

            PermissionCard(
                title = stringResource(R.string.device_setup_overlay_title),
                status = null,
                granted = true,
                why = stringResource(R.string.device_setup_overlay_why),
            ) {}

            BubbleToggleCard(module)
        }
    }
}

@Composable
private fun PermissionCard(
    title: String,
    status: String?,
    granted: Boolean,
    why: String,
    actions: @Composable () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (status != null) {
                Text(
                    status,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }
            Text(why, style = MaterialTheme.typography.bodyMedium)
            actions()
        }
    }
}

private fun notificationsGranted(context: Context): Boolean =
    Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
