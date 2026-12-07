package com.alroy.pointify.nanosandbox

import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class SandboxActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var designer: NanoDesigner? = null
    private var availability: Availability? = null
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
            val inset = (24 * resources.displayMetrics.density).toInt()
            setPadding(inset, inset, inset, inset)
        }
        fun add(view: android.view.View) = content.addView(view, MATCH_PARENT, WRAP_CONTENT)
        fun button(label: Int, action: () -> Unit) = Button(this).apply {
            setText(label)
            setOnClickListener { action() }
            add(this)
        }
        add(TextView(this).apply { setText(R.string.notice) })
        status = TextView(this).also(::add)
        status.accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        prompt = EditText(this).apply { setHint(R.string.hint) }.also(::add)
        checkButton = button(R.string.check) { runOperation { refresh(it) } }
        downloadButton = button(R.string.download) {
            runOperation {
                status.setText(R.string.downloading)
                it.download { bytes -> status.text = getString(R.string.download_progress, bytes) }
                refresh(it)
            }
        }
        generateButton = button(R.string.generate) {
            val description = prompt.text.toString().trim()
            if (description.isBlank() || description.length > CandidateParser.MAX_PROMPT) {
                status.setText(R.string.input_invalid)
            } else {
                runOperation {
                    output.text = ""
                    status.setText(R.string.generating)
                    val candidate = it.generate(description)
                    refresh(it)
                    if (candidate == null) status.setText(R.string.invalid)
                    else output.text = candidate.toString()
                }
            }
        }
        cancelButton = button(R.string.cancel) { job?.cancel() }
        output = TextView(this).also(::add)
        setContentView(ScrollView(this).apply { addView(content) })
        runOperation { refresh(it) }
    }

    private fun runOperation(block: suspend (NanoDesigner) -> Unit) {
        if (job?.isActive == true) return
        setBusy(true)
        job = scope.launch {
            try {
                val client = designer ?: NanoDesigner().also { designer = it }
                block(client)
            } catch (e: CancellationException) {
                availability = null
                status.setText(R.string.cancelled)
                throw e
            } catch (e: Exception) {
                availability = null
                status.setText(R.string.error)
            } finally {
                setBusy(false)
            }
        }
    }

    private suspend fun refresh(client: NanoDesigner) {
        status.setText(R.string.checking)
        availability = client.availability()
        when (availability) {
            Availability.READY -> status.text = getString(R.string.available, client.modelName())
            Availability.DOWNLOADABLE -> status.setText(R.string.downloadable)
            Availability.DOWNLOADING -> status.setText(R.string.downloading)
            else -> status.setText(R.string.unavailable)
        }
    }

    private fun setBusy(busy: Boolean) {
        checkButton.isEnabled = !busy
        downloadButton.isEnabled = !busy && availability == Availability.DOWNLOADABLE
        generateButton.isEnabled = !busy && availability == Availability.READY
        cancelButton.isEnabled = busy
        prompt.isEnabled = !busy
    }

    override fun onStop() {
        job?.cancel()
        super.onStop()
    }

    override fun onDestroy() {
        scope.cancel()
        designer?.close()
        super.onDestroy()
    }
}
