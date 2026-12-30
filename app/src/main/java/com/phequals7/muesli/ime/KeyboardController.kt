package com.phequals7.muesli.ime

import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.phequals7.muesli.data.SharedStore
import com.phequals7.muesli.data.entity.DictationResult
import com.phequals7.muesli.diagnostics.DiagnosticsLog
import com.phequals7.muesli.engine.SherpaOnnxEngine
import com.phequals7.muesli.engine.SherpaRecognizerHolder
import com.phequals7.muesli.engine.TranscriptionEngine
import com.phequals7.muesli.model.ModelManager
import com.phequals7.muesli.model.SpeechModel
import com.phequals7.muesli.model.SpeechModels
import com.phequals7.muesli.utils.CustomWordMatcher
import com.phequals7.muesli.utils.FillerWordFilter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

enum class KeyboardState {
    IDLE,
    RECORDING,
    TRANSCRIBING,
    FINISHED,
    ERROR
}

class KeyboardController(
    private val context: Context,
    private val textInserter: (String) -> Unit,
    private val textDeleter: (Int) -> Unit
) {
    private val store = SharedStore(context)
    private val scope = CoroutineScope(Dispatchers.Main)

    var state by mutableStateOf(KeyboardState.IDLE)
        private set

    var statusText by mutableStateOf("Tap mic to record")
        private set

    var transcriptionText by mutableStateOf("")
        private set

    var errorMessage by mutableStateOf("")
        private set

    /** Live mic input level 0..1 for the waveform strip. */
    var inputLevel by mutableFloatStateOf(0f)
        private set

    /** Downloaded speech models available for quick switching from the keyboard header. */
    var readyModels by mutableStateOf<List<SpeechModel>>(loadReadyModels())
        private set

    /** Currently selected on-device speech model. */
    var selectedModel by mutableStateOf(SpeechModels.selected(context))
        private set

    /** True when the database holds a non-blank recent dictation result. */
    var hasLatestDictation by mutableStateOf(false)
        private set

    /** True when the "Insert latest" capsule should be shown in the idle state. */
    val canInsertLatest: Boolean
        get() = hasLatestDictation && state != KeyboardState.RECORDING && state != KeyboardState.TRANSCRIBING

    /** True when switching models is currently safe. */
    val canSelectModel: Boolean
        get() = state != KeyboardState.RECORDING && state != KeyboardState.TRANSCRIBING

    /** Mirrored from [SharedStore.inKeyboardLiveTranscript] on each keyboard open. */
    var showLiveTranscript by mutableStateOf(store.inKeyboardLiveTranscript)
        private set

    private var currentEngine: TranscriptionEngine? = null
    private var lastInsertedLength = 0
    private var recordingStartedAt = 0L
    private var activeSessionShortId: String? = null

    /**
     * Refreshes model catalog state, latest-dictation availability, and live
     * transcript preference whenever the keyboard opens (`onStartInputView`).
     */
    fun refreshState() {
        readyModels = loadReadyModels()
        selectedModel = SpeechModels.selected(context)
        showLiveTranscript = store.inKeyboardLiveTranscript
        scope.launch {
            val latest = withContext(Dispatchers.IO) {
                runCatching { store.getLatestDictationResult() }.getOrNull()
            }
            hasLatestDictation = !latest?.text.isNullOrBlank()
        }
    }

    /**
     * Switches the active speech model and resets the shared recognizer holder.
     * Guarded while recording or transcribing.
     */
    fun selectModel(model: SpeechModel) {
        if (state == KeyboardState.RECORDING || state == KeyboardState.TRANSCRIBING) return
        if (model.id == selectedModel.id) return
        if (!ModelManager(context, model).isDownloaded()) return

        store.selectedModelId = model.id
        SherpaRecognizerHolder.reset()
        selectedModel = model
        readyModels = loadReadyModels()
        statusText = "Switched to ${model.shortName}"
        DiagnosticsLog.record(
            component = "ime",
            event = "model_switch",
            modelId = model.id,
        )
    }

    /**
     * Fetches the most recent dictation result and inserts it into the active
     * input field, updating `lastInsertedLength` so "Clear Last" works.
     */
    fun insertLatestDictation() {
        if (state == KeyboardState.RECORDING || state == KeyboardState.TRANSCRIBING) return
        scope.launch {
            val latest = withContext(Dispatchers.IO) {
                runCatching { store.getLatestDictationResult() }.getOrNull()
            }
            val text = latest?.text
            if (text.isNullOrBlank()) {
                hasLatestDictation = false
                statusText = "No recent dictation"
                return@launch
            }
            textInserter(text)
            lastInsertedLength = text.length
            hasLatestDictation = true
            statusText = "Inserted latest"
            DiagnosticsLog.record(
                component = "ime",
                event = "insert_latest",
                id = latest.id.take(8),
                modelId = latest.engineIdentifier,
            )
        }
    }

    fun startDictation() {
        if (state == KeyboardState.RECORDING || state == KeyboardState.TRANSCRIBING) return
        val engine = SherpaOnnxEngine(context).also { currentEngine = it }
        engine.setAmplitudeListener { level -> inputLevel = level }

        val shortId = UUID.randomUUID().toString().take(8)
        val modelId = SpeechModels.selected(context).id
        activeSessionShortId = shortId
        selectedModel = SpeechModels.byId(modelId)

        state = KeyboardState.RECORDING
        statusText = "Listening..."
        transcriptionText = ""
        errorMessage = ""
        inputLevel = 0f
        recordingStartedAt = System.currentTimeMillis()

        DiagnosticsLog.record(
            component = "ime",
            event = "start",
            id = shortId,
            modelId = modelId,
        )

        engine.startListening(
            onPartialResult = { text ->
                transcriptionText = text
            },
            onFinalResult = { text ->
                processAndCommitResult(text)
            },
            onError = { err ->
                val elapsed = if (recordingStartedAt > 0L) System.currentTimeMillis() - recordingStartedAt else null
                state = KeyboardState.ERROR
                errorMessage = err
                statusText = "Error occurred"
                inputLevel = 0f
                DiagnosticsLog.record(
                    component = "ime",
                    event = "error",
                    id = activeSessionShortId,
                    durationMs = elapsed,
                    modelId = selectedModel.id,
                )
                activeSessionShortId = null
            }
        )
    }

    fun stopDictation() {
        if (state != KeyboardState.RECORDING) return
        val elapsed = if (recordingStartedAt > 0L) System.currentTimeMillis() - recordingStartedAt else null
        state = KeyboardState.TRANSCRIBING
        statusText = "Transcribing..."
        inputLevel = 0f
        DiagnosticsLog.record(
            component = "ime",
            event = "stop",
            id = activeSessionShortId,
            durationMs = elapsed,
            modelId = selectedModel.id,
        )
        currentEngine?.stopListening()
    }

    fun cancelDictation() {
        val wasActive = state == KeyboardState.RECORDING || state == KeyboardState.TRANSCRIBING
        val elapsed = if (wasActive && recordingStartedAt > 0L) System.currentTimeMillis() - recordingStartedAt else null
        currentEngine?.cancel()
        state = KeyboardState.IDLE
        statusText = "Tap mic to record"
        transcriptionText = ""
        inputLevel = 0f
        if (wasActive) {
            DiagnosticsLog.record(
                component = "ime",
                event = "cancel",
                id = activeSessionShortId,
                durationMs = elapsed,
                modelId = selectedModel.id,
            )
        }
        activeSessionShortId = null
    }

    /** "Keep mic ready" state: the model is prewarmed and recording would
     * start instantly, but capture only begins on an explicit tap. */
    fun showReadyStatus() {
        if (state == KeyboardState.IDLE) statusText = "Ready — tap mic to record"
    }

    fun clearLastInserted() {
        if (lastInsertedLength > 0) {
            textDeleter(lastInsertedLength)
            lastInsertedLength = 0
            statusText = "Deleted"
        }
    }

    fun insertReturn() {
        textInserter("\n")
        lastInsertedLength = 0 // Don't allow clearing formatting keys
    }

    fun insertSpace() {
        textInserter(" ")
        lastInsertedLength = 0
    }

    /** Punctuation keys, mirroring the iOS keyboard's punctuation row. */
    fun insertPunctuation(mark: String) {
        textInserter(mark)
        lastInsertedLength = 0
    }

    /** Single-character backspace from the punctuation row. */
    fun backspace() {
        textDeleter(1)
        lastInsertedLength = 0
    }

    /** Shows the system input-method picker (the iOS "globe key" equivalent),
     * so the user can switch back to Gboard/Samsung Keyboard. */
    fun switchKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showInputMethodPicker()
    }

    private fun loadReadyModels(): List<SpeechModel> =
        SpeechModels.all.filter { model ->
            ModelManager(context, model).isDownloaded()
        }

    private fun processAndCommitResult(rawText: String) {
        val durationMs = if (recordingStartedAt > 0L) System.currentTimeMillis() - recordingStartedAt else 0L
        val engineId = SpeechModels.selected(context).id
        val shortId = activeSessionShortId

        if (rawText.isBlank()) {
            state = KeyboardState.IDLE
            statusText = "No speech detected"
            DiagnosticsLog.record(
                component = "ime",
                event = "finished",
                id = shortId,
                durationMs = durationMs,
                modelId = engineId,
            )
            activeSessionShortId = null
            return
        }

        scope.launch {
            var processedText = rawText

            // 1. Filler word removal
            if (store.isFillerWordRemovalEnabled) {
                processedText = FillerWordFilter.apply(processedText)
            }

            // 2. Custom dictionary replacements
            if (store.isCustomDictionaryEnabled) {
                val customWords = store.getCustomWords()
                processedText = CustomWordMatcher.apply(processedText, customWords)
            }

            // Save to database
            val result = DictationResult(
                text = processedText,
                engineIdentifier = engineId,
                durationMs = durationMs,
                source = "keyboard",
            )
            store.insertDictationResult(result)

            // Insert into active input field
            textInserter(processedText)
            lastInsertedLength = processedText.length
            hasLatestDictation = processedText.isNotBlank()

            state = KeyboardState.FINISHED
            statusText = "Inserted successfully"
            transcriptionText = processedText

            DiagnosticsLog.record(
                component = "ime",
                event = "finished",
                id = shortId ?: result.id.take(8),
                durationMs = durationMs,
                modelId = engineId,
            )
            activeSessionShortId = null

            // Reset back to idle after a short delay
            delay(1500)
            if (state == KeyboardState.FINISHED) {
                state = KeyboardState.IDLE
                statusText = "Tap mic to record"
                transcriptionText = ""
            }
        }
    }
}
