package py.german.rokid.phone

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Private, local user data. No photos, bookmarks or audio are uploaded. */
class HubLocal(private val ctx: Context, private val changed: () -> Unit) {
    data class Chat(val title: String, val url: String)
    data class Track(val title: String, val uri: String)
    private val prefs = ctx.getSharedPreferences("hub_local_v1", Context.MODE_PRIVATE)
    private val photoDir = File(ctx.filesDir, "gallery").apply { mkdirs() }
    private val formatter = SimpleDateFormat("dd.MM HH:mm", Locale("ru", "RU"))
    val chats = ArrayList<Chat>()
    val tracks = ArrayList<Track>()
    private var player: MediaPlayer? = null
    private var prepared = false
    private var startWhenPrepared = false
    var trackIndex = 0
        private set
    var playerStatus = "Выберите аудиофайлы на телефоне"
        private set

    init {
        try {
            val json = JSONArray(prefs.getString("chats", "[]"))
            for (i in 0 until json.length()) {
                val item = json.getJSONObject(i)
                val url = item.getString("url")
                if (validChat(url)) chats.add(Chat(item.getString("title"), url))
            }
        } catch (_: Exception) {}
        try {
            val json = JSONArray(prefs.getString("tracks", "[]"))
            for (i in 0 until json.length()) {
                val item = json.getJSONObject(i)
                val uri = item.getString("uri")
                if (Uri.parse(uri).scheme == "content") tracks.add(Track(item.getString("title"), uri))
            }
            if (tracks.isNotEmpty()) playerStatus = "Готово к воспроизведению"
        } catch (_: Exception) {}
    }

    fun validChat(value: String): Boolean {
        val uri = Uri.parse(value)
        if (uri.scheme != "https" || uri.host != "chatgpt.com" || uri.userInfo != null || uri.port != -1) return false
        val p = uri.pathSegments
        return (p.size == 2 && p[0] == "c" && p[1].matches(Regex("[a-zA-Z0-9_-]{6,128}"))) ||
            (p.size == 4 && p[0] == "g" && p[2] == "c" && p[3].matches(Regex("[a-zA-Z0-9_-]{6,128}")))
    }
    fun addChat(name: String, url: String): Boolean {
        if (!validChat(url) || name.isBlank() || name.length > 60 || chats.size >= 60) return false
        if (chats.any { it.url == url }) return false
        chats.add(Chat(name.trim(), url)); saveChats(); return true
    }
    fun deleteChat(chat: Chat) { chats.remove(chat); saveChats() }
    private fun saveChats() {
        prefs.edit().putString("chats", JSONArray().apply {
            chats.forEach { put(JSONObject().put("title", it.title).put("url", it.url)) }
        }.toString()).apply()
    }

