package com.rustcomp.camera.ui.components

import android.content.ContentUris
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rustcomp.camera.ui.theme.OpticsColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 74dp brushed-metal mechanical shutter button with spring depression, subtle Leica red
 * center jewel dot, and an OpticsMint halo when composition locks ready.
 */
@Composable
fun MechanicalShutterButton(
    isLockedReady: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    var pressed by remember { mutableStateOf(false) }
    val innerScale by animateFloatAsState(
        targetValue = if (pressed) 0.86f else 1.0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessHigh,
        ),
        label = "shutterScale",
    )

    val outerBrush = Brush.verticalGradient(
        colors = if (isLockedReady) {
            listOf(OpticsColors.OpticsMint, Color(0xFF289962))
        } else {
            listOf(Color(0xFFE7E9ED), Color(0xFF8C9098), Color(0xFFD9DCE1))
        },
    )

    Box(
        modifier = modifier
            .size(74.dp)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        try {
                            awaitRelease()
                        } finally {
                            pressed = false
                        }
                    },
                    onTap = { onClick() },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        // Outer metallic ring (glows OpticsMint when composition is locked)
        Box(
            modifier = Modifier
                .size(74.dp)
                .border(
                    width = if (isLockedReady) 2.2.dp else 1.8.dp,
                    brush = outerBrush,
                    shape = CircleShape,
                ),
        )
        // Dark machined recess
        Box(
            modifier = Modifier
                .size(66.dp)
                .background(OpticsColors.ObsidianBg, CircleShape),
        )
        // Porcelain shutter plunger with signature red jewel dot
        Box(
            modifier = Modifier
                .size(58.dp)
                .scale(innerScale)
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        listOf(OpticsColors.PorcelainWhite, Color(0xFFDADDE2)),
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .background(OpticsColors.LeicaRed, CircleShape),
            )
        }
    }
}

/**
 * Spring-animated precision corner-bracket focus reticle that pops at tap position,
 * holds for 1.1s, then gracefully fades out.
 */
@Composable
fun FocusReticleOverlay(
    tapSeq: Long,
    normX: Float,
    normY: Float,
    modifier: Modifier = Modifier,
) {
    val scaleAnim = remember { Animatable(1.25f) }
    val alphaAnim = remember { Animatable(0f) }

    LaunchedEffect(tapSeq) {
        if (tapSeq <= 0L) return@LaunchedEffect
        alphaAnim.snapTo(1f)
        scaleAnim.snapTo(1.25f)
        scaleAnim.animateTo(
            targetValue = 1.0f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMedium,
            ),
        )
        delay(1100L)
        alphaAnim.animateTo(0f, animationSpec = tween(260))
    }

    if (tapSeq <= 0L || alphaAnim.value <= 0.01f) return
    Canvas(modifier = modifier.fillMaxSize()) {
        val cx = normX.coerceIn(0.06f, 0.94f) * size.width
        val cy = normY.coerceIn(0.06f, 0.94f) * size.height
        val half = 28.dp.toPx() * scaleAnim.value
        val arm = 9.dp.toPx() * scaleAnim.value
        val c = OpticsColors.TitaniumGold.copy(alpha = alphaAnim.value)
        val stroke = 1.6.dp.toPx()

        val l = cx - half
        val r = cx + half
        val t = cy - half
        val b = cy + half

        // Four optical corner brackets
        drawLine(c, Offset(l, t), Offset(l + arm, t), stroke)
        drawLine(c, Offset(l, t), Offset(l, t + arm), stroke)
        drawLine(c, Offset(r, t), Offset(r - arm, t), stroke)
        drawLine(c, Offset(r, t), Offset(r, t + arm), stroke)
        drawLine(c, Offset(l, b), Offset(l + arm, b), stroke)
        drawLine(c, Offset(l, b), Offset(l, b - arm), stroke)
        drawLine(c, Offset(r, b), Offset(r - arm, b), stroke)
        drawLine(c, Offset(r, b), Offset(r, b - arm), stroke)

        // Tiny center cross dot
        drawCircle(c, radius = 1.8.dp.toPx(), center = Offset(cx, cy))
    }
}

