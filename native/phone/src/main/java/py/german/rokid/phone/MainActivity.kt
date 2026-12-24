package py.german.rokid.phone

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.view.View
import android.text.InputType
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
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
    private val micTimeout = Runnable { finishMic(voiceMode) }
    @Volatile private var voiceMode = false
    private val pcmLock = Any()
    private var pcm = ByteArrayOutputStream()
    private val executor = Executors.newSingleThreadExecutor()
    private var conversation = JSONArray()
    @Volatile private var operation = 0
    private var busy = false
    private lateinit var pairing: EditText
    private lateinit var question: EditText
    private lateinit var conversationView: TextView
    private lateinit var aiState: TextView
    private var pages = listOf<String>()
    private var page = 0
    private val gatewayUrl = "https://rokid.canfix.com.py"
    private var liveToken = ""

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
        label("RV101 • версия 0.2.0", 15f)
        status = label("Связь не проверена", 19f)
        button("1. Проверить Hi Rokid") { checkApp() }
        button("2. Разрешить доступ к очкам") { authorize() }
        button("3. Подключить дисплей") { connect() }
        label("Мой ChatGPT", 23f)
        label("Твой аккаунт и чаты — в официальном приложении. Голос через Bluetooth, без отдельной оплаты API.", 14f)
        button("Открыть мой ChatGPT") {
            disconnect()
            tts?.stop()
            val intent = packageManager.getLaunchIntentForPackage("com.openai.chatgpt")
            if (intent != null) startActivity(intent) else record("Установите официальный ChatGPT из Google Play")
        }
        label("Ассистент в очках", 23f)
        label("Отдельный API-диалог. При отправке передаются вопрос и недавний контекст на сервер и OpenAI. Голос записывается только по команде, не более 20 секунд.", 14f)
        liveToken = PairingStore.load(this)
        pairing = EditText(this).apply {
            hint = "Код подключения к серверу"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true); isSaveEnabled = false; setTextColor(Color.WHITE)
        }
        column.addView(pairing)
        aiState = label(if (liveToken.isEmpty()) "Сервер не привязан" else "Код сохранён. Проверьте сервер.", 15f)
        button("Сохранить код и проверить сервер") { configureGateway() }
        button("Забыть код подключения") {
            cancelAi(); PairingStore.clear(this); liveToken = ""; pairing.setText(""); aiState.text = "Код удалён"
        }
        question = EditText(this).apply { hint = "Или напишите вопрос"; setTextColor(Color.WHITE); maxLines = 4 }
        column.addView(question)
        button("Задать текстовый вопрос") { askAi(question.text.toString().trim(), null) }
        button("🎙 Начать голосовой вопрос") {
            if (busy) record("Дождитесь ответа") else if (client() != null) { tts?.stop(); startMic(true) }
        }
        button("Отправить голосовой вопрос") { if (mic && voiceMode) finishMic(true) else record("Сначала начните запись") }
        button("Отменить запись / ответ") { cancelAi() }
        button("Следующая часть на дисплее") { if (pages.isNotEmpty()) { page = (page + 1) % pages.size; presentPage() } }
        button("Новый диалог API") { cancelAi(); conversation = JSONArray(); conversationView.text = "Новый диалог"; pages = emptyList(); latest = "Новый диалог"; show() }
        conversationView = label("Здесь появятся вопрос и ответ.", 16f)
        label("Диагностика", 23f)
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
        button("Отключиться") { cancelAi(); disconnect(); record("Сеанс закрыт") }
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
                stopMic(); meter.text = "Микрофон: выключен"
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
    private fun client(): GatewayClient? {
        if (liveToken.isEmpty()) { record("Введите код подключения к серверу"); return null }
        return try { GatewayClient(gatewayUrl, liveToken) } catch (_: Exception) { record("Неверный код подключения"); null }
    }
    private fun configureGateway() {
        if (busy || mic) return record("Сначала завершите текущий запрос")
        val value = pairing.text.toString().trim()
        if (value.isNotEmpty()) {
            try { GatewayClient(gatewayUrl, value); PairingStore.save(this, value); liveToken = value; pairing.setText("") }
            catch (_: Exception) { return record("Код подключения неверного формата") }
        }
        val c = client() ?: return
        val current = ++operation
        busy = true; aiState.text = "Проверяю сервер…"
        executor.execute {
            if (operation != current) return@execute
            try {
                val ready = c.ready()
                main.post { if (!isDestroyed && operation == current) { busy = false; aiState.text = if (ready) "Сервер настроен" else "Ожидается ключ OpenAI на сервере" } }
            } catch (e: Exception) {
                main.post { if (!isDestroyed && operation == current) { busy = false; aiState.text = errorText(e) } }
            }
        }
    }
    private fun errorText(e: Exception): String {
        val code = (e as? GatewayClient.GatewayError)?.code ?: "connection"
        return when (code) {
            "unauthorized", "http_401" -> "Код подключения не принят"
            "not_configured" -> "На сервере ещё не настроен ключ OpenAI"
            "openai_auth" -> "OpenAI не принял ключ сервера"
            "openai_limit" -> "Лимит или баланс OpenAI"
            "rate_limit", "busy" -> "Слишком много запросов. Подождите."
            "no_speech" -> "Речь не распознана. Повторите вопрос."
            "invalid_audio" -> "Звук не получен или слишком короткий"
            else -> "Не удалось получить ответ: проверьте связь и сервер"
        }
    }
    private fun askAi(text: String?, data: ByteArray?) {
        if (busy || mic) return record("Сначала завершите текущий запрос")
        if (text != null && (text.isBlank() || text.length > 4000)) return record("Введите вопрос (до 4000 символов)")
        if (data != null && data.size < 3200) return record("Слишком мало звука. Повторите вопрос.")
        val c = client() ?: return
        val history = JSONArray(conversation.toString())
        val current = ++operation
        busy = true; tts?.stop(); aiState.text = "Отправляю вопрос в OpenAI…"
        latest = "Думаю…"; if (sessionStarted) show()
        executor.execute {
            if (operation != current) return@execute
            try {
                val result = c.ask(history, text, data)
                main.post {
                    if (isDestroyed || operation != current) return@post
                    busy = false
                    conversation.put(JSONObject().put("role", "user").put("content", result.question))
                    conversation.put(JSONObject().put("role", "assistant").put("content", result.answer))
                    while (conversation.length() > 10) { conversation.remove(0); conversation.remove(0) }
                    aiState.text = "Ответ получен"
                    conversationView.text = "Вы: " + result.question + "\n\nИИ: " + result.answer
                    question.setText("")
                    pages = paginate(result.answer); page = 0; presentPage()
                    if (ttsReady && !isFinishing) tts?.speak(result.answer, TextToSpeech.QUEUE_FLUSH, null, "ai-" + current)
                    else record("Ответ выведен текстом; русский TTS недоступен")
                }
            } catch (e: Exception) {
                main.post {
                    if (isDestroyed || operation != current) return@post
                    busy = false; aiState.text = errorText(e); latest = "Ошибка связи с ИИ"; if (sessionStarted) show()
                }
            }
        }
    }
    private fun paginate(value: String): List<String> {
        val result = mutableListOf<String>()
        var rest = value.trim()
        while (rest.isNotEmpty()) {
            val cut = if (rest.length <= 170) rest.length else rest.lastIndexOf(' ', 170).takeIf { it > 85 } ?: 170
            result.add(rest.substring(0, cut)); rest = rest.substring(cut).trimStart()
        }
        return result.ifEmpty { listOf("Нет ответа") }
    }
    private fun presentPage() {
        if (pages.isEmpty()) return
        latest = pages[page] + if (pages.size > 1) "\n" + (page + 1) + "/" + pages.size else ""
        if (sessionStarted) show()
    }
    private fun cancelAi() {
        stopMic(); operation++; busy = false; tts?.stop()
        if (::aiState.isInitialized) aiState.text = "Остановлено (отправленный запрос может завершиться на сервере)"
    }
    private val audio = object : IAudioCallback {
        override fun onAudioReceived(data: ByteArray) {
            if (!mic) return
            if (voiceMode) synchronized(pcmLock) {
                if (mic && voiceMode) {
                    val remaining = GatewayClient.MAX_PCM - pcm.size()
                    if (remaining > 0) pcm.write(data, 0, minOf(remaining, data.size))
                }
            }
            val bytes = audioBytes.addAndGet(data.size.toLong())
            val now = android.os.SystemClock.elapsedRealtime()
            val previous = lastPeakAt.get()
            if (now - previous < 200 || !lastPeakAt.compareAndSet(previous, now)) return
            var peak = 0
            for (i in 0 until data.size - 1 step 2) {
                val sample = ((data[i].toInt() and 255) or (data[i + 1].toInt() shl 8)).toShort().toInt()
                peak = maxOf(peak, abs(sample))
            }
            main.post { if (mic && !isDestroyed) run {
                val level = "Микрофон: ${bytes / 1024} КБ, уровень ${peak * 100 / 32768}%"
                meter.text = level; if (voiceMode) aiState.text = level
            } }
        }
        override fun onAudioError(errorCode: Int, errorMessage: String?) { main.post { if (mic) { stopMic(); record("Микрофон: ошибка " + errorCode) } } }
        override fun onAudioStreamStateChanged(isStreaming: Boolean) { if (!isStreaming) main.post { if (mic) stopMic() } }
    }
    private fun startMic(forQuestion: Boolean = false) {
        val s = session
        if (s == null || !sessionStarted) return record("Сначала откройте сеанс")
        if (mic || busy) return
        synchronized(pcmLock) { pcm.reset(); voiceMode = forQuestion }
        audioBytes.set(0); lastPeakAt.set(0); mic = true
        s.addAudioCallback(audio)
        val result = s.startAudioStream()
        if (!result.isSuccess) { mic = false; voiceMode = false; s.removeAudioCallback(audio); record("Не удалось запустить микрофон"); return }
        meter.text = if (forQuestion) "Слушаю до 20 секунд…" else "Слушаю 5 секунд…"
        if (forQuestion) { latest = "Слушаю…"; show() }
        main.postDelayed(micTimeout, if (forQuestion) 20000L else 5000L)
    }
    private fun stopMic() { finishMic(false) }
    private fun finishMic(send: Boolean) {
        main.removeCallbacks(micTimeout)
        if (!mic) return
        mic = false
        val data = synchronized(pcmLock) {
            val result = if (send && voiceMode) pcm.toByteArray() else null
            pcm.reset(); voiceMode = false; result
        }
        try { session?.stopAudioStream() } catch (_: Exception) {}
        try { session?.removeAudioCallback(audio) } catch (_: Exception) {}
        meter.text = "Получено ${audioBytes.get()} байт. Запись не сохранена."
        if (data != null) askAi(null, data)
    }
    private fun disconnect() {
        stopMic()
        val s = session; session = null; sessionStarted = false
        try { s?.close() } catch (_: Exception) {}
    }
    override fun onStop() { cancelAi(); super.onStop() }
    override fun onDestroy() {
        disconnect(); token = null; authGeneration++; main.removeCallbacksAndMessages(null)
        executor.shutdownNow(); tts?.shutdown(); super.onDestroy()
    }
}