    fun photos(): List<File> = photoDir.listFiles()?.filter { it.isFile && it.extension in setOf("webp","jpg","png") }
        ?.sortedByDescending { it.lastModified() } ?: emptyList()
    fun photoTitle(file: File) = formatter.format(Date(file.lastModified()))
    fun savePhoto(bytes: ByteArray): File? {
        if (bytes.size !in 100..16_000_000) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0 || opts.outWidth > 10000 || opts.outHeight > 10000) return null
        val ext = when(opts.outMimeType) { "image/webp" -> "webp"; "image/jpeg" -> "jpg"; "image/png" -> "png"; else -> return null }
        val file = File(photoDir, UUID.randomUUID().toString() + "." + ext)
        return try { file.writeBytes(bytes); file } catch (_: Exception) { file.delete(); null }
    }

    /** 96x54 one-bit dithered thumbnail, 648 bytes before Base64. Original stays local. */
    fun thumbnail(file: File): String? {
        if (file.parentFile != photoDir || !file.isFile) return null
        val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
        val src = BitmapFactory.decodeFile(file.path, opts) ?: return null
        val out = Bitmap.createScaledBitmap(src, 96, 54, true)
        val pixels = IntArray(96 * 54)
        out.getPixels(pixels, 0, 96, 0, 0, 96, 54)
        val matrix = intArrayOf(0,8,2,10,12,4,14,6,3,11,1,9,15,7,13,5)
        val bits = ByteArray(648)
        for (i in pixels.indices) {
            val c = pixels[i]
            val lum = (((c shr 16) and 255) * 77 + ((c shr 8) and 255) * 150 + (c and 255) * 29) shr 8
            val threshold = matrix[(i / 96 % 4) * 4 + (i % 96 % 4)] * 16 + 8
            if (lum > threshold) bits[i / 8] = (bits[i / 8].toInt() or (1 shl (7 - i % 8))).toByte()
        }
        if (out !== src) out.recycle()
        src.recycle()
        return Base64.encodeToString(bits, Base64.NO_WRAP)
    }

    fun addTrack(uri: Uri, flags: Int) {
        if (uri.scheme != "content" || tracks.size >= 100 || tracks.any { it.uri == uri.toString() }) return
        try {
            ctx.contentResolver.takePersistableUriPermission(uri, flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val title = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: "Аудиофайл"
            tracks.add(Track(title.take(100), uri.toString()))
            prefs.edit().putString("tracks", JSONArray().apply {
                tracks.forEach { put(JSONObject().put("title", it.title).put("uri", it.uri)) }
            }.toString()).apply()
            playerStatus = "Добавлено: " + title.take(70)
            changed()
        } catch (_: Exception) { playerStatus = "Не удалось сохранить доступ к файлу"; changed() }
    }
    fun currentTrack() = tracks.getOrNull(trackIndex)?.title ?: "Нет аудиофайлов"
    fun playing(): Boolean = try { player?.isPlaying == true } catch (_: Exception) { false }
    fun play(index: Int = trackIndex) {
        if (tracks.isEmpty()) { playerStatus = "Добавьте аудиофайлы на телефоне"; changed(); return }
        if (index !in tracks.indices) return
        if (index == trackIndex && player != null) {
            if (prepared) try { player?.start(); playerStatus = "Воспроизведение"; changed() } catch (_: Exception) { release(); playerStatus = "Ошибка воспроизведения"; changed() }
            else startWhenPrepared = true
            return
        }
        release()
        trackIndex = index
        val mp = MediaPlayer()
        player = mp; prepared = false; startWhenPrepared = true
        try {
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            mp.setDataSource(ctx, Uri.parse(tracks[index].uri))
            mp.setOnPreparedListener {
                if (player === mp) {
                    prepared = true
                    if (startWhenPrepared) { mp.start(); playerStatus = "Воспроизведение" } else playerStatus = "Пауза"
                    changed()
                }
            }
            mp.setOnErrorListener { _, _, _ ->
                if (player === mp) { release(); playerStatus = "Файл недоступен или формат не поддержан"; changed() }; true
            }
            mp.setOnCompletionListener { if (player === mp) { if (trackIndex + 1 < tracks.size) next(1) else { release(); playerStatus = "Список закончен"; changed() } } }
            playerStatus = "Загрузка файла"; changed()
            mp.prepareAsync()
        } catch (_: Exception) { release(); playerStatus = "Не удалось открыть аудиофайл"; changed() }
    }
    fun pause() {
        startWhenPrepared = false
        if (playing()) try { player?.pause() } catch (_: Exception) {}
        if (player != null) { playerStatus = "Пауза"; changed() }
    }
    fun toggle() { if (playing() || player != null && !prepared && startWhenPrepared) pause() else play() }
    fun next(delta: Int) { if (tracks.isNotEmpty()) play((trackIndex + delta + tracks.size) % tracks.size) else play() }
    fun release() {
        try { player?.release() } catch (_: Exception) {}
        player = null; prepared = false; startWhenPrepared = false
    }
}