/** Crisp 0.5.dp hairline rule-of-thirds composition grid. */
@Composable
fun RuleOfThirdsGridOverlay(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.fillMaxSize()) {
        val color = Color(0x22FFFFFF)
        val stroke = 0.5.dp.toPx()
        val x1 = size.width / 3f
        val x2 = size.width * 2f / 3f
        val y1 = size.height / 3f
        val y2 = size.height * 2f / 3f
        drawLine(color, Offset(x1, 0f), Offset(x1, size.height), stroke)
        drawLine(color, Offset(x2, 0f), Offset(x2, size.height), stroke)
        drawLine(color, Offset(0f, y1), Offset(size.width, y1), stroke)
        drawLine(color, Offset(0f, y2), Offset(size.width, y2), stroke)
    }
}

/**
 * Refined obsidian hairline micro-banner replacing default Android Toast popups inside
 * the viewfinder.
 */
@Composable
fun OpticsStatusBanner(
    message: String?,
    isError: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = !message.isNullOrBlank(),
        enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { -it / 2 },
        exit = fadeOut(tween(220)) + slideOutVertically(tween(220)) { -it / 2 },
        modifier = modifier,
    ) {
        val accent = if (isError) OpticsColors.LeicaRed else OpticsColors.TitaniumGold
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(OpticsColors.DeckSurface.copy(alpha = 0.92f))
                .border(0.5.dp, accent.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(modifier = Modifier.size(5.dp).background(accent, CircleShape))
            Text(
                text = message.orEmpty(),
                color = OpticsColors.PorcelainWhite,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

/**
 * 42dp latest-capture thumbnail preview linking straight into the system Gallery viewer.
 */
@Composable
fun LatestPhotoThumbnail(
    latestUri: Uri?,
    refreshSeq: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var resolvedUri by remember { mutableStateOf<Uri?>(latestUri) }
    var thumb by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(latestUri, refreshSeq) {
        val loaded = withContext(Dispatchers.IO) {
            val targetUri = latestUri ?: queryLatestMediaUri(context)
            val bmp = targetUri?.let { loadCompactThumb(context, it) }
            targetUri to bmp
        }
        resolvedUri = loaded.first
        val prev = thumb
        thumb = loaded.second
        if (prev != null && prev !== loaded.second) prev.recycle()
    }

    Box(
        modifier = modifier
            .size(42.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(OpticsColors.CardSurface)
            .border(0.6.dp, OpticsColors.HairlineStrong, RoundedCornerShape(8.dp))
            .clickable {
                val uri = resolvedUri ?: return@clickable
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "image/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching { context.startActivity(intent) }
            },
        contentAlignment = Alignment.Center,
    ) {
        val bmp = thumb
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Open latest photo",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = Icons.Outlined.PhotoLibrary,
                contentDescription = "Gallery",
                tint = OpticsColors.GraphiteText,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

private fun queryLatestMediaUri(context: android.content.Context): Uri? = runCatching {
    val projection = arrayOf(MediaStore.Images.Media._ID)
    val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        "${MediaStore.MediaColumns.IS_PENDING} = 0"
    } else {
        null
    }
    val sort = "${MediaStore.Images.Media.DATE_TAKEN} DESC, ${MediaStore.MediaColumns.DATE_ADDED} DESC"
    context.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        projection,
        selection,
        null,
        sort,
    )?.use { cursor ->
        if (cursor.moveToFirst()) {
            val id = cursor.getLong(0)
            ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        } else {
            null
        }
    }
}.getOrNull()

private fun loadCompactThumb(context: android.content.Context, uri: Uri): Bitmap? = runCatching {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        context.contentResolver.loadThumbnail(uri, Size(128, 128), null)
    } else {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
            BitmapFactory.decodeStream(stream, null, opts)
        }
    }
}.getOrNull()
