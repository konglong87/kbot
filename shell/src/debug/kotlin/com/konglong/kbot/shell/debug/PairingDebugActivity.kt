package com.konglong.kbot.shell.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import com.konglong.kbot.shell.ShellModule
import com.konglong.kbot.shell.ui.PairingScreen

/** 只在 debug 包里：单独打开配对页，方便在没接线的情况下看界面。 */
class PairingDebugActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val module = ShellModule.current ?: return finish()
        setContent { MaterialTheme { PairingScreen(module, onBack = { finish() }) } }
    }
}
