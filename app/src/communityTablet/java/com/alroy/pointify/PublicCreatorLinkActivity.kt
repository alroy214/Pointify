package com.alroy.pointify

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class PublicCreatorLinkActivity : ComponentActivity() {
    private var loading by mutableStateOf(true)
    private var profile by mutableStateOf<PublicCreatorCard?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val alias = intent.takeIf { it.action == Intent.ACTION_VIEW }
            ?.dataString?.let(PublicCreatorLink::alias)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) { CreatorContent() }
            }
        }
        lifecycleScope.launch {
            profile = alias?.let {
                withContext(Dispatchers.IO) { runCatching { fetchPublicCreator(it) }.getOrNull() }
            }
            loading = false
        }
    }

    @Composable
    private fun CreatorContent() {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            TextButton(onClick = { finish() }) {
                Text(stringResource(R.string.public_creator_close))
            }
            if (loading) {
                CircularProgressIndicator()
            } else {
                val card = profile
                if (card == null) {
                    Text(stringResource(R.string.public_creator_unavailable))
                } else {
                    Text(card.name, style = MaterialTheme.typography.headlineMedium)
                    Text(stringResource(R.string.public_creator_cursors))
                    card.designs.forEach { Text(it) }
                }
            }
        }
    }
}

private data class PublicCreatorCard(val name: String, val designs: List<String>)
private const val MAX_CREATOR_BYTES = 16_384
private const val MAX_PUBLIC_DESIGNS = 2
private const val PUBLIC_CREATOR_TIMEOUT_MS = 5_000
private const val CREATOR_READ_CHUNK = 1_024
private const val MAX_PUBLIC_LABEL = 100

private fun fetchPublicCreator(alias: String): PublicCreatorCard? {
    val index = fetchCreatorDocument(PublicCreatorLink.publicDocument(alias))
    require(index.keys().asSequence().toSet() == setOf("alias", "name", "items"))
    require(index.getJSONObject("alias").firestoreString() == alias)
    val name = requireNotNull(publicLabel(index.getJSONObject("name").firestoreString()))
    val items = creatorItemIds(index.getJSONObject("items"))
    val titles = items.mapNotNull { item ->
        val path = PublicCreatorLink.publicItem(alias, item)
        runCatching { fetchCreatorTitle(path, item) }.getOrNull()
    }
    return titles.takeIf { it.isNotEmpty() }?.let { PublicCreatorCard(name, it) }
}

private fun creatorItemIds(array: JSONObject): List<String> {
    require(array.keys().asSequence().toSet() == setOf("arrayValue"))
    val values = array.getJSONObject("arrayValue").getJSONArray("values")
    require(values.length() in 1..MAX_PUBLIC_DESIGNS)
    val ids = (0 until values.length()).map { values.getJSONObject(it).firestoreString() }
    require(ids.distinct().size == ids.size && ids.all(PublicCreatorLink::validOpaqueId))
    return ids
}

private fun fetchCreatorTitle(path: String, item: String): String {
    val fields = fetchCreatorDocument(path)
    require(fields.keys().asSequence().toSet() == setOf("id", "title"))
    require(fields.getJSONObject("id").firestoreString() == item)
    return requireNotNull(publicLabel(fields.getJSONObject("title").firestoreString()))
}

private fun fetchCreatorDocument(path: String): JSONObject {
    val url = URL(PublicCreatorLink.firestoreUrl(path))
    val connection = url.openConnection() as HttpURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = PUBLIC_CREATOR_TIMEOUT_MS
        connection.readTimeout = PUBLIC_CREATOR_TIMEOUT_MS
        connection.useCaches = false
        connection.setRequestProperty("Accept", "application/json")
        require(connection.responseCode == HttpURLConnection.HTTP_OK)
        require(connection.contentType?.substringBefore(';')?.trim() == "application/json")
        val body = ByteArrayOutputStream()
        connection.inputStream.use { input ->
            val buffer = ByteArray(CREATOR_READ_CHUNK)
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                require(body.size() + size <= MAX_CREATOR_BYTES)
                body.write(buffer, 0, size)
            }
        }
        val document = JSONObject(body.toByteArray().toString(Charsets.UTF_8))
        require(document.opt("name") == path)
        return document.getJSONObject("fields")
    } finally {
        connection.disconnect()
    }
}

private fun JSONObject.firestoreString(): String {
    require(keys().asSequence().toSet() == setOf("stringValue"))
    return opt("stringValue") as? String ?: error("Expected string")
}

private fun publicLabel(value: Any?): String? = (value as? String)?.takeIf { name ->
    name.isNotBlank() && name.length <= MAX_PUBLIC_LABEL && name.none(Char::isISOControl)
}
