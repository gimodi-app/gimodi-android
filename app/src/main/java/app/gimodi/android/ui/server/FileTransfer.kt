package app.gimodi.android.ui.server

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import app.gimodi.android.core.GimodiJson
import app.gimodi.android.session.ServerSession
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source

object FileTransfer {
    data class PickedFile(val name: String, val size: Long, val mimeType: String?)

    fun describe(context: Context, uri: Uri): PickedFile {
        var name = "datei"
        var size = -1L
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getString(0)?.let { name = it }
                if (!cursor.isNull(1)) size = cursor.getLong(1)
            }
        }
        return PickedFile(name, size, context.contentResolver.getType(uri))
    }

    /** HTTP header values must be ASCII; the server uses the header verbatim as the file name. */
    fun headerSafeName(name: String): String {
        val replaced = name
            .replace("ä", "ae").replace("ö", "oe").replace("ü", "ue")
            .replace("Ä", "Ae").replace("Ö", "Oe").replace("Ü", "Ue").replace("ß", "ss")
        return replaced.map { if (it.code in 0x20..0x7e) it else '_' }.joinToString("").ifBlank { "datei" }
    }

    /** Uploads [uri] to [channelId]; the server then posts the file message itself. */
    suspend fun upload(context: Context, session: ServerSession, channelId: String, uri: Uri, onProgress: (Float) -> Unit) {
        val file = describe(context, uri)
        val maxSize = session.state.value.maxFileSize
        if (maxSize != null && file.size > maxSize) throw IOException("Datei zu groß (max. ${app.gimodi.android.ui.common.formatBytes(maxSize)})")
        val auth = session.uploadAuthHeaders("file", channelId)
        val body = object : RequestBody() {
            override fun contentType(): MediaType? = file.mimeType?.toMediaTypeOrNull()
            override fun contentLength(): Long = file.size
            override fun writeTo(sink: BufferedSink) {
                val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Datei nicht lesbar")
                input.source().use { source ->
                    var written = 0L
                    while (true) {
                        val read = source.read(sink.buffer, 64 * 1024)
                        if (read == -1L) break
                        written += read
                        sink.emitCompleteSegments()
                        if (file.size > 0) onProgress((written.toFloat() / file.size).coerceAtMost(1f))
                    }
                }
            }
        }
        val request = Request.Builder()
            .url("${session.address.httpBase}/files")
            .header("X-Channel-Id", channelId)
            .header("X-Filename", headerSafeName(file.name))
            .apply { auth.forEach { (k, v) -> header(k, v) } }
            .post(body)
            .build()
        withContext(Dispatchers.IO) {
            session.httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val message = runCatching {
                        (GimodiJson.parseToJsonElement(response.body.string()) as JsonObject)["error"]?.let { (it as JsonPrimitive).content }
                    }.getOrNull()
                    throw IOException(message ?: "Upload fehlgeschlagen (HTTP ${response.code})")
                }
            }
        }
    }

    /** Downloads a server file into the cache and opens it with a matching app. */
    suspend fun downloadAndOpen(context: Context, session: ServerSession, url: String, fileId: String, filename: String, mimeType: String) {
        val dir = File(context.cacheDir, "downloads/$fileId").apply { mkdirs() }
        val target = File(dir, filename.replace('/', '_'))
        if (!target.exists() || target.length() == 0L) {
            withContext(Dispatchers.IO) {
                session.httpClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("Download fehlgeschlagen (HTTP ${response.code})")
                    target.outputStream().use { out -> response.body.byteStream().copyTo(out) }
                }
            }
        }
        val contentUri = FileProvider.getUriForFile(context, "${context.packageName}.files", target)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(contentUri, mimeType)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(Intent.createChooser(intent, filename).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            throw IOException("Keine App zum Öffnen gefunden")
        }
    }
}
