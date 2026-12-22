package talq.app.call

import android.content.Context
import android.media.AudioManager

/**
 * Whether the phone is in a call of any app: a regular phone call, or another call app. Read from the audio mode, which
 * needs no permission and which call apps set for the length of a call; an app that does not set it goes unnoticed.
 * A call that only rings (MODE_RINGTONE) does not count.
 */
internal fun phoneInCall(context: Context): Boolean =
    when (context.getSystemService(AudioManager::class.java)?.mode) {
        AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION,
        // The same with the sound sent to another device (Android 13 and later).
        AudioManager.MODE_CALL_REDIRECT, AudioManager.MODE_COMMUNICATION_REDIRECT,
        -> true
        else -> false
    }
