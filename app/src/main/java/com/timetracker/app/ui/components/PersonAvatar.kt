package com.timetracker.app.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.FileOutputStream

@Composable
fun PersonAvatar(
    name: String,
    profilePicPath: String?,
    colorHex: Long,
    size: Dp = 44.dp,
    modifier: Modifier = Modifier
) {
    val bitmap = remember(profilePicPath) {
        if (!profilePicPath.isNullOrBlank() && File(profilePicPath).exists()) {
            runCatching { BitmapFactory.decodeFile(profilePicPath)?.asImageBitmap() }.getOrNull()
        } else {
            null
        }
    }

    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = "$name profile picture",
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(size)
                .clip(CircleShape)
        )
    } else {
        val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
        Box(
            modifier = modifier
                .size(size)
                .clip(CircleShape)
                .background(Color(colorHex)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = initial,
                color = Color.White,
                style = when {
                    size >= 64.dp -> MaterialTheme.typography.headlineMedium
                    size <= 28.dp -> MaterialTheme.typography.labelMedium
                    else -> MaterialTheme.typography.titleMedium
                },
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/**
 * Renders 1 avatar cleanly or an overlapping avatar cluster for multi-person activities
 * inside a consistent square footprint so adjacent list text stays vertically aligned.
 */
@Composable
fun PersonAvatarGroup(
    persons: List<com.timetracker.app.data.local.PersonDocument>,
    fallbackName: String,
    fallbackColorHex: Long = 0xFF3B82F6L,
    size: Dp = 40.dp,
    modifier: Modifier = Modifier
) {
    val borderColor = MaterialTheme.colorScheme.surface
    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        when (persons.size) {
            0 -> {
                PersonAvatar(
                    name = fallbackName,
                    profilePicPath = null,
                    colorHex = fallbackColorHex,
                    size = size - 2.dp
                )
            }
            1 -> {
                val p = persons.first()
                PersonAvatar(
                    name = p.name,
                    profilePicPath = p.profilePic,
                    colorHex = p.colorHex,
                    size = size - 2.dp
                )
            }
            2 -> {
                val miniSize = (size.value * 0.66f).dp
                val first = persons[0]
                val second = persons[1]
                PersonAvatar(
                    name = first.name,
                    profilePicPath = first.profilePic,
                    colorHex = first.colorHex,
                    size = miniSize,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .clip(CircleShape)
                        .background(borderColor, CircleShape)
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(miniSize + 3.dp)
                        .clip(CircleShape)
                        .background(borderColor),
                    contentAlignment = Alignment.Center
                ) {
                    PersonAvatar(
                        name = second.name,
                        profilePicPath = second.profilePic,
                        colorHex = second.colorHex,
                        size = miniSize
                    )
                }
            }
            else -> {
                val miniSize = (size.value * 0.56f).dp
                val p0 = persons[0]
                val p1 = persons[1]
                val p2 = persons[2]
                PersonAvatar(
                    name = p0.name,
                    profilePicPath = p0.profilePic,
                    colorHex = p0.colorHex,
                    size = miniSize,
                    modifier = Modifier.align(Alignment.TopStart)
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(miniSize + 2.dp)
                        .clip(CircleShape)
                        .background(borderColor),
                    contentAlignment = Alignment.Center
                ) {
                    PersonAvatar(
                        name = p1.name,
                        profilePicPath = p1.profilePic,
                        colorHex = p1.colorHex,
                        size = miniSize
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .size(miniSize + 2.dp)
                        .clip(CircleShape)
                        .background(borderColor),
                    contentAlignment = Alignment.Center
                ) {
                    if (persons.size == 3) {
                        PersonAvatar(
                            name = p2.name,
                            profilePicPath = p2.profilePic,
                            colorHex = p2.colorHex,
                            size = miniSize
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(miniSize)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "+${persons.size - 2}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Copies a gallery-picked image into app-private storage (`filesDir/avatars/`) with proper
 * EXIF orientation applied and scaled down to <= 512px so profile pictures are always upright.
 */
fun copyPickedAvatarToLocalStorage(context: Context, uri: Uri, filePrefix: String): String? {
    return runCatching {
        val uprightBitmap: Bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // ImageDecoder automatically applies EXIF orientation and supports JPEG/HEIC/WebP
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val maxDim = 512
                val w = info.size.width
                val h = info.size.height
                if (w > maxDim || h > maxDim) {
                    val scale = maxDim.toFloat() / maxOf(w, h).toFloat()
                    decoder.setTargetSize(
                        (w * scale).toInt().coerceAtLeast(1),
                        (h * scale).toInt().coerceAtLeast(1)
                    )
                }
            }
        } else {
            val orientation = context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL

            val raw = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream)
            } ?: return null

            val matrix = Matrix().apply {
                when (orientation) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
                    ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
                    ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
                    ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
                    ExifInterface.ORIENTATION_TRANSPOSE -> { postRotate(90f); postScale(-1f, 1f) }
                    ExifInterface.ORIENTATION_TRANSVERSE -> { postRotate(270f); postScale(-1f, 1f) }
                }
            }
            val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
            if (rotated !== raw) raw.recycle()

            val maxDim = 512
            val scale = minOf(1f, maxDim.toFloat() / maxOf(rotated.width, rotated.height).toFloat())
            if (scale < 1f) {
                val scaled = Bitmap.createScaledBitmap(
                    rotated,
                    (rotated.width * scale).toInt().coerceAtLeast(1),
                    (rotated.height * scale).toInt().coerceAtLeast(1),
                    true
                )
                if (scaled !== rotated) rotated.recycle()
                scaled
            } else {
                rotated
            }
        }

        val dir = File(context.filesDir, "avatars").apply { mkdirs() }
        val outFile = File(dir, "${filePrefix}_${System.currentTimeMillis()}.jpg")
        FileOutputStream(outFile).use { fos ->
            uprightBitmap.compress(Bitmap.CompressFormat.JPEG, 88, fos)
        }
        uprightBitmap.recycle()
        outFile.absolutePath
    }.getOrNull()
}
