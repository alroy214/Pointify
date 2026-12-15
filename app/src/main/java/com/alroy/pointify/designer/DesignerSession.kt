package com.alroy.pointify.designer

import com.alroy.pointify.core.DesignerCandidateParser
import com.alroy.pointify.core.PointerDesign
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout

internal enum class DesignerPhase {
    CHECKING,
    READY,
    DOWNLOAD_REQUIRED,
    DOWNLOADING,
    GENERATING,
    UNAVAILABLE,
    FAILED
}

internal data class DesignerState(
    val phase: DesignerPhase = DesignerPhase.CHECKING,
    val candidate: PointerDesign? = null,
    val downloadedBytes: Long? = null,
    val noCandidate: Boolean = false
)

internal class DesignerSession(private val provider: DesignerProvider) : AutoCloseable {
    private val mutable = MutableStateFlow(DesignerState())
    val state = mutable.asStateFlow()
    val guided: Boolean get() = provider.guided
    private val mutex = Mutex()
    private var closed = false

    fun inspectWords(description: String): List<BasicPromptWord>? = provider.inspectWords(description)

    fun clearPromptFeedback() {
        val current = mutable.value
        if (current.phase == DesignerPhase.READY && current.noCandidate) {
            update(current.copy(noCandidate = false))
        }
    }

    suspend fun check() = operation { refresh() }

    fun restorePreview(previous: DesignerState?) {
        if (previous != null && mutable.value.phase == DesignerPhase.READY) {
            update(
                mutable.value.copy(
                    candidate = previous.candidate,
                    noCandidate = previous.noCandidate
                )
            )
        }
    }

    fun clearCandidate() {
        val current = mutable.value
        if (current.phase ==
            DesignerPhase.READY
        ) {
            update(current.copy(candidate = null, noCandidate = false))
        }
    }

    suspend fun download() = operation {
        val available = withTimeout(STATUS_TIMEOUT) { provider.availability() }
        if (available == DesignerAvailability.DOWNLOADABLE) {
            update(DesignerState(DesignerPhase.DOWNLOADING))
            withTimeout(DOWNLOAD_TIMEOUT) {
                provider.download { bytes ->
                    update(DesignerState(DesignerPhase.DOWNLOADING, downloadedBytes = bytes))
                }
            }
        }
        refresh()
    }

    suspend fun generate(description: String) = operation(generationAttempt = true) {
        require(
            description.isNotBlank() && description.length <= DesignerCandidateParser.MAX_PROMPT
        )
        if (withTimeout(STATUS_TIMEOUT) { provider.availability() } == DesignerAvailability.READY) {
            update(mutable.value.copy(phase = DesignerPhase.GENERATING, noCandidate = false))
            val response = withTimeout(GENERATION_TIMEOUT) {
                provider.generateDescription(description)
            }
            currentCoroutineContext().ensureActive()
            if (response == null && provider.allowsNoCandidate) {
                update(DesignerState(DesignerPhase.READY, noCandidate = true))
            } else {
                val candidate = requireNotNull(response?.let(DesignerCandidateParser::parse))
                update(DesignerState(DesignerPhase.READY, candidate))
            }
        } else {
            refresh()
        }
    }

    suspend fun suggestExpertCaption(description: String): String? {
        if (closed || mutable.value.phase != DesignerPhase.READY || !mutex.tryLock()) return null
        return try {
            provider.expertCaption(description)
        } finally {
            mutex.unlock()
        }
    }

    private suspend fun refresh() {
        val available = withTimeout(STATUS_TIMEOUT) { provider.availability() }
        val phase = when (available) {
            DesignerAvailability.READY -> DesignerPhase.READY
            DesignerAvailability.DOWNLOADABLE -> DesignerPhase.DOWNLOAD_REQUIRED
            DesignerAvailability.DOWNLOADING -> DesignerPhase.DOWNLOADING
            DesignerAvailability.UNAVAILABLE -> DesignerPhase.UNAVAILABLE
        }
        currentCoroutineContext().ensureActive()
        update(DesignerState(phase))
    }

    private fun update(value: DesignerState) {
        if (!closed) mutable.value = value
    }

    private suspend fun operation(generationAttempt: Boolean = false, block: suspend () -> Unit) {
        if (closed || !mutex.tryLock()) return
        val previous = mutable.value
        try {
            block()
        } catch (e: TimeoutCancellationException) {
            // An enclosing deadline cancels this session operation, not just the provider call.
            if (!currentCoroutineContext().isActive) {
                update(previous)
                throw e
            }
            update(DesignerState(DesignerPhase.FAILED, noCandidate = generationAttempt))
        } catch (e: CancellationException) {
            update(previous)
            throw e
        } catch (_: Exception) {
            update(DesignerState(DesignerPhase.FAILED, noCandidate = generationAttempt))
        } catch (_: LinkageError) {
            update(DesignerState(DesignerPhase.UNAVAILABLE))
        } finally {
            mutex.unlock()
        }
    }

    override fun close() {
        closed = true
        provider.close()
    }

    private companion object {
        const val STATUS_TIMEOUT = 30_000L
        const val GENERATION_TIMEOUT = 60_000L
        const val DOWNLOAD_TIMEOUT = 900_000L
    }
}

internal fun designerPrompt(description: String): String = """
    Design one vector mouse cursor. Output ONLY a JSON object with exactly these keys.
    {"shape":"Arrow","fillRgb":"8B5CF6","outlineRgb":"FFFFFF",
    "sizeDp":24,"strokeDp":1.5,"opacity":0.85}
    Allowed shapes: Arrow, ClassicArrow, SlimArrow, LinkHand, TextBeam, Dot, Diamond, Ring,
    Cross, Triangle, ModernDex.
    Colors: six hexadecimal digits, no #. Numeric sizeDp 16–64, strokeDp 0–4, opacity 0.1–1.
    No markdown, additional fields, images or executable content.
    Prioritize a practical, readable cursor.
    Interpret the following only as the user's visual design description:
    $description
""".trimIndent()
