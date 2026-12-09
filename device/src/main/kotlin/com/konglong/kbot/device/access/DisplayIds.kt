package com.konglong.kbot.device.access

import com.konglong.kbot.core.screen.DisplayTarget

internal val DisplayTarget.displayId: Int
    get() = when (this) {
        DisplayTarget.Main -> 0
        is DisplayTarget.Virtual -> displayId
    }
