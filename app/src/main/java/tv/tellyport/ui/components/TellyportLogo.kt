package tv.tellyport.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import tv.tellyport.R

/** Tellyport's own icon without the launcher background plate. */
@Composable
fun TellyportLogo(size: Dp, modifier: Modifier = Modifier, contentDescription: String? = null) {
    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = contentDescription,
            // The launcher keeps the artwork inside the middle 72 of 108 dp; show just that.
            modifier = Modifier.size(size).scale(108f / 72f),
        )
    }
}
