package com.alroy.pointify.nanosandbox

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class SandboxActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var provider: NanoProvider? = null
    private var session: NanoSession? = null
    private var snapshot = NanoSnapshot()
    private var busy = false
    private lateinit var status: TextView
    private lateinit var output: TextView
    private lateinit var prompt: EditText
    private lateinit var checkButton: Button
    private lateinit var downloadButton: Button
    private lateinit var generateButton: Button
    private lateinit var cancelButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val inset = (CONTENT_PADDING_DP * resources.displayMetrics.density).toInt()
            setPadding(inset, inset, inset, inset)
        }
        fun add(view: View) = content.addView(view, MATCH_PARENT, WRAP_CONTENT)
        fun button(label: Int, action: () -> Unit) = Button(this).apply {
            setText(label)
            setOnClickListener { action() }
            add(this)
        }
        add(TextView(this).apply { setText(R.string.notice) })
        status = TextView(this).also(::add)
        status.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        prompt = EditText(this).apply {
            setHint(R.string.hint)
            isSaveEnabled = false
            filters = arrayOf(android.text.InputFilter.LengthFilter(CandidateParser.MAX_PROMPT))
        }.also(::add)
        checkButton = button(R.string.check) { runOperation { it.check(::render) } }
        downloadButton = button(R.string.download) { runOperation { it.download(::render) } }
        generateButton = button(R.string.generate) {
            val description = prompt.text.toString().trim()
            if (description.isBlank()) status.setText(R.string.input_invalid)
            else runOperation { it.generate(description, ::render) }
        }
        cancelButton = button(R.string.cancel) { job?.cancel() }
        output = TextView(this).apply {
            isSaveEnabled = false
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }.also(::add)
        setContentView(ScrollView(this).apply { addView(content) })
        render(snapshot)
        runOperation { it.check(::render) }
    }

    private fun runOperation(block: suspend (NanoSession) -> Unit) {
        if (busy) return
        busy = true
        updateButtons()
        job = scope.launch {
            try {
                val active = session ?: NanoSession(NanoDesigner().also { provider = it })
                    .also { session = it }
                block(active)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                logInitializationFailure(e)
                render(snapshot.copy(state = failure(NanoStage.INITIALIZE, e)))
            } catch (e: LinkageError) {
                logInitializationFailure(e)
                render(snapshot.copy(state = failure(NanoStage.INITIALIZE, e)))
            } finally {
                busy = false
                if (!isDestroyed) updateButtons()
            }
        }
    }

    // Report only types and frames, not exception messages or user prompt data.
    private fun logInitializationFailure(error: Throwable) {
        var cause: Throwable? = error
        repeat(4) {
            val current = cause ?: return
            android.util.Log.e("PointifyNanoInit", current.javaClass.name)
            current.stackTrace.take(40).forEach { frame ->
                android.util.Log.e("PointifyNanoInit", "    at " + frame.toString())
            }
            cause = current.cause
        }
    }

    private fun render(value: NanoSnapshot) {
        if (isDestroyed) return
        snapshot = value
        status.text = when (val state = value.state) {
            NanoState.Checking -> getString(R.string.checking)
            is NanoState.Ready -> getString(R.string.available, state.modelName)
            NanoState.Unavailable -> getString(R.string.unavailable)
            NanoState.DownloadRequired -> getString(R.string.downloadable)
            is NanoState.Downloading -> state.bytes?.let { getString(R.string.download_progress, it) }
                ?: getString(R.string.downloading)
            NanoState.Generating -> getString(R.string.generating)
            NanoState.InvalidCandidate -> getString(R.string.invalid)
            NanoState.Cancelled -> getString(R.string.cancelled)
            is NanoState.Failed -> getString(
                R.string.error_detail,
                state.stage.name,
                state.kind,
                state.code?.toString() ?: getString(R.string.no_error_code),
            )
        }
        output.text = value.candidate?.let {
            getString(R.string.candidate_summary, it.shape, it.fillRgb, it.outlineRgb,
                it.sizeDp, it.strokeDp, it.opacity)
        }.orEmpty()
        updateButtons()
    }

    private fun updateButtons() {
        checkButton.isEnabled = !busy
        downloadButton.isEnabled = !busy && snapshot.state == NanoState.DownloadRequired
        generateButton.isEnabled = !busy &&
            (snapshot.state is NanoState.Ready || snapshot.state == NanoState.InvalidCandidate)
        cancelButton.isEnabled = busy
        prompt.isEnabled = !busy
    }

    override fun onStop() {
        job?.cancel()
        super.onStop()
    }

    override fun onDestroy() {
        scope.cancel()
        provider?.close()
        super.onDestroy()
    }

    private companion object {
        const val CONTENT_PADDING_DP = 24
    }
}
