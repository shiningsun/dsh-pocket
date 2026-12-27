/** Voice input, following DSH's desktop dictation: record, transcribe on the desktop, insert editable text. */
package dev.dshcompanion

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SAMPLE_RATE = 16_000
private const val CHUNK_SAMPLES = SAMPLE_RATE / 20
private const val BARS = 80

/** The canonical 16 kHz mono PCM16 WAV the desktop recognizer accepts. */
fun wave(pcm: ByteArray): ByteArray = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN).apply {
    put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray())
    putInt(16).putShort(1).putShort(1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
    put("data".toByteArray()).putInt(pcm.size).put(pcm)
}.array()

/** Blocking capture until [stop] or the limit. The caller holds the microphone permission. */
@SuppressLint("MissingPermission")
private fun CoroutineScope.record(maxSeconds: Int, stop: () -> Boolean, level: (Float) -> Unit): ByteArray {
    val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    val recorder = AudioRecord(
        // Echo cancellation, noise suppression and gain control, as the desktop browser applies.
        // VOICE_RECOGNITION would hand over unprocessed audio, and noise spoils transcripts.
        MediaRecorder.AudioSource.VOICE_COMMUNICATION, SAMPLE_RATE,
        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, CHUNK_SAMPLES * 4),
    )
    // Some phones leave these off even for this source.
    val effects = listOfNotNull(
        NoiseSuppressor.create(recorder.audioSessionId),
        AutomaticGainControl.create(recorder.audioSessionId),
    )
    try {
        effects.forEach { it.enabled = true }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) throw IOException("The microphone is not available.")
        recorder.startRecording()
        val chunk = ShortArray(CHUNK_SAMPLES)
        val pcm = ByteArrayOutputStream()
        val limit = maxSeconds * SAMPLE_RATE * 2
        while (isActive && !stop() && pcm.size() < limit) {
            val count = recorder.read(chunk, 0, chunk.size)
            if (count <= 0) throw IOException("Recording was interrupted. Please try again.")
            var sum = 0f
            val bytes = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until count) {
                bytes.putShort(chunk[i])
                val sample = chunk[i] / 32768f
                sum += sample * sample
            }
            pcm.write(bytes.array(), 0, minOf(count * 2, limit - pcm.size()))
            level(sqrt(sum / count))
        }
        return pcm.toByteArray()
    } finally {
        effects.forEach { it.release() }
        recorder.release()
    }
}

enum class VoicePhase { IDLE, REQUESTING, RECORDING, TRANSCRIBING, FEEDBACK }

/** One composer's dictation. [insert] returns false when the draft changed meanwhile. */
class VoiceInput(private val scope: CoroutineScope) {
    var phase by mutableStateOf(VoicePhase.IDLE)
        private set
    var message by mutableStateOf("")
        private set
    /** A transcript kept back because the draft changed. */
    var pending by mutableStateOf("")
        private set
    var levels by mutableStateOf(FloatArray(BARS))
        private set
    var waking = false
        private set

    private var job: Job? = null
    @Volatile private var stopping = false

    val active get() = phase != VoicePhase.IDLE

    fun requesting() {
        cancel()
        phase = VoicePhase.REQUESTING
    }

    fun feedback(text: String) {
        message = text
        phase = VoicePhase.FEEDBACK
    }

    fun start(api: Api, maxSeconds: Int, wakingUp: Boolean, insert: (String) -> Boolean) {
        cancel()
        waking = wakingUp
        stopping = false
        levels = FloatArray(BARS)
        phase = VoicePhase.RECORDING
        job = scope.launch {
            try {
                val pcm = withContext(Dispatchers.IO) {
                    // Newest level enters on the right and moves left.
                    record(maxSeconds, { stopping }) { level -> levels = levels.copyOfRange(1, BARS) + level }
                }
                phase = VoicePhase.TRANSCRIBING
                val text = api.transcribe(wave(pcm))
                when {
                    text.isEmpty() -> feedback("No speech recognized")
                    !insert(text) -> {
                        pending = text
                        feedback("Your draft changed. The transcript is preserved and can be inserted at the current cursor.")
                    }
                    else -> phase = VoicePhase.IDLE
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                feedback(describe(e))
            }
        }
    }

    /** Stop and transcribe. */
    fun finish() {
        stopping = true
    }

    /** Discard the recording, the request or a held transcript. */
    fun cancel() {
        job?.cancel()
        job = null
        pending = ""
        message = ""
        phase = VoicePhase.IDLE
    }

    fun takePending(): String = pending.also {
        pending = ""
        phase = VoicePhase.IDLE
    }
}

/** The row that replaces the composer's controls while voice input is active. */
@Composable
fun VoiceBar(voice: VoiceInput, modifier: Modifier, insertPending: () -> Unit, again: () -> Unit) = Row(
    modifier,
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    RoundButton(R.drawable.ic_close, if (voice.pending.isEmpty()) "Cancel" else "Discard transcript", voice::cancel)
    if (voice.phase == VoicePhase.RECORDING) {
        Waveform(voice.levels, Modifier.weight(1f).height(24.dp))
        RoundButton(R.drawable.ic_stop, "Stop and transcribe", voice::finish)
    } else {
        if (voice.phase != VoicePhase.FEEDBACK) CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp)
        Text(
            when (voice.phase) {
                VoicePhase.FEEDBACK -> voice.message
                VoicePhase.REQUESTING -> "Allow microphone access…"
                else -> if (voice.waking) "Waking…" else "Transcribing…"
            },
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (voice.phase == VoicePhase.FEEDBACK) {
            if (voice.pending.isNotEmpty()) TextButton(onClick = insertPending) { Text("Insert text") }
            else RoundButton(R.drawable.ic_mic, "Record again", again)
        }
    }
}

@Composable
private fun RoundButton(icon: Int, label: String, onClick: () -> Unit) =
    FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(36.dp)) { Icon(painterResource(icon), label) }

/** Measured microphone levels; silence remains a dotted baseline, and older bars fade. */
@Composable
private fun Waveform(levels: FloatArray, modifier: Modifier) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier) {
        val step = size.width / BARS
        levels.forEachIndexed { index, level ->
            val x = step * index + step / 2
            val half = (1 + minOf(1f, level * 5) * 17) / 40 * size.height
            drawLine(
                color.copy(alpha = minOf(1f, 0.25f + index / 120f)),
                Offset(x, size.height / 2 - half), Offset(x, size.height / 2 + half),
                strokeWidth = step * 0.4f, cap = StrokeCap.Round,
            )
        }
    }
}
