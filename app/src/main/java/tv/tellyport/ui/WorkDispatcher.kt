package tv.tellyport.ui

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * Where a screen works out what it shouldn't on the main thread, such as reading the city
 * catalog. Tests that capture a screen provide one that finishes before the capture.
 */
internal val LocalWorkDispatcher = staticCompositionLocalOf<CoroutineDispatcher> { Dispatchers.IO }
