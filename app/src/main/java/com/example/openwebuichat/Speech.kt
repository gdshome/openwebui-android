package com.example.openwebuichat

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Turns a markdown reply into text that sounds right when read aloud. */
object SpeechText {

    fun plain(markdown: String): String {
        var t = markdown
        t = t.replace(Regex("```[\\s\\S]*?(```|$)"), "\n") // code blocks aren't worth hearing
        t = t.replace(Regex("\\$\\$[\\s\\S]*?\\$\\$"), " ")   // display maths
        t = t.replace(Regex("!\\[[^\\]]*]\\([^)]*\\)"), "")  // images
        t = t.replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1") // links: keep the words
        t = t.replace(Regex("\\[\\d+(#[^\\]]*)?]"), "")      // citation markers like [1]
        t = t.replace(Regex("`([^`]*)`"), "$1")
        t = t.replace(Regex("(?m)^\\s{0,3}(#{1,6}|>+|[-*+]|\\d+[.)])\\s+"), "")
        // Tables: drop the |---| rule lines and read each row as a list.
        t = t.lines().mapNotNull { line ->
            val row = line.trim()
            when {
                row.matches(Regex("\\|?[\\s:|-]*-{3,}[\\s:|-]*")) -> null
                row.startsWith("|") || row.endsWith("|") ->
                    row.trim('|').split('|').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ") + "."
                else -> line
            }
        }.joinToString("\n")
        t = t.replace(Regex("\\*{1,3}|~~|(?<![\\w])_{1,2}|_{1,2}(?![\\w])"), "")
        t = t.replace(Regex("(?m)^\\s*(-{3,}|\\*{3,})\\s*$"), "")
        t = t.replace(Regex("[ \\t]+"), " ").replace(Regex(" +([.,!?;:])"), "$1")
        t = t.replace(Regex("\\n\\s*\\n+"), "\n").trim()
        return t
    }

    /**
     * Splits text into pieces of at most about [max] characters, at sentence ends where possible.
     * The first piece is kept short so speech starts quickly.
     */
    fun chunks(text: String, max: Int, firstMax: Int = max): List<String> {
        val sentences = text.split(Regex("(?<=[.!?…:;])\\s+|\\n+")).map { it.trim() }.filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        val current = StringBuilder()
        fun limit() = if (out.isEmpty()) firstMax else max
        for (s in sentences) {
            var sentence = s
            // A very long sentence is cut at spaces.
            while (sentence.length > limit()) {
                if (current.isNotEmpty()) { out += current.toString(); current.clear() }
                val cut = sentence.lastIndexOf(' ', limit()).takeIf { it > 0 } ?: limit()
                out += sentence.substring(0, cut).trim()
                sentence = sentence.substring(cut).trim()
            }
            if (sentence.isEmpty()) continue
            if (current.isNotEmpty() && current.length + 1 + sentence.length > limit()) {
                out += current.toString(); current.clear()
            }
            if (current.isNotEmpty()) current.append(' ')
            current.append(sentence)
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }
}

/** Plays the server's speech audio, or speaks with the phone's own voice. Call from the main thread. */
class SpeechPlayer(private val context: Context) {
    private var tts: TextToSpeech? = null

    /** Plays one piece of audio and returns when it has finished. */
    suspend fun playAudio(bytes: ByteArray) = suspendCancellableCoroutine { cont ->
        val file = File(context.cacheDir, "speech-${System.nanoTime()}.audio").apply { writeBytes(bytes) }
        val player = MediaPlayer()
        var released = false
        fun cleanup() {
            if (released) return
            released = true
            try { player.release() } catch (_: Exception) {}
            file.delete()
        }
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            player.setDataSource(file.path)
            player.setOnCompletionListener { cleanup(); if (cont.isActive) cont.resume(Unit) }
            player.setOnErrorListener { _, what, extra ->
                cleanup()
                if (cont.isActive) cont.resumeWithException(IOException("Couldn't play the server's audio ($what/$extra)"))
                true
            }
            player.setOnPreparedListener { it.start() }
            player.prepareAsync()
        } catch (e: Exception) {
            cleanup()
            if (cont.isActive) cont.resumeWithException(e)
        }
        cont.invokeOnCancellation {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                try { if (!released) player.stop() } catch (_: Exception) {}
                cleanup()
            }
        }
    }

    private suspend fun engine(): TextToSpeech {
        tts?.let { return it }
        return suspendCancellableCoroutine { cont ->
            val holder = arrayOfNulls<TextToSpeech>(1)
            holder[0] = TextToSpeech(context.applicationContext) { status ->
                val engine = holder[0]
                if (status == TextToSpeech.SUCCESS && engine != null) {
                    tts = engine
                    if (cont.isActive) cont.resume(engine)
                } else {
                    engine?.shutdown()
                    if (cont.isActive) cont.resumeWithException(IOException("This phone has no text-to-speech voice set up."))
                }
            }
        }
    }

    /** Speaks [text] with the phone's voice and returns when it has finished. */
    suspend fun speakOnPhone(text: String) {
        val engine = engine()
        val parts = SpeechText.chunks(text, (TextToSpeech.getMaxSpeechInputLength() - 100).coerceAtMost(3000))
        if (parts.isEmpty()) return
        val tag = System.nanoTime().toString()
        val last = "$tag-${parts.lastIndex}"
        suspendCancellableCoroutine { cont ->
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == last && cont.isActive) cont.resume(Unit)
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId?.startsWith(tag) == true && cont.isActive) cont.resumeWithException(IOException("The phone's voice failed."))
                }
                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    if (utteranceId?.startsWith(tag) == true && cont.isActive) cont.resume(Unit)
                }
            })
            parts.forEachIndexed { i, p ->
                engine.speak(p, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "$tag-$i")
            }
            cont.invokeOnCancellation { engine.stop() }
        }
    }

    fun release() {
        tts?.shutdown()
        tts = null
    }
}
