package com.netflow.predict.ui.components

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.outlined.QuestionMark
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.core.graphics.drawable.toBitmap
import com.netflow.predict.ui.state.AppRef
import com.netflow.predict.ui.theme.*
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap

// ═════════════════════════════════════════════════════════════════════════════
//  App icons: real launcher icons from PackageManager, decoded off the main
//  thread into a shared LRU cache. System UIDs and pseudo-packages get a
//  generic Android glyph; connections without a known owner get a "?" glyph.
// ═════════════════════════════════════════════════════════════════════════════

/** UIDs below this (per user) belong to the OS, not to installed apps. */
private const val FirstApplicationUid = 10_000

/** Android encodes the user id as uid / 100 000. */
private const val PerUserRange = 100_000

/** Prefix of pseudo-packages the data layer uses for UIDs without a real package. */
private const val PseudoPackagePrefix = "android.uid."

/**
 * The owning app's icon at [size]. Decorative: rows put the app's name next to it,
 * so it has no content description.
 */
@Composable
fun AppIcon(
    app: AppRef?,
    modifier: Modifier = Modifier,
    size: Dp = IconSize.appRow,
) {
    val packageName = app?.takeIf { hasLauncherIcon(it) }?.packageName
    when {
        app == null -> GlyphIcon(icon = Icons.Outlined.QuestionMark, size = size, modifier = modifier)
        packageName == null -> GlyphIcon(icon = Icons.Filled.Android, size = size, modifier = modifier)
        else -> PackageIcon(packageName = packageName, size = size, modifier = modifier)
    }
}

private fun hasLauncherIcon(app: AppRef): Boolean =
    app.uid % PerUserRange >= FirstApplicationUid &&
        !app.packageName.startsWith(PseudoPackagePrefix) &&
        app.packageName.contains('.')

@Composable
private fun PackageIcon(packageName: String, size: Dp, modifier: Modifier) {
    val context = LocalContext.current
    val sizePx = with(LocalDensity.current) { size.roundToPx() }
    val key = AppIconLoader.key(packageName, sizePx)
    var state by remember(key) { mutableStateOf(AppIconLoader.cachedState(key)) }
    LaunchedEffect(key) {
        if (state == IconState.Loading) state = AppIconLoader.load(context = context, packageName = packageName, sizePx = sizePx)
    }
    when (val current = state) {
        is IconState.Loaded -> Image(bitmap = current.bitmap, contentDescription = null, modifier = modifier.size(size))
        IconState.Missing -> GlyphIcon(icon = Icons.Filled.Android, size = size, modifier = modifier)
        IconState.Loading -> IconPlaceholder(size = size, modifier = modifier)
    }
}

private sealed interface IconState {
    data object Loading : IconState
    data object Missing : IconState
    data class Loaded(val bitmap: ImageBitmap) : IconState
}

/** Generic glyph on a neutral rounded square, sized like a launcher icon. */
@Composable
private fun GlyphIcon(icon: ImageVector, size: Dp, modifier: Modifier) {
    Box(
        modifier = modifier
            .size(size)
            .background(
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                shape = RoundedCornerShape(size * 0.28f),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(size * 0.58f),
        )
    }
}

@Composable
private fun IconPlaceholder(size: Dp, modifier: Modifier) {
    Box(
        modifier = modifier
            .size(size)
            .background(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(size * 0.28f),
            ),
    )
}

// ── Loader ───────────────────────────────────────────────────────────────────

/**
 * Process-wide icon cache. Decodes on at most two IO threads, shares in-flight loads
 * between rows showing the same app, and remembers packages without an icon.
 */
private object AppIconLoader {
    private const val MaxCacheBytes = 16L * 1024 * 1024
    private const val MemoryFraction = 16
    private const val MissingEntries = 256

    private val cache = object : LruCache<String, ImageBitmap>(
        (Runtime.getRuntime().maxMemory() / MemoryFraction).coerceAtMost(MaxCacheBytes).toInt(),
    ) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }
    private val missing = LruCache<String, Boolean>(MissingEntries)
    private val inFlight = ConcurrentHashMap<String, Deferred<ImageBitmap?>>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(2))

    fun key(packageName: String, sizePx: Int): String = "$packageName@$sizePx"

    /** What is known without decoding: a cached bitmap, a known miss, or nothing yet. */
    fun cachedState(key: String): IconState {
        cache.get(key)?.let { return IconState.Loaded(it) }
        return if (missing.get(key) != null) IconState.Missing else IconState.Loading
    }

    suspend fun load(context: Context, packageName: String, sizePx: Int): IconState {
        val key = key(packageName, sizePx)
        val known = cachedState(key)
        if (known != IconState.Loading) return known
        val appContext = context.applicationContext
        val deferred = inFlight.computeIfAbsent(key) {
            scope.async(start = CoroutineStart.LAZY) {
                try {
                    decode(context = appContext, packageName = packageName, sizePx = sizePx).also { bitmap ->
                        if (bitmap != null) cache.put(key, bitmap) else missing.put(key, true)
                    }
                } finally {
                    inFlight.remove(key)
                }
            }
        }
        deferred.start()
        return deferred.await()?.let { IconState.Loaded(it) } ?: IconState.Missing
    }

    private fun decode(context: Context, packageName: String, sizePx: Int): ImageBitmap? = try {
        context.packageManager
            .getApplicationIcon(packageName)
            .toBitmap(width = sizePx, height = sizePx, config = Bitmap.Config.ARGB_8888)
            .asImageBitmap()
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: RuntimeException) {
        null
    }
}
