package com.alroy.pointify

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PublicCreatorLinkActivity : ComponentActivity() {
    private val client = PublicCreatorClient()
    private val regularShare by lazy { CanonicalRegularShareReader() }
    private val regularShareEnabled by lazy {
        loadPreviewCommunityConfig(this)?.regularCanonicalQuickShareEnabled == true
    }
    private var alias: String? = null
    private var portfolio by mutableStateOf<PublicCreatorPortfolio?>(null)
    private var loading by mutableStateOf(false)
    private var selected by mutableStateOf<PublicCreatorMarker?>(null)
    private var original by mutableStateOf<Bitmap?>(null)
    private var pending: Job? = null
    private var shareProof by mutableStateOf<CanonicalRegularShareProof?>(null)
    private var shareBusy by mutableStateOf(false)
    private var shareJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        alias =
            intent.takeIf {
                it.action == Intent.ACTION_VIEW
            }?.dataString?.let(PublicCreatorLink::alias)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) { CreatorContent() }
            }
        }
        startProfile()
    }

    private fun startProfile() {
        val key = alias ?: return
        load { portfolio = withContext(Dispatchers.IO) { client.first(key) } }
    }

    private fun more(kind: PublicCreatorKind) {
        val shown = portfolio ?: return
        val cursor = shown.section(kind).next ?: return
        load {
            val page =
                withContext(Dispatchers.IO) { client.page(shown.regular.alias, kind, cursor) }
            portfolio = shown.append(kind, cursor, page)
        }
    }

    private fun preview(item: PublicCreatorMarker) {
        val shown = portfolio ?: return
        if (loading) return
        selected = item
        shareProof = null
        load {
            original = withContext(Dispatchers.IO) {
                decodeCreatorBitmap(client.png(shown.regular.alias, item))
            }
            val bitmap = original
            val eligible = regularShareEnabled && item.kind == PublicCreatorKind.Regular
            val current = selected == item && portfolio === shown && bitmap != null
            if (eligible && current) {
                shareJob = lifecycleScope.launch {
                    val proof = withContext(Dispatchers.IO) {
                        regularShare.read(shown.regular.alias, shown.name, item)
                    }
                    if (selected == item && portfolio === shown && original === bitmap) {
                        shareProof = proof
                    }
                }
            }
        }
    }

    private fun load(action: suspend () -> Unit) {
        if (loading) return
        loading = true
        pending = lifecycleScope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                selected = null
                original = null
                portfolio = null
            } finally {
                loading = false
            }
        }
    }

    private fun closeOrBack() {
        if (selected == null) {
            finish()
        } else {
            pending?.cancel()
            shareJob?.cancel()
            shareProof = null
            selected = null
            original = null
        }
    }

    private fun shareSelectedRegular(expected: CanonicalRegularShareProof) {
        val snapshot = portfolio?.let { shown -> original?.let { shown to it } } ?: return
        val (shown, bitmap) = snapshot
        val admitted = regularShareEnabled && !shareBusy
        if (!admitted ||
            !matchesRegularShareSelection(expected, selected, shareProof, shown)
        ) {
            return
        }
        shareBusy = true
        shareJob = lifecycleScope.launch {
            try {
                val fresh = withContext(Dispatchers.IO) {
                    regularShare.read(expected.alias, expected.name, expected.marker)
                }
                val sameSource = portfolio === shown && original === bitmap
                if (sameSource &&
                    matchesRegularShareSelection(expected, selected, shareProof, shown)
                ) {
                    if (shouldDispatchCanonicalRegularShare(
                            expected,
                            fresh,
                            selected,
                            portfolio === shown,
                            original === bitmap,
                            shareProof
                        )
                    ) {
                        launchRegularShare(this@PublicCreatorLinkActivity, expected)
                    } else {
                        shareProof = null
                        Toast.makeText(
                            this@PublicCreatorLinkActivity,
                            R.string.public_creator_unavailable,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } finally {
                shareBusy = false
            }
        }
    }

    @Composable
    private fun CreatorContent() {
        val list = rememberLazyListState()
        val viewed = selected
        val ready = portfolio
        BackHandler(enabled = viewed != null, onBack = ::closeOrBack)
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CreatorBackButton(viewed != null, ::closeOrBack)
            when {
                viewed != null -> {
                    Text(viewed.title, style = MaterialTheme.typography.headlineMedium)
                    val bitmap = original
                    if (bitmap == null) {
                        CircularProgressIndicator()
                    } else {
                        Image(bitmap.asImageBitmap(), contentDescription = viewed.title)
                        shareProof?.takeIf { it.marker == viewed }?.let { proof ->
                            TextButton(onClick = {
                                shareSelectedRegular(proof)
                            }, enabled = !shareBusy) {
                                Text(stringResource(R.string.ui_share))
                            }
                        }
                    }
                }
                ready == null && loading -> CircularProgressIndicator()
                ready == null -> CreatorMissingProfile()
                else -> {
                    Text(ready.name, style = MaterialTheme.typography.headlineMedium)
                    LazyColumn(state = list) {
                        listOf(ready.regular, ready.expert).forEach { section ->
                            item(key = section.kind) { SectionHeader(section) }
                            items(section.markers, key = { it.id }) { marker ->
                                TextButton(onClick = {
                                    preview(marker)
                                }, enabled = !loading) { Text(marker.title) }
                            }
                            if (section.next != null) {
                                item(key = "more-" + section.kind.wire) {
                                    TextButton(onClick = {
                                        more(section.kind)
                                    }, enabled = !loading) {
                                        Text(stringResource(R.string.public_creator_more))
                                    }
                                }
                            }
                        }
                    }
                    if (loading) CircularProgressIndicator()
                }
            }
        }
    }

    private fun openCreatorInBrowser() {
        val key = alias ?: return
        // This existing Pages path is outside the manifest's verified App Link path.
        val uri = Uri.parse("https://alroy214.github.io/Pointify/creator/").buildUpon()
            .appendQueryParameter("creator", key)
            .build()
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.public_creator_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    @Composable
    private fun CreatorMissingProfile() {
        Text(stringResource(R.string.public_creator_unavailable))
        if (alias != null) {
            TextButton(onClick = ::startProfile) {
                Text(stringResource(R.string.public_creator_retry))
            }
            TextButton(onClick = ::openCreatorInBrowser) {
                Text(stringResource(R.string.public_creator_open_github))
            }
        }
    }

    @Composable
    private fun SectionHeader(section: PublicCreatorPage) {
        Text(
            stringResource(
                if (section.kind == PublicCreatorKind.Regular) {
                    R.string.public_creator_regular
                } else {
                    R.string.public_creator_expert
                }
            ),
            style = MaterialTheme.typography.titleLarge
        )
        if (section.markers.isEmpty()) Text(stringResource(R.string.public_creator_empty_section))
    }
}

private const val MAX_CREATOR_BITMAP_EDGE = 1024

private fun decodeCreatorBitmap(bytes: ByteArray): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    require(
        bounds.outMimeType == "image/png" && bounds.outWidth in 1..MAX_CREATOR_BITMAP_EDGE &&
            bounds.outHeight in 1..MAX_CREATOR_BITMAP_EDGE
    )
    return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
}

private fun matchesRegularShareSelection(
    expected: CanonicalRegularShareProof,
    selected: PublicCreatorMarker?,
    activeProof: CanonicalRegularShareProof?,
    portfolio: PublicCreatorPortfolio
): Boolean {
    val sameSelection = selected == expected.marker && activeProof == expected
    val sameCreator = expected.alias == portfolio.regular.alias && expected.name == portfolio.name
    return sameSelection && sameCreator
}

private fun launchRegularShare(
    activity: PublicCreatorLinkActivity,
    proof: CanonicalRegularShareProof
) {
    val intent = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, proof.pageUrl)
    try {
        activity.startActivity(Intent.createChooser(intent, null))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(activity, R.string.public_creator_unavailable, Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun CreatorBackButton(viewingCursor: Boolean, close: () -> Unit) {
    TextButton(onClick = close) {
        val label = if (viewingCursor) {
            R.string.public_creator_back
        } else {
            R.string.public_creator_close
        }
        Text(stringResource(label))
    }
}
