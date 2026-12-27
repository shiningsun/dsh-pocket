package dev.dshcompanion

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import androidx.media3.common.MediaItem
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs the real codecs on generated media, never on anything from the phone's gallery. */
@RunWith(AndroidJUnit4::class)
class CompressionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun source(name: String) = File(context.filesDir, "outbox").apply { mkdirs() }.resolve(name)

    private fun uri(file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    /** Noise, so that the JPEG is large. */
    private fun photo(): File {
        val random = Random(1)
        val bitmap = createBitmap(4000, 3000)
        val row = IntArray(4000)
        for (y in 0 until 3000) {
            for (x in row.indices) row[x] = Color.rgb(random.nextInt(256), random.nextInt(256), random.nextInt(256))
            bitmap.setPixels(row, 0, 4000, 0, y, 4000, 1)
        }
        return source("test-photo.jpg").also { file -> file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it) } }
    }

    private fun video(still: File): File {
        val file = source("test-video.mp4")
        val done = CountDownLatch(1)
        var failure: ExportException? = null
        Handler(Looper.getMainLooper()).post {
            val image = MediaItem.Builder().setUri(Uri.fromFile(still)).setImageDurationMs(2_000).build()
            Transformer.Builder(context)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, result: ExportResult) = done.countDown()

                    override fun onError(composition: Composition, result: ExportResult, error: ExportException) {
                        failure = error
                        done.countDown()
                    }
                })
                .build()
                .start(EditedMediaItem.Builder(image).setFrameRate(30).build(), file.path)
        }
        assertTrue(done.await(90, TimeUnit.SECONDS))
        failure?.let { throw it }
        return file
    }

    private fun shortSide(path: String): Int {
        val retriever = MediaMetadataRetriever()
        retriever.setDataSource(path)
        val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)!!.toInt()
        val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)!!.toInt()
        retriever.release()
        return minOf(width, height)
    }

    @Test fun photosShrinkUnlessRaw() = runBlocking {
        val original = photo()
        val raw = mediaAttachment(context, uri(original), raw = true)
        assertArrayEquals(original.readBytes(), File(raw.path).readBytes())
        assertEquals(false, raw.asImage)

        val small = mediaAttachment(context, uri(original), raw = false)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(small.path, bounds)
        assertEquals(2048, bounds.outWidth)
        assertEquals(1536, bounds.outHeight)
        assertTrue(small.size < original.length() / 2)
        assertTrue(small.asImage)

        // A camera photo: compressing replaces the original.
        val shot = source("IMG_test.jpg").also { original.copyTo(it, overwrite = true) }
        assertTrue(photoAttachment(context, shot, raw = false).asImage)
        assertTrue(!shot.exists())
        listOf(original, File(raw.path), File(small.path)).forEach { it.delete() }
        Unit
    }

    @Test fun videosShrinkUnlessRaw() {
        val still = photo()
        val original = video(still)
        runBlocking(Dispatchers.Main) {
            val raw = mediaAttachment(context, uri(original), raw = true)
            assertArrayEquals(original.readBytes(), File(raw.path).readBytes())

            val small = mediaAttachment(context, uri(original), raw = false)
            assertEquals("video/mp4", small.mime)
            assertEquals(720, shortSide(small.path))
            assertTrue("${small.size} of ${original.length()}", small.size < original.length())
            listOf(File(raw.path), File(small.path)).forEach { it.delete() }
        }
        original.delete()
        still.delete()
    }

    @Test fun sentPhotosAndVideosKeepASmallThumbnail() {
        val still = photo()
        val film = video(still)
        val note = source("note.txt").apply { writeText("not a picture") }
        fun attachment(file: File, mime: String) = Attachment(file.path, file.name, mime, file.length(), asImage = false)
        val attached = listOf(attachment(still, "image/jpeg"), attachment(film, "video/mp4"), attachment(note, "text/plain"))

        saveThumbnails(context, "thumbnail-test", attached)
        // The upload copies are deleted once sent; the thumbnails stay.
        listOf(still, film, note).forEach { it.delete() }

        val previews = savedPreviews(context, "thumbnail-test", attached.map { it.name })
        assertEquals(listOf(true, true, false), previews.map { it.file != null })
        assertEquals(listOf(false, true, false), previews.map { it.video })
        previews.mapNotNull { it.file }.forEach {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(it.path, bounds)
            assertTrue("${bounds.outWidth}x${bounds.outHeight}", maxOf(bounds.outWidth, bounds.outHeight) in 1..320)
        }
        clearThumbnails(context)
        assertTrue(savedPreviews(context, "thumbnail-test", listOf("a")).single().file == null)
    }
}

