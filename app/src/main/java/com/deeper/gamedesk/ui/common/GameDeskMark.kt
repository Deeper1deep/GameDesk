package com.deeper.gamedesk.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.deeper.gamedesk.R
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing

/**
 * The GameDesk brand mark: a "G" ring (a timer dial) with a "D" set inside it and a live-status
 * dot in the ring's opening. It is drawn from the same geometry as the launcher icon
 * (res/drawable/ic_launcher_foreground.xml and the SVG sources in the brand folder), on a 56-unit grid.
 *
 * This is the app's own identity. The shop owner's customisable logo is a different thing and is
 * shown by [ShopLogoImage]. The mark is a symbol, so it is never mirrored in RTL.
 */
@Composable
fun GameDeskMark(
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    ringColor: Color = MaterialTheme.colorScheme.onBackground,
    dColor: Color = MaterialTheme.colorScheme.secondary,
    dotColor: Color = GameDeskTokens.colors.accentText,
    contentDescription: String? = null,
) {
    val semanticsModifier = if (contentDescription != null) {
        Modifier.semantics { this.contentDescription = contentDescription }
    } else {
        Modifier
    }
    Canvas(modifier = modifier.then(semanticsModifier).size(size)) {
        val u = this.size.minDimension / GRID
        fun p(v: Float) = (v - ORIGIN) * u

        val stroke = 7f * u
        // The ring: centre (54,54), radius 22.5, from -40deg counter-clockwise to 0deg.
        drawArc(
            color = ringColor,
            startAngle = -40f,
            sweepAngle = -320f,
            useCenter = false,
            topLeft = Offset(p(31.5f), p(31.5f)),
            size = Size(45f * u, 45f * u),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        // The G's crossbar.
        drawLine(
            color = ringColor,
            start = Offset(p(76.5f), p(54f)),
            end = Offset(p(64f), p(54f)),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        // The D.
        val d = Path().apply {
            moveTo(p(41f), p(44f))
            lineTo(p(49f), p(44f))
            arcTo(Rect(p(39f), p(44f), p(59f), p(64f)), -90f, 180f, false)
            lineTo(p(41f), p(64f))
            close()
        }
        drawPath(d, color = dColor, style = Fill)
        // The live dot.
        drawCircle(color = dotColor, radius = 2.8f * u, center = Offset(p(75.1f), p(43.5f)))
    }
}

private const val GRID = 56f
private const val ORIGIN = 26f

/** Mark plus wordmark, for the lock screen, sign-in and the About card. */
@Composable
fun GameDeskLockup(modifier: Modifier = Modifier, markSize: Dp = 48.dp) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        GameDeskMark(size = markSize)
        Column {
            Text(
                text = "GameDesk",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
