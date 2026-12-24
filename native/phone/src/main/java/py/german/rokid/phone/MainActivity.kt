package py.german.rokid.phone

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import com.rokid.cxr.Caps
import java.io.File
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
    private var sessionConnecting = false
    private var hubSession = false
    private var foreground = false
    private var authGeneration = 0
    private var authInProgress = false
    private lateinit var authorizationState: TextView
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
    private lateinit var local: HubLocal
    private lateinit var summary: TextView
    private var screen = "home"
    private var chatPage = 0
    private var galleryPage = 0
    private var trackPage = 0
    private var trackIndices = listOf<Int>()
    private var chatsShown = listOf<HubLocal.Chat>()
    private var photosShown = listOf<File>()
    private var photoPending = false
    private var photoGeneration = 0
    private val pickAudio = 9204
        private val itemsPerPage = 6
    
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        local = HubLocal(this) { if (!isDestroyed) {
            updateSummary()
            if (screen == "player" && sessionStarted && hubSession) playerScreen()
        } }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(36), dp(22), dp(36))
            setBackgroundColor(Color.rgb(13, 20, 23))
        }
        val scroll = ScrollView(this).apply { addView(column) }
        setContentView(scroll)
        var destination = column
        fun label(text: String, size: Float): TextView = TextView(this).apply {
            this.text = text; textSize = size; setTextColor(Color.rgb(220, 239, 229))
            setPadding(dp(3), dp(8), dp(3), dp(8)); destination.addView(this)
        }
        fun button(text: String, action: () -> Unit) {
            val b = Button(this).apply {
                this.text = text; isAllCaps = false; textSize = 16f; setTextColor(0xffe4fff4.toInt())
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat(); setColor(0xff1b3936.toInt())
                    setStroke(dp(1), 0xff2b5a50.toInt())
                }
                minHeight = dp(52); setPadding(dp(10), dp(10), dp(10), dp(10))
                setOnClickListener { safe(action) }
            }
            destination.addView(b, LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(7) })
        }
        label("Rokid Hub", 30f).setTypeface(null, Typeface.BOLD)
        label("Управление очками • RV101", 15f)
        status = label("Подключение не установлено", 17f)
        token = RokidAuthStore.load(this)
        authorizationState = label(if (token != null) "Разрешение сохранено" else "Подтвердите доступ при первом запуске", 13f)
        button("Подключить очки / открыть Hub") { connectOrAuthorize(true, !menuInstalled()) }
        button("Установить меню заново") { connectOrAuthorize(true, true) }
        summary = label("", 15f)
        updateSummary()
        label("Мои чаты", 23f)
        button("Открыть ChatGPT на телефоне") { openChatGPT() }
        button("Мои закладки и чаты") { showBookmarks() }
        button("Добавить чат") { addBookmarkDialog() }
        label("Камера и галерея", 23f)
        button("Сделать фото очками") { capturePhoto() }
        button("Моя галерея") { showGallery() }
        label("Аудиоплеер", 23f)
        button("Добавить свои аудиофайлы") { chooseAudio() }
        button("Выбрать трек") { chooseTrack() }
        button("▶ / ⏸ Воспроизвести / пауза") { local.toggle() }
        button("Предыдущий / следующий") {
            AlertDialog.Builder(this).setItems(arrayOf("Предыдущий", "Следующий")) { _, i -> local.next(if(i == 0) -1 else 1) }.show()
        }
        label("Голосовой ассистент • API", 23f)
        val voicePanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        column.addView(voicePanel)
        button("Настройки голосового ассистента") { voicePanel.visibility = if (voicePanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        destination = voicePanel
        label("Ассистент в очках", 23f)
        label("Отдельный API-диалог. При отправке передаются вопрос и недавний контекст на сервер и OpenAI. Голос записывается только по команде, не более 20 секунд.", 14f)
        liveToken = PairingStore.load(this)
        pairing = EditText(this).apply {
            hint = "Код подключения к серверу"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true); isSaveEnabled = false; setTextColor(Color.WHITE)
        }
        destination.addView(pairing)
        aiState = label(if (liveToken.isEmpty()) "Сервер не привязан" else "Код сохранён. Проверьте сервер.", 15f)
        button("Сохранить код и проверить сервер") { configureGateway() }
        button("Забыть код подключения") {
            cancelAi(); PairingStore.clear(this); liveToken = ""; pairing.setText(""); aiState.text = "Код удалён"
        }
        question = EditText(this).apply { hint = "Или напишите вопрос"; setTextColor(Color.WHITE); maxLines = 4 }
        destination.addView(question)
        button("Задать текстовый вопрос") { askAi(question.text.toString().trim(), null) }
        button("🎙 Начать голосовой вопрос") {
            if (busy) record("Дождитесь ответа") else if (client() != null) { tts?.stop(); startMic(true) }
        }
        button("Отправить голосовой вопрос") { if (mic && voiceMode) finishMic(true) else record("Сначала начните запись") }
        button("Отменить запись / ответ") { cancelAi() }
        button("Следующая часть на дисплее") { if (pages.isNotEmpty()) { page = (page + 1) % pages.size; presentPage() } }
        button("Новый диалог API") { cancelAi(); conversation = JSONArray(); conversationView.text = "Новый диалог"; pages = emptyList(); latest = "Новый диалог"; show() }
        conversationView = label("Здесь появятся вопрос и ответ.", 16f)
        destination = column
        val supportPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        button("Настройки подключения") { supportPanel.visibility = if (supportPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        column.addView(supportPanel)
        destination = supportPanel
        button("Проверить Hi Rokid") { checkApp() }
        button("Переподключить дисплей (диагностика)") { connectOrAuthorize(false, false) }
        button("Забыть разрешение") {
            authGeneration++; authInProgress = false
            cancelAi(); disconnect(); clearAuth()
            record("Доступ удалён на телефоне. Отозвать его также можно в Hi Rokid.")
        }
        msg = EditText(this).apply { setText(latest); setTextColor(Color.WHITE); maxLines = 4; hint = "Текст для очков" }
        destination.addView(msg)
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
        button("Отключиться") { cancelAi(); disconnect(); record("Сеанс закрыт. Сохранённый доступ не удалён.") }
        log = label("Журнал: только состояния, без токенов и записей речи.", 13f)
        destination = column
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
    private fun clearAuth() {
        token = null
        RokidAuthStore.clear(this)
        authorizationState.text = "Требуется разрешение Hi Rokid"
    }

    private fun connectOrAuthorize(hub: Boolean, install: Boolean) {
        if (authInProgress) return record("Дождитесь ответа Hi Rokid")
        if (token == null) authorize { if (foreground && !isDestroyed) safe { connect(hub, install) }
            else record("Доступ получен. Откройте меню.") }
        else connect(hub, install)
    }

    private fun authorize(after: (() -> Unit)? = null) {
        if (authInProgress) return record("Дождитесь ответа Hi Rokid")
        if (token != null) {
            record("Доступ уже сохранён. Повторное разрешение не требуется.")
            after?.invoke()
            return
        }
        if (!checkApp()) return
        val m = manager ?: return record("SDK недоступен")
        authInProgress = true
        val generation = ++authGeneration
        authorizationState.text = "Ожидаю разрешение Hi Rokid"
        record("Ожидаю подтверждения в Hi Rokid")
        try {
            m.requestAuthorization(this, listOf(GlassPermission.MEDIA, GlassPermission.MICROPHONE, GlassPermission.CAMERA)) { result ->
                main.post {
                    if (isDestroyed || generation != authGeneration) return@post
                    authGeneration++
                    authInProgress = false
                    val issued = result.token?.takeIf { result.isSuccess && it.isNotBlank() }
                    if (issued == null) {
                        clearAuth()
                        record("Авторизация не получена: " + result.errorCode)
                        return@post
                    }
                    token = issued
                    try {
                        RokidAuthStore.save(this, issued)
                        authorizationState.text = "Доступ сохранён на телефоне"
                    } catch (_: Exception) {
                        authorizationState.text = "Доступ получен только на текущий сеанс"
                    }
                    record("Доступ получен. Можно открыть меню.")
                    after?.invoke()
                }
            }
        } catch (_: Exception) {
            authInProgress = false
            authGeneration++
            authorizationState.text = "Не удалось запросить доступ"
            record("Не удалось открыть окно авторизации")
            return
        }
        main.postDelayed({
            if (!isDestroyed && generation == authGeneration) {
                authGeneration++
                authInProgress = false
                authorizationState.text = "Ответ не получен"
                record("Нет ответа от Hi Rokid. Повторите при необходимости.")
            }
        }, 45000L)
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == pickAudio) {
            if (resultCode == RESULT_OK && data != null) {
                data.clipData?.let { clip -> for (i in 0 until clip.itemCount) local.addTrack(clip.getItemAt(i).uri, data.flags) }
                data.data?.let { local.addTrack(it, data.flags) }
                updateSummary()
            }
            return
        }
        safe { manager?.parseAuthorizationResult(resultCode, data ?: Intent()) }
    }

    private fun openChatGPT() {
        local.pause()
        val intent = packageManager.getLaunchIntentForPackage("com.openai.chatgpt")
        if (intent == null) return record("Установите официальный ChatGPT из Google Play")
        cancelAi()
        // Don't close the authorized Hub session just because the user opens ChatGPT.
        // Android or Rokid may pause it; the authorized token survives a normal close.
        if (!hubSession) disconnect()
        tts?.stop()
        if (hubSession && sessionStarted) sendScreen("account", "ChatGPT", "Открываю официальный ChatGPT. Голос включается в нём.", listOf("Мои чаты" to "hub_chats"))
        startActivity(intent)
    }

    private fun connect(hub: Boolean = false, install: Boolean = false) {
        val t = token ?: return record("Сначала разрешите доступ в Hi Rokid")
        if (session != null) {
            if (sessionConnecting) return record("Соединение ещё устанавливается")
            if (hubSession == hub && sessionStarted && !install) return record("Меню уже подключено.")
            if (hubSession == hub && !sessionStarted && !install) {
                disconnect()
                main.postDelayed({ if (!isDestroyed && session == null && foreground) safe { connect(hub, false) } }, 750L)
                record("Переподключаю без повторной авторизации")
                return
            }
            disconnect()
            main.postDelayed({ if (!isDestroyed && session == null && foreground) safe { connect(hub, install) } }, 750L)
            return
        }
        val config = if (hub) {
            val apk = java.io.File(filesDir, "rokid-launcher.apk")
            if (install) {
                try {
                    assets.open("rokid-launcher.apk").use { input -> apk.outputStream().use { input.copyTo(it) } }
                } catch (_: Exception) { return record("APK для очков отсутствует в сборке") }
            }
            SessionConfig(
                sessionType = SessionType.CUSTOM_APP,
                aiInterceptMode = AiInterceptMode.ALLOW_WITH_PAUSE,
                timeouts = SessionTimeouts(),
                glassesPackageName = "py.german.rokid.hub.glasses",
                glassesActivityName = "py.german.rokid.launcher.LauncherActivity",
                glassesApkPath = if (install) apk.absolutePath else null
            )
        } else SessionConfig(
            sessionType = SessionType.CUSTOM_VIEW,
            aiInterceptMode = AiInterceptMode.ALLOW_WITH_PAUSE,
            timeouts = SessionTimeouts(),
            viewData = viewJson()
        )
        val s = manager?.create(config) ?: return record("SDK недоступен")
        session = s
        sessionConnecting = true
        hubSession = hub
        sessionStarted = false
        if (hub) s.addCustomCmdCallback(object : ICustomCmdSessionCallback {
            override fun onCustomCmdResult(cmd: String, data: ByteArray?) {
                main.post {
                    if (session !== s || !sessionStarted || isDestroyed) return@post
                    safe { handleHubCommand(cmd) }
                }
            }
        })
        s.addImageCallback(object : IImageCallback {
            override fun onImageReceived(data: ByteArray) {
                main.post {
                    if (session !== s || !photoPending || isDestroyed) return@post
                    photoPending = false; photoGeneration++
                    val file = local.savePhoto(data)
                    updateSummary()
                    if (file != null) {
                        record("Фото сохранено в личной галерее")
                        photoScreen(file)
                    } else {
                        record("Не удалось сохранить фото")
                        cameraScreen("Фото не сохранено")
                    }
                }
            }
            override fun onImageError(errorCode: SessionErrorCode, v1ErrorCode: Int, v1ErrorMessage: String?) {
                main.post {
                    if (session !== s || !photoPending) return@post
                    photoPending = false; photoGeneration++
                    record("Камера: ошибка " + errorCode)
                    cameraScreen("Ошибка камеры: " + errorCode)
                }
            }
        })
        s.addLifecycleCallback(object : ISessionLifecycleCbk {
            private fun active(action: () -> Unit) { main.post { if (session === s && !isDestroyed) action() } }
            override fun onConnectResult(success: Boolean, errorCode: SessionErrorCode?) = active {
                if (success) record("Связь принята. Ожидаю запуска дисплея")
                else { if (errorCode == SessionErrorCode.NOT_AUTHENTICATED || errorCode == SessionErrorCode.TOKEN_EXPIRED) clearAuth()
                    disconnect()
                    record("Подключение не удалось: " + errorCode + if (hub && !install) ". Нажмите «Установить меню заново»." else "") }
            }
            override fun onSessionStarted() = active {
                sessionConnecting = false; sessionStarted = true
                if (hub) {
                    getSharedPreferences("hub_install", MODE_PRIVATE).edit().putBoolean("installed", true).apply()
                    record("Очки подключены. Rokid Hub готов.")
                } else { record("Дисплей подключён"); show() }
            }
            override fun onSessionPaused(reason: PausedReason) = active { sessionConnecting = false; sessionStarted = false; stopMic(); record("Пауза: " + reason) }
            override fun onSessionResumed() = active { sessionConnecting = false; sessionStarted = true; record("Связь восстановлена"); if (!hub) show() }
            override fun onSessionTerminating(reason: TerminatingReason, gracePeriodMs: Long) = active { sessionConnecting = false; sessionStarted = false; stopMic(); record("Сеанс завершается: " + reason) }
            override fun onSessionClosed(reason: CloseReason) = active {
                stopMic(); photoPending = false; photoGeneration++; meter.text = "Микрофон: выключен"
                session = null; sessionConnecting = false; sessionStarted = false; hubSession = false
                val cause = reason.toString().uppercase(Locale.ROOT)
                if (cause.contains("TOKEN_EXPIRED") || cause.contains("NOT_AUTHENTICATED") ||
                    cause.contains("AUTH_REVOKED") || cause.contains("PERMISSION_REVOKED")) clearAuth()
                record("Сеанс закрыт: " + reason + if (token != null) ". Доступ сохранён." else ". Нужно разрешение.")
            }
        })
        record("Открываю соединение")
        try { s.connect(t) } catch (_: Exception) {
            disconnect(); record("Не удалось начать соединение. Доступ сохранён.")
            return
        }
        main.postDelayed({
            if (session === s && sessionConnecting) {
                disconnect()
                record("Очки не подтвердили запуск за 90 секунд. Доступ сохранён.")
            }
        }, 90000L)
    }

    private fun menuInstalled() = getSharedPreferences("hub_install", MODE_PRIVATE).getBoolean("installed", false)

    private fun updateSummary() {
        if (!::summary.isInitialized || !::local.isInitialized) return
        summary.text = "Чаты: ${local.chats.size}   Фото: ${local.photos().size}   Аудио: ${local.tracks.size}\n" + local.currentTrack() + " • " + local.playerStatus
    }
    private fun sendScreen(name: String, title: String, body: String, items: List<Pair<String,String>>, thumb: String? = null) {
        val s = session ?: return
        if (!sessionStarted || !hubSession) return
        screen = name
        val obj = JSONObject().put("screen",name).put("title",title.take(36)).put("body",body.take(300))
            .put("items",JSONArray().apply { items.take(10).forEach { (label, cmd) -> put(JSONObject().put("name",label.take(42)).put("cmd",cmd)) } })
        if (thumb != null) obj.put("thumb",thumb)
        val result = s.sendCustomCmd("hub_screen_v1", Caps().apply { write(obj.toString()) }, ByteArray(0))
        if (!result.isSuccess) record("Очки не приняли страницу: " + result.code)
    }

    private fun handleHubCommand(cmd: String) {
        when (cmd) {
            "rokid_native_open_chatgpt" -> {
                if (foreground && hasWindowFocus()) openChatGPT()
                else sendScreen("account", "ChatGPT", "Откройте Rokid Hub на телефоне и повторите.", listOf("Открыть ChatGPT" to cmd))
            }
            "hub_chats" -> { chatPage = 0; chatScreen() }
            "hub_chats_next" -> { chatPage++; chatScreen() }
            "hub_chats_prev" -> { chatPage = (chatPage-1).coerceAtLeast(0); chatScreen() }
            "hub_camera" -> cameraScreen()
            "hub_snap" -> capturePhoto()
            "hub_gallery" -> { galleryPage = 0; galleryScreen() }
            "hub_gallery_next" -> { galleryPage++; galleryScreen() }
            "hub_gallery_prev" -> { galleryPage = (galleryPage-1).coerceAtLeast(0); galleryScreen() }
            "hub_player" -> playerScreen()
            "hub_tracks" -> { trackPage=0; trackScreen() }
            "hub_tracks_next" -> { trackPage++; trackScreen() }
            "hub_tracks_prev" -> { trackPage=(trackPage-1).coerceAtLeast(0); trackScreen() }
            "hub_play" -> { local.toggle(); playerScreen() }
            "hub_prev" -> { local.next(-1); playerScreen() }
            "hub_next" -> { local.next(1); playerScreen() }
            "hub_voice" -> voiceScreen()
            "hub_voice_start" -> { if (liveToken.isEmpty()) voiceScreen() else if (!busy && !mic) { startMic(true) } else voiceScreen("Запрос уже выполняется") }
            "hub_voice_send" -> { if (mic && voiceMode) finishMic(true) else voiceScreen("Запись не начата") }
            "hub_voice_cancel" -> { cancelAi(); voiceScreen("Остановлено") }
            "hub_voice_next" -> { if (pages.isNotEmpty()) { page = (page + 1) % pages.size; presentPage() } else voiceScreen() }
            "hub_voice_new" -> { cancelAi(); conversation = JSONArray(); pages = emptyList(); voiceScreen("Новый диалог") }
            else -> {
                if (cmd.startsWith("hub_chat_")) {
                    val chat = cmd.removePrefix("hub_chat_").toIntOrNull()?.let { chatsShown.getOrNull(it) }
                    if (chat != null) {
                        if (foreground && hasWindowFocus()) {
                            sendScreen("account", chat.title, "Открываю сохранённый чат на телефоне",listOf("Мои чаты" to "hub_chats"))
                            openBookmark(chat)
                        } else sendScreen("account", chat.title, "Откройте Rokid Hub на телефоне", listOf("Выбрать чат" to "hub_chats"))
                    }
                } else if(cmd.startsWith("hub_track_")) {
                    val index=cmd.removePrefix("hub_track_").toIntOrNull()?.let{trackIndices.getOrNull(it)}
                    if(index!=null) { local.play(index); playerScreen() }
                } else if (cmd.startsWith("hub_photo_")) {
                    val file = cmd.removePrefix("hub_photo_").toIntOrNull()?.let { photosShown.getOrNull(it) }
                    if (file != null && file.isFile) photoScreen(file) else galleryScreen()
                }
            }
        }
    }
    private fun chatScreen() {
        val count = local.chats.size
        chatPage = chatPage.coerceIn(0, ((count-1)/itemsPerPage).coerceAtLeast(0))
        chatsShown = local.chats.drop(chatPage * itemsPerPage).take(itemsPerPage)
        val list = chatsShown.mapIndexed { i, chat -> chat.title to "hub_chat_$i" }.toMutableList()
        if (chatPage > 0) list.add("Назад по списку" to "hub_chats_prev")
        if ((chatPage+1)*itemsPerPage<count) list.add("Ещё чаты" to "hub_chats_next")
        list.add("Открыть ChatGPT" to "rokid_native_open_chatgpt")
        sendScreen("chats", "Мои чаты", if(count==0) "Добавьте приватную закладку в Rokid Hub на телефоне" else "", list)
    }
    private fun addBookmarkDialog() {
        val panel = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(20),dp(10),dp(20),0) }
        val name = EditText(this).apply { hint="Название чата"; setSingleLine(true) }
        val url = EditText(this).apply { hint="https://chatgpt.com/c/…"; inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI; setSingleLine(true) }
        panel.addView(name); panel.addView(url)
        val dialog = AlertDialog.Builder(this).setTitle("Личная закладка").setView(panel)
            .setMessage("В браузере телефона скопируйте адрес своего открытого чата (не ссылку «Поделиться»).")
            .setPositiveButton("Сохранить",null).setNegativeButton("Отмена",null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (local.addChat(name.text.toString().trim(),url.text.toString().trim())) {
                    dialog.dismiss(); updateSummary(); if (screen=="chats") chatScreen()
                } else url.error="Нужен уникальный приватный адрес chatgpt.com/c/… и название"
            }
        }
        dialog.show()
    }
    private fun openBookmark(chat: HubLocal.Chat) {
        if (!local.validChat(chat.url)) return
        try {
            // Only the official HTTPS page. Android may open the official app or the user's browser.
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(chat.url)))
        } catch (_: Exception) { record("Нет приложения для открытия ссылки") }
    }
    private fun showBookmarks() {
        if (local.chats.isEmpty()) { addBookmarkDialog(); return }
        AlertDialog.Builder(this).setTitle("Мои чаты").setItems(local.chats.map{it.title}.toTypedArray()) { _,i ->
            val chat = local.chats.getOrNull(i) ?: return@setItems
            AlertDialog.Builder(this).setTitle(chat.title).setItems(arrayOf("Открыть","Удалить закладку")){_,j ->
                if(j==0) openBookmark(chat) else { local.deleteChat(chat); updateSummary(); if(screen=="chats") chatScreen() }
            }.show()
        }.setPositiveButton("Добавить"){_,_->addBookmarkDialog()}.setNegativeButton("Закрыть",null).show()
    }
    private fun cameraScreen(message: String = "Снимок сохранится только на телефоне") =
        sendScreen("camera","Камера",message,listOf("Сделать фото" to "hub_snap","Моя галерея" to "hub_gallery"))
    private fun capturePhoto() {
        val s = session
        if (s == null || !sessionStarted) { record("Подключите очки для съёмки"); return }
        if (photoPending) { cameraScreen("Снимок уже выполняется"); return }
        photoPending = true; val g=++photoGeneration
        cameraScreen("Снимаю…")
        val result = s.takePhoto(1280,720,85)
        if (!result.isSuccess) {
            photoPending=false; photoGeneration++
            record("Камера недоступна: " + result.code); cameraScreen("Камера: " + result.code)
            return
        }
        main.postDelayed({
            if (photoPending && g==photoGeneration) {
                photoPending=false; photoGeneration++
                record("Очки не вернули снимок"); cameraScreen("Фото не получено")
            }
        },25000)
    }
    private fun galleryScreen() {
        val files=local.photos()
        galleryPage=galleryPage.coerceIn(0,((files.size-1)/itemsPerPage).coerceAtLeast(0))
        photosShown=files.drop(galleryPage*itemsPerPage).take(itemsPerPage)
        val list=photosShown.mapIndexed { i,f -> local.photoTitle(f) to "hub_photo_$i" }.toMutableList()
        if(galleryPage>0) list.add("Предыдущие фото" to "hub_gallery_prev")
        if((galleryPage+1)*itemsPerPage<files.size) list.add("Ещё фото" to "hub_gallery_next")
        list.add("Сделать фото" to "hub_snap")
        sendScreen("gallery","Моя галерея",if(files.isEmpty()) "Пока нет снимков" else "",list)
    }
    private fun photoScreen(file: File) {
        sendScreen("photo","Фото " + local.photoTitle(file),"",listOf("Галерея" to "hub_gallery","Сделать фото" to "hub_snap"),local.thumbnail(file))
    }
    private fun showGallery() {
        val files=local.photos()
        if(files.isEmpty()) { AlertDialog.Builder(this).setTitle("Моя галерея").setMessage("Пока нет снимков. Подключите очки и сделайте фото.").setPositiveButton("OK",null).show();return }
        AlertDialog.Builder(this).setTitle("Личная галерея").setItems(files.map{local.photoTitle(it)}.toTypedArray()) { _,i ->
            val file=files[i]
            val bmp=BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply{inSampleSize=2})
            val view=ImageView(this).apply{setImageBitmap(bmp);adjustViewBounds=true;scaleType=ImageView.ScaleType.FIT_CENTER}
            val d=AlertDialog.Builder(this).setTitle(local.photoTitle(file)).setView(view)
                .setNegativeButton("Закрыть",null).setPositiveButton("Показать в очках"){_,_->photoScreen(file)}
                .setNeutralButton("Удалить"){_,_->AlertDialog.Builder(this).setMessage("Удалить этот снимок?").setNegativeButton("Отмена",null).setPositiveButton("Удалить"){_,_->file.delete();updateSummary()}.show()}.create()
            d.setOnDismissListener { view.setImageDrawable(null);bmp?.recycle() }; d.show()
        }.setNegativeButton("Закрыть",null).show()
    }
    private fun chooseAudio() {
        try {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type="audio/*";putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            },pickAudio)
        } catch (_:Exception) { record("Системный выбор файлов недоступен") }
    }
    private fun chooseTrack() {
        if(local.tracks.isEmpty()) { chooseAudio();return }
        AlertDialog.Builder(this).setTitle("Мои аудиофайлы").setItems(local.tracks.map{it.title}.toTypedArray()){_,i->local.play(i)}.setPositiveButton("Добавить"){_,_->chooseAudio()}.setNegativeButton("Закрыть",null).show()
    }
    private fun playerScreen() = sendScreen("player","Аудиоплеер",local.currentTrack().take(70)+"\n"+local.playerStatus.take(70),
        listOf((if(local.playing()) "Пауза" else "Воспроизвести") to "hub_play","Список аудио" to "hub_tracks","Следующий" to "hub_next","Предыдущий" to "hub_prev"))
    private fun trackScreen() {
        val count=local.tracks.size
        trackPage=trackPage.coerceIn(0,((count-1)/itemsPerPage).coerceAtLeast(0))
        trackIndices=(trackPage*itemsPerPage until minOf((trackPage+1)*itemsPerPage,count)).toList()
        val list=trackIndices.mapIndexed{i,index->local.tracks[index].title.take(42) to "hub_track_$i"}.toMutableList()
        if(trackPage>0) list.add("Назад по списку" to "hub_tracks_prev")
        if((trackPage+1)*itemsPerPage<count) list.add("Ещё аудио" to "hub_tracks_next")
        list.add("Плеер" to "hub_player")
        sendScreen("tracks","Мои аудиофайлы",if(count==0)"Добавьте аудио на телефоне" else "",list)
    }
    private fun voiceScreen(message:String = "") {
        val configured=liveToken.isNotEmpty()
        val body=if(message.isNotBlank())message else if(configured)"Нажмите ОК и задайте вопрос. Ответ на дисплее и голосом." else "Настройте сервер OpenAI в приложении на телефоне. Личный аккаунт доступен отдельно."
        sendScreen("voice","Голосовой ассистент",body,if(configured)listOf("Говорить" to "hub_voice_start","Новый диалог" to "hub_voice_new")else listOf("Мой ChatGPT" to "rokid_native_open_chatgpt"))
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
        if (s == null || !sessionStarted) return record("Сначала подключите очки")
        if (hubSession) {
            val opts = if (mic && voiceMode) listOf("Отправить" to "hub_voice_send", "Отмена" to "hub_voice_cancel")
                else if (busy) listOf("Отмена" to "hub_voice_cancel")
                else listOf("Следующая часть" to "hub_voice_next", "Продолжить разговор" to "hub_voice_start", "Новый диалог" to "hub_voice_new")
            sendScreen(if (busy || mic) "voice" else "answer", "Ассистент API", latest, opts)
            return
        }
        val update = JSONArray().put(JSONObject().put("action", "update").put("id", "message")
            .put("props", JSONObject().put("text", latest))).toString()
        val result = s.customViewUpdate(update)
        record(if (result.isSuccess) "Текст отправлен. Подтвердите, что видите его в очках." else "Дисплей: ошибка " + result.code)
    }
    private fun client(): GatewayClient? {
        if (liveToken.isEmpty()) { record("Введите код подключения к серверу"); if (hubSession && sessionStarted) voiceScreen(); return null }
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
        local.pause()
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
        local.pause()
        synchronized(pcmLock) { pcm.reset(); voiceMode = forQuestion }
        audioBytes.set(0); lastPeakAt.set(0); mic = true
        s.addAudioCallback(audio)
        val result = s.startAudioStream()
        if (!result.isSuccess) { mic = false; voiceMode = false; s.removeAudioCallback(audio); record("Не удалось запустить микрофон"); if (hubSession) voiceScreen("Микрофон недоступен"); return }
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
        if (data != null) {
            if (data.size < 3200) { record("Слишком мало звука"); if (hubSession) voiceScreen("Повторите вопрос") }
            else askAi(null, data)
        }
    }
    private fun disconnect() {
        stopMic()
        photoPending = false; photoGeneration++
        screen = "home"
        val s = session; session = null; sessionConnecting = false; sessionStarted = false; hubSession = false
        try { s?.close() } catch (_: Exception) {}
    }
    override fun onResume() { super.onResume(); foreground = true }
    override fun onPause() { foreground = false; super.onPause() }
    override fun onStop() { cancelAi(); super.onStop() }
    override fun onDestroy() {
        disconnect(); token = null; authGeneration++; main.removeCallbacksAndMessages(null)
        local.release(); executor.shutdownNow(); tts?.shutdown(); super.onDestroy()
    }
}
