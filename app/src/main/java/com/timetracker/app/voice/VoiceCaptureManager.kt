package com.timetracker.app.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.timetracker.app.logging.TelemetryLogger
import java.util.Locale

enum class VoiceLanguage(val label: String, val bcp47: String?) {
    AUTO("Auto", null),
    CANTONESE("粵語", "yue-Hant-HK"),
    MANDARIN("中文", "zh-CN"),
    ENGLISH("EN", "en-US")
}

class VoiceCaptureManager(
    private val context: Context,
    private val logger: TelemetryLogger
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var retriedColdStart = false

    private fun ensureRecognizer(): SpeechRecognizer {
        return recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also {
            recognizer = it
        }
    }

    fun startListening(
        language: VoiceLanguage = VoiceLanguage.CANTONESE,
        onPartial: (String) -> Unit,
        onFinalResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            val msg = "Speech recognition service unavailable on this device."
            logger.error("VoiceCapture", msg)
            onError(msg)
            return
        }

        retriedColdStart = false
        beginSession(language, onPartial, onFinalResult, onError)
    }

    private fun beginSession(
        language: VoiceLanguage,
        onPartial: (String) -> Unit,
        onFinalResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        val speechRecognizer = ensureRecognizer()
        speechRecognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                logger.trace("VoiceCapture", "Microphone ready")
            }

            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit

            override fun onError(errorCode: Int) {
                if (!retriedColdStart && (errorCode == SpeechRecognizer.ERROR_CLIENT || errorCode == SpeechRecognizer.ERROR_RECOGNIZER_BUSY)) {
                    retriedColdStart = true
                    logger.info("VoiceCapture", "Cold-start recognizer bounce detected; retrying once", mapOf("code" to errorCode))
                    runCatching { speechRecognizer.cancel() }
                    mainHandler.postDelayed({
                        beginSession(language, onPartial, onFinalResult, onError)
                    }, 250L)
                    return
                }
                val message = mapSpeechError(errorCode)
                logger.warn("VoiceCapture", "Speech recognition error", mapOf("code" to errorCode, "msg" to message))
                onError(message)
            }

            override fun onResults(results: Bundle?) {
                val spoken = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                logger.info("VoiceCapture", "Final transcript received", mapOf("text" to spoken, "lang" to language.name))
                if (spoken.isNotBlank()) onFinalResult(spoken) else onError("No speech recognized.")
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                if (partial.isNotBlank()) onPartial(partial)
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val primaryLocale = language.bcp47 ?: Locale.getDefault().toLanguageTag()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, primaryLocale)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, primaryLocale)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)

            // Enable Android 14+ automatic multilingual switching (English / Cantonese / Mandarin)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                putExtra(
                    RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH,
                    RecognizerIntent.LANGUAGE_SWITCH_BALANCED
                )
                if (language == VoiceLanguage.AUTO) {
                    putStringArrayListExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES,
                        arrayListOf("en-US", "yue-Hant-HK", "zh-CN")
                    )
                }
            }
        }
        logger.trace("VoiceCapture", "Starting speech recognition", mapOf("language" to language.name, "locale" to primaryLocale))
        speechRecognizer.startListening(intent)
    }

    fun stopListening() {
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { recognizer?.stopListening() }
    }

    fun destroy() {
        mainHandler.removeCallbacksAndMessages(null)
        runCatching {
            recognizer?.cancel()
            recognizer?.destroy()
        }
        recognizer = null
    }

    private fun mapSpeechError(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "Audio recording error."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network error during speech recognition."
        SpeechRecognizer.ERROR_NO_MATCH -> "Could not match speech. Try speaking clearly."
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech heard. Tap the mic and try again."
        else -> "Speech recognizer error ($code)."
    }
}
