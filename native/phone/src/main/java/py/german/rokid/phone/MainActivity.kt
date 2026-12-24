package py.german.rokid.phone

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.view.View
import android.widget.*
import com.rokid.cxr.session.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var manager: CxrSessionManager? = null
    private var token: String? = null
    private var session: CxrSession? = null
    private var sessionStarted = false
    private var authGeneration = 0
    @Volatile private var mic = false
    private val audioBytes = AtomicLong()
    private val lastPeakAt = AtomicLong()
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private lateinit var status: TextView
    private lateinit var log: TextView
    private lateinit var msg: EditText
    private lateinit var meter: TextView
    private var latest = "Привет! Очки подключены."
    private val micTimeout = Runnable { stopMic() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(36), dp(22), dp(36))
            setBackgroundColor(Color.rgb(13, 20, 23))
        }
        val scroll = ScrollView(this).apply { addView(column) }
        setContentView(scroll)
        fun label(text: String, size: Float): TextView = TextView(this).apply {
            this.text = text; textSize = size; setTextColor(Color.rgb(220, 239, 229)); setPadding(0, dp(8), 0, dp(8)); column.addView(this)
        }
        fun button(text: String, action: () -> Unit) {
            column.addView(Button(this).apply { this.text = text; isAllCaps = false; setOnClickListener { safe(action) } })
        }
        label("Rokid Native", 29f)
        label("RV101 • версия 0.1.0", 15f)
        status = label("Связь не проверена", 19f)
        button("1. Проверить Hi Rokid") { checkApp() }
        button("2. Разрешить доступ к очкам") { authorize() }
        button("3. Подключить дисплей") { connect() }
        msg = EditText(this).apply { setText(latest); setTextColor(Color.WHITE); maxLines = 4; hint = "Текст для очков" }
        column.addView(msg)
        button("Показать текст на очках") {
            latest = msg.text.toString().trim().take(200)
            show()
        }
        meter = label("Микрофон: выключен", 15f)
        button("Проверить микрофон (5 секунд)") { startMic() }
        button("Остановить микрофон") { stopMic() }
        button("Тест звука через телефон / Bluetooth") {
            if (ttsReady) tts?.speak("Проверка звука. Рокид Натив.", TextToSpeech.QUEUE_FLUSH, null, "test")
            else record("Русский синтез речи недоступен")
        }
        button("Открыть официальный ChatGPT") {
            val intent = packageManager.getLaunchIntentForPackage("com.openai.chatgpt")
            if (intent != null) startActivity(intent) else record("Установите официальный ChatGPT из Google Play")
        }
        label("ChatGPT открывается отдельно; токен и история аккаунта не запрашиваются. Тест микрофона не сохраняет и не отправляет звук.", 14f)
        button("Отключиться") { disconnect(); record("Сеанс закрыт") }
        log = label("Журнал: только состояния, без токенов и записей речи.", 13f)
        tts = TextToSpeech(this) { code ->
            main.post { if (code == TextToSpeech.SUCCESS && !isDestroyed) ttsReady = (tts?.setLanguage(Locale("ru", "RU")) ?: -2) >= 0 }
        }
        safe { manager = CxrSessionManager.getInstance(applicationContext); checkApp() }
    }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun safe(action: () -> Unit) {
        try { action() } catch (e: Exception) { record("Ошибка: " + e.javaClass.simpleName) }
        catch (e: LinkageError) { record("SDK недоступен: " + e.javaClass.simpleName) }
    }
    private fun record(message: String) {
        main.post {
            if (isDestroyed) return@post
            status.text = message
            log.text = (message + "\n" + log.text).take(2400)
        }
    }
    private fun checkApp(): Boolean {
        val m = manager ?: return false
        val result = m.checkRokidAppCompatibility(this)
        val ok = result is RokidAppStatus.Compatible
        record(if (ok) "Hi Rokid совместим с SDK" else "Hi Rokid не прошёл проверку: " + result.javaClass.simpleName)
        return ok
    }
    private fun authorize() {
        if (!checkApp()) return
        disconnect()
        token = null
        val generation = ++authGeneration
        record("Ожидаю подтверждения в Hi Rokid")
        manager?.requestAuthorization(this, listOf(GlassPermission.MEDIA, GlassPermission.MICROPHONE)) { result ->
            main.post {
                if (isDestroyed || generation != authGeneration) return@post
                authGeneration++
                token = result.token?.takeIf { result.isSuccess && it.isNotBlank() }
                record(if (token != null) "Доступ получен. Нажмите «Подключить дисплей»" else "Авторизация не получена: " + result.errorCode)
            }
        }
        main.postDelayed({ if (!isDestroyed && generation == authGeneration) { authGeneration++; record("Нет ответа от Hi Rokid. Проверьте подключение и повторите.") } }, 45000L)
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        safe { manager?.parseAuthorizationResult(resultCode, data ?: Intent()) }
    }

    private fun connect() {
        val t = token ?: return record("Сначала разрешите доступ в Hi Rokid")
        if (session != null) return record("Сеанс уже существует. При необходимости отключитесь.")
        val s = manager?.create(SessionConfig(
            sessionType = SessionType.CUSTOM_VIEW,
            aiInterceptMode = AiInterceptMode.ALLOW_WITH_PAUSE,
            timeouts = SessionTimeouts(),
            viewData = viewJson()
        )) ?: return record("SDK недоступен")
        session = s
        sessionStarted = false
        s.addLifecycleCallback(object : ISessionLifecycleCbk {
            private fun active(action: () -> Unit) { main.post { if (session === s && !isDestroyed) action() } }
            override fun onConnectResult(success: Boolean, errorCode: SessionErrorCode?) = active {
                if (success) record("Связь принята. Ожидаю запуска дисплея")
                else { if (errorCode == SessionErrorCode.NOT_AUTHENTICATED || errorCode == SessionErrorCode.TOKEN_EXPIRED) token = null
                    disconnect(); record("Подключение не удалось: " + errorCode) }
            }
            override fun onSessionStarted() = active { sessionStarted = true; record("Сеанс запущен. Проверьте изображение на очках."); show() }
            override fun onSessionPaused(reason: PausedReason) = active { sessionStarted = false; stopMic(); record("Пауза: " + reason) }
            override fun onSessionResumed() = active { sessionStarted = true; record("Связь восстановлена"); show() }
            override fun onSessionTerminating(reason: TerminatingReason, gracePeriodMs: Long) = active { sessionStarted = false; stopMic(); record("Сеанс завершается: " + reason) }
            override fun onSessionClosed(reason: CloseReason) = active {
                main.removeCallbacks(micTimeout); mic = false; meter.text = "Микрофон: выключен"
                session = null; sessionStarted = false; token = null; record("Сеанс закрыт: " + reason)
            }
        })
        record("Открываю соединение")
        s.connect(t)
    }
    private fun node(id: String, value: String, size: String, color: String) = JSONObject()
        .put("type", "TextView").put("props", JSONObject()
            .put("id", id).put("layout_width", "match_parent").put("layout_height", "wrap_content")
            .put("gravity", "center").put("text", value).put("textSize", size).put("textColor", color))
    private fun viewJson() = JSONObject().put("type", "LinearLayout").put("props", JSONObject()
        .put("id", "native_root").put("layout_width", "match_parent").put("layout_height", "match_parent")
        .put("orientation", "vertical").put("gravity", "center").put("padding", "12dp")
        .put("backgroundColor", "#FF000000")).put("children", JSONArray()
        .put(node("header", "ROKID NATIVE", "18sp", "#FF40C060"))
        .put(node("message", latest, "24sp", "#FF00FF50"))).toString()
    private fun show() {
        val s = session
        if (s == null || !sessionStarted) return record("Дисплей ещё не готов")
        val update = JSONArray().put(JSONObject().put("action", "update").put("id", "message")
            .put("props", JSONObject().put("text", latest))).toString()
        val result = s.customViewUpdate(update)
        record(if (result.isSuccess) "Текст отправлен. Подтвердите, что видите его в очках." else "Дисплей: ошибка " + result.code)
    }
    private val audio = object : IAudioCallback {
        override fun onAudioReceived(data: ByteArray) {
            if (!mic) return
            val bytes = audioBytes.addAndGet(data.size.toLong())
            val now = android.os.SystemClock.elapsedRealtime()
            val previous = lastPeakAt.get()
            if (now - previous < 200 || !lastPeakAt.compareAndSet(previous, now)) return
            var peak = 0
            for (i in 0 until data.size - 1 step 2) {
                val sample = ((data[i].toInt() and 255) or (data[i + 1].toInt() shl 8)).toShort().toInt()
                peak = maxOf(peak, abs(sample))
            }
            main.post { if (mic && !isDestroyed) meter.text = "Микрофон: ${bytes / 1024} КБ, уровень ${peak * 100 / 32768}%" }
        }
        override fun onAudioError(errorCode: Int, errorMessage: String?) { main.post { if (mic) { stopMic(); record("Микрофон: ошибка " + errorCode) } } }
        override fun onAudioStreamStateChanged(isStreaming: Boolean) { if (!isStreaming) main.post { if (mic) stopMic() } }
    }
    private fun startMic() {
        val s = session
        if (s == null || !sessionStarted) return record("Сначала откройте сеанс")
        if (mic) return
        audioBytes.set(0); lastPeakAt.set(0); mic = true
        s.addAudioCallback(audio)
        val result = s.startAudioStream()
        if (!result.isSuccess) { mic = false; s.removeAudioCallback(audio); record("Не удалось запустить микрофон"); return }
        meter.text = "Слушаю 5 секунд…"
        main.postDelayed(micTimeout, 5000L)
    }
    private fun stopMic() {
        main.removeCallbacks(micTimeout)
        if (!mic) return
        mic = false
        try { session?.stopAudioStream() } catch (_: Exception) {}
        try { session?.removeAudioCallback(audio) } catch (_: Exception) {}
        meter.text = "Получено ${audioBytes.get()} байт. Запись не сохранена."
    }
    private fun disconnect() {
        stopMic()
        val s = session; session = null; sessionStarted = false
        try { s?.close() } catch (_: Exception) {}
    }
    override fun onStop() { stopMic(); super.onStop() }
    override fun onDestroy() {
        disconnect(); token = null; authGeneration++; main.removeCallbacksAndMessages(null)
        tts?.shutdown(); super.onDestroy()
    }
}
