/** Files picked on the phone, copied into app storage so a retry survives a restart. */
package dev.dshcompanion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.annotation.OptIn
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject

const val MAX_UPLOAD_BYTES = 200L * 1_048_576

private val IMAGE_TYPES = setOf("image/jpeg", "image/png", "image/webp", "image/gif")

data class Attachment(
    val path: String,
    val name: String,
    val mime: String,
    val size: Long,
    /** Sent as a picture the model can see; otherwise byte for byte as a file. */
    val asImage: Boolean,
    val receiptId: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().put("path", path).put("name", name).put("mime", mime)
        .put("size", size).put("asImage", asImage).put("receiptId", receiptId)

    companion object {
        fun from(json: JSONObject) = Attachment(
            json.getString("path"), json.getString("name"), json.getString("mime"),
            json.getLong("size"), json.getBoolean("asImage"), json.text("receiptId"),
        )
    }
}

private fun folder(context: Context) = File(context.filesDir, "outbox").apply { mkdirs() }

/** Where the camera app is asked to write a new photo. */
fun cameraTarget(context: Context): Pair<File, Uri> {
    val file = File(folder(context), "IMG_${System.currentTimeMillis()}.jpg")
    return file to FileProvider.getUriForFile(context, "${context.packageName}.files", file)
}

private const val IMAGE_LONG_EDGE = 2048
private const val JPEG_QUALITY = 85
private const val VIDEO_SHORT_SIDE = 720
private const val VIDEO_BITRATE = 2_500_000

private fun displayName(context: Context, uri: Uri): String = context.contentResolver
    .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
    ?.use { if (it.moveToFirst()) it.getString(0) else null }
    ?: uri.lastPathSegment ?: "attachment"

private fun mimeOf(context: Context, uri: Uri) = context.contentResolver.getType(uri) ?: "application/octet-stream"

/** A camera photo: left exactly as taken when raw, otherwise shrunk and the original removed. */
suspend fun photoAttachment(context: Context, file: File, raw: Boolean): Attachment {
    if (raw) return Attachment(file.path, file.name, "image/jpeg", file.length(), asImage = false)
    return try {
        withContext(Dispatchers.IO) { compressImage(context, Uri.fromFile(file), file.name) }
    } finally {
        file.delete()
    }
}

/** A gallery pick. Raw keeps the original bytes; compressed shrinks photos and videos on the phone. */
suspend fun mediaAttachment(context: Context, uri: Uri, raw: Boolean): Attachment {
    if (raw) return withContext(Dispatchers.IO) { copyAttachment(context, uri, asImage = false) }
    val mime = mimeOf(context, uri)
    return when {
        // Re-encoding would lose the animation.
        mime == "image/gif" -> withContext(Dispatchers.IO) { copyAttachment(context, uri, asImage = true) }
        mime.startsWith("image/") -> withContext(Dispatchers.IO) { compressImage(context, uri, displayName(context, uri)) }
        mime.startsWith("video/") -> compressVideo(context, uri)
        else -> withContext(Dispatchers.IO) { copyAttachment(context, uri, asImage = false) }
    }
}

/** Blocking. Byte for byte. */
fun copyAttachment(context: Context, uri: Uri, asImage: Boolean): Attachment {
    val name = displayName(context, uri)
    val mime = mimeOf(context, uri)
    val file = File(folder(context), UUID.randomUUID().toString())
    var size = 0L
    try {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("$name could not be opened.")
        input.use { source ->
            file.outputStream().use { target ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val count = source.read(buffer)
                    if (count < 0) break
                    size += count
                    if (size > MAX_UPLOAD_BYTES) throw IOException("$name is larger than 200 MB.")
                    target.write(buffer, 0, count)
                }
            }
        }
    } catch (e: Exception) {
        file.delete()
        throw e
    }
    return Attachment(file.path, name, mime, size, asImage = asImage && mime in IMAGE_TYPES)
}

/** Blocking. Decoding applies the photo's rotation; the new JPEG carries no metadata such as location. */
private fun compressImage(context: Context, uri: Uri, name: String): Attachment {
    val source = ImageDecoder.createSource(context.contentResolver, uri)
    val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val longEdge = maxOf(info.size.width, info.size.height)
        if (longEdge > IMAGE_LONG_EDGE) {
            val scale = IMAGE_LONG_EDGE.toFloat() / longEdge
            decoder.setTargetSize(
                (info.size.width * scale).toInt().coerceAtLeast(1),
                (info.size.height * scale).toInt().coerceAtLeast(1),
            )
        }
    }
    // JPEG has no transparency; without this it would turn black.
    val flat = createBitmap(decoded.width, decoded.height)
    Canvas(flat).apply {
        drawColor(Color.WHITE)
        drawBitmap(decoded, 0f, 0f, null)
    }
    val file = File(folder(context), UUID.randomUUID().toString())
    file.outputStream().use { flat.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
    decoded.recycle()
    flat.recycle()
    return Attachment(file.path, "${name.substringBeforeLast('.')}.jpg", "image/jpeg", file.length(), asImage = true)
}

private fun shortSide(context: Context, uri: Uri): Int {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, uri)
        val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        minOf(width, height)
    } finally {
        retriever.release()
    }
}

/** H.264 at no more than 720p. Must be called on the main thread, as Transformer requires. */
@OptIn(UnstableApi::class)
private suspend fun compressVideo(context: Context, uri: Uri): Attachment {
    val name = displayName(context, uri)
    val size = withContext(Dispatchers.IO) { shortSide(context, uri) }
    val file = File(folder(context), UUID.randomUUID().toString())
    val effects = if (size > VIDEO_SHORT_SIDE) listOf(Presentation.createForShortSide(VIDEO_SHORT_SIDE)) else emptyList()
    val item = EditedMediaItem.Builder(MediaItem.fromUri(uri)).setEffects(Effects(emptyList(), effects)).build()
    val encoder = DefaultEncoderFactory.Builder(context)
        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(VIDEO_BITRATE).build())
        .build()
    try {
        suspendCancellableCoroutine { done ->
            val transformer = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(encoder)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, result: ExportResult) = done.resume(Unit)

                    override fun onError(composition: Composition, result: ExportResult, error: ExportException) =
                        done.resumeWithException(IOException("$name could not be compressed. Send it as Raw instead."))
                })
                .build()
            done.invokeOnCancellation { Handler(Looper.getMainLooper()).post { transformer.cancel() } }
            transformer.start(item, file.path)
        }
        if (file.length() > MAX_UPLOAD_BYTES) throw IOException("$name is larger than 200 MB even when compressed.")
    } catch (e: Exception) {
        file.delete()
        throw e
    }
    return Attachment(file.path, "${name.substringBeforeLast('.')}.mp4", "video/mp4", file.length(), asImage = false)
}

/** Removes copies no prompt refers to any more. Recent ones may still be in an unsent draft. */
fun removeStaleAttachments(context: Context, referenced: Set<String>) {
    val dayAgo = System.currentTimeMillis() - 86_400_000
    folder(context).listFiles()?.filter { it.path !in referenced && it.lastModified() < dayAgo }?.forEach { it.delete() }
}
