package com.konglong.kbot.ui.components

import androidx.annotation.StringRes
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.konglong.kbot.R
import com.konglong.kbot.core.session.SessionState

@StringRes
fun SessionState.labelRes(): Int = when (this) {
    SessionState.IDLE -> R.string.state_idle
    SessionState.RUNNING -> R.string.state_running
    SessionState.AWAITING_CONFIRMATION -> R.string.state_awaiting_confirmation
    SessionState.COMPLETED -> R.string.state_completed
    SessionState.FAILED -> R.string.state_failed
}

private data class TagColors(val container: Color, val content: Color)

@Composable
private fun tagColors(state: SessionState): TagColors {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    return when (state) {
        SessionState.IDLE -> TagColors(scheme.surfaceContainerHigh, scheme.onSurfaceVariant)
        SessionState.RUNNING -> TagColors(scheme.secondaryContainer, scheme.secondary)
        SessionState.AWAITING_CONFIRMATION -> TagColors(scheme.tertiaryContainer, if (dark) scheme.tertiary else Color(0xFF6B5200))
        SessionState.COMPLETED ->
            if (dark) TagColors(Color(0xFF1F3D24), Color(0xFF8FD99A)) else TagColors(Color(0xFFD7F0D9), Color(0xFF1F6B2B))
        SessionState.FAILED -> TagColors(
            if (dark) Color(0xFF5A1D18) else Color(0xFFFFDAD4),
            if (dark) Color(0xFFFFB4A8) else Color(0xFF9C2B1F),
        )
    }
}

/** session 状态小标签。运行中的圆点会呼吸。 */
@Composable
fun SessionStateTag(state: SessionState, modifier: Modifier = Modifier) {
    val colors = tagColors(state)
    Surface(modifier = modifier, shape = CircleShape, color = colors.container) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            StateDot(pulsing = state == SessionState.RUNNING, color = colors.content)
            Spacer(Modifier.width(5.dp))
            Text(stringResource(state.labelRes()), style = MaterialTheme.typography.labelSmall, color = colors.content)
        }
    }
}

@Composable
private fun StateDot(pulsing: Boolean, color: Color) {
    var modifier = Modifier.size(7.dp)
    if (pulsing) {
        val transition = rememberInfiniteTransition(label = "state-dot")
        val phase by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(durationMillis = 900), RepeatMode.Reverse),
            label = "state-dot-phase",
        )
        modifier = modifier.alpha(0.35f + 0.65f * phase).scale(0.8f + 0.4f * phase)
    }
    Spacer(modifier.clip(CircleShape).background(color))
}
