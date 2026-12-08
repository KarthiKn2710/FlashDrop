package com.flashdrop.core.designsystem

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

/** FlashDrop's sound effects, synthesised by tools/make_sounds.py (no third-party audio). */
enum class Sound(internal val res: Int) {
    /** A soft sonar ping, repeated while looking for devices. */
    Radar(R.raw.fd_radar),

    /** A rising chime: every file arrived and verified. */
    Success(R.raw.fd_success),

    /** Two soft falling notes: the transfer failed or was declined. */
    Failure(R.raw.fd_failure),
}

/** App-wide switch for sounds, driven by the Settings toggle like [LocalHapticsEnabled]. */
val LocalSoundsEnabled = staticCompositionLocalOf { true }

/**
 * Plays short interface sounds. They are sonification sounds, so they follow the phone's
 * notification/system volume, and are skipped entirely when the phone is on silent or vibrate.
 */
class Sounds internal constructor(private val context: Context, private val enabled: Boolean) {
    fun play(sound: Sound, volume: Float = 1f) {
        if (!enabled) return
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        SoundBank.play(context, sound, volume)
    }
}

/** One SoundPool for the whole app; sounds are decoded once, on first use. */
private object SoundBank {
    private var pool: SoundPool? = null
    private val ids = HashMap<Sound, Int>()
    private val loaded = HashSet<Int>()
    private val pending = HashMap<Int, Float>()

    @Synchronized
    fun play(context: Context, sound: Sound, volume: Float) {
        val pool = pool ?: create(context.applicationContext)
        val id = ids.getValue(sound)
        // Effects are short and quiet by design: never louder than half the stream volume.
        val level = (volume * 0.5f).coerceIn(0f, 1f)
        if (id in loaded) pool.play(id, level, level, 1, 0, 1f) else pending[id] = level
    }

    private fun create(context: Context): SoundPool {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val created = SoundPool.Builder().setMaxStreams(2).setAudioAttributes(attributes).build()
        created.setOnLoadCompleteListener { p, id, status ->
            synchronized(this) {
                if (status != 0) return@synchronized
                loaded.add(id)
                // The first request for a sound may arrive before it is decoded.
                pending.remove(id)?.let { p.play(id, it, it, 1, 0, 1f) }
            }
        }
        for (sound in Sound.entries) ids[sound] = created.load(context, sound.res, 1)
        pool = created
        return created
    }
}

@Composable
fun rememberSounds(): Sounds {
    val context = LocalContext.current
    val enabled = LocalSoundsEnabled.current
    return remember(context, enabled) { Sounds(context, enabled) }
}

/**
 * Plays the radar ping every few seconds while [active], for at most [maxPings] pings so an
 * idle screen does not keep pinging.
 */
@Composable
fun RadarSound(active: Boolean, intervalMillis: Long = 2_400, maxPings: Int = 12) {
    val sounds = rememberSounds()
    LaunchedEffect(active, sounds) {
        if (!active) return@LaunchedEffect
        delay(400)
        repeat(maxPings) {
            sounds.play(Sound.Radar)
            delay(intervalMillis)
        }
    }
}
