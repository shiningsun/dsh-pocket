/**
 * Small previews of the photos and videos in messages. Only this phone has them: they are made
 * from the copies it uploads, and kept after those copies are deleted.
 */
package dev.dshcompanion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.ThumbnailUtils
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val EDGE = 320
private const val KEPT_MESSAGES = 500

/** One attachment of a message: [file] is the upload copy, or the saved thumbnail ([saved]). */
data class Preview(val name: String, val file: File?, val video: Boolean = false, val saved: Boolean = false)

fun preview(attachment: Attachment): Preview {
    val video = attachment.mime.startsWith("video/")
    val media = video || attachment.mime.startsWith("image/")
    return Preview(attachment.name, File(attachment.path).takeIf { media }, video)
}

private fun root(context: Context) = File(context.filesDir, "thumbs")

/** Blocking. A file that cannot be decoded gets no thumbnail. */
fun decodeThumbnail(file: File, video: Boolean): Bitmap? = runCatching {
    if (video) {
        ThumbnailUtils.createVideoThumbnail(file, Size(EDGE, EDGE), null)
    } else {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = EDGE.toFloat() / maxOf(info.size.width, info.size.height)
            if (scale < 1) {
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1),
                )
            }
        }
    }
}.getOrNull()

/** Blocking. Safe to call again for a retried message. */
fun saveThumbnails(context: Context, requestId: String, attachments: List<Attachment>) {
    attachments.forEachIndexed { index, attachment ->
        val source = preview(attachment)
        val file = source.file?.takeIf { it.exists() } ?: return@forEachIndexed
        val bitmap = decodeThumbnail(file, source.video) ?: return@forEachIndexed
        val folder = File(root(context), requestId).apply { mkdirs() }
        File(folder, "$index${if (source.video) "v" else ""}.jpg").outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        bitmap.recycle()
    }
}

/** A sent message's attachments, with thumbnails where this phone saved them. */
fun savedPreviews(context: Context, requestId: String?, names: List<String>): List<Preview> = names.mapIndexed { index, name ->
    val folder = requestId?.let { File(root(context), it) }
    val photo = folder?.let { File(it, "$index.jpg") }?.takeIf { it.exists() }
    val video = folder?.let { File(it, "${index}v.jpg") }?.takeIf { it.exists() }
    Preview(name, photo ?: video, video = video != null, saved = true)
}

fun pruneThumbnails(context: Context) {
    root(context).listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEPT_MESSAGES)?.forEach { it.deleteRecursively() }
}

fun clearThumbnails(context: Context) {
    root(context).deleteRecursively()
}

/** Nothing is drawn until the picture is read; a video carries a play mark. */
@Composable
fun Thumbnail(preview: Preview, edge: Dp) {
    val image by produceState<Bitmap?>(null, preview.file?.path) {
        value = withContext(Dispatchers.IO) {
            preview.file?.let { if (preview.saved) BitmapFactory.decodeFile(it.path) else decodeThumbnail(it, preview.video) }
        }
    }
    Box(
        Modifier.size(edge).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .semantics { contentDescription = (if (preview.video) "Video " else "Photo ") + preview.name },
        contentAlignment = Alignment.Center,
    ) {
        image?.let { Image(it.asImageBitmap(), null, Modifier.size(edge), contentScale = ContentScale.Crop) }
        if (preview.video) Box(Modifier.size(edge / 3).background(Color(0x99000000), CircleShape), contentAlignment = Alignment.Center) {
            Text("▶", color = Color.White, style = MaterialTheme.typography.labelMedium)
        }
    }
}
