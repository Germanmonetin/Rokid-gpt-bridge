package py.german.rokid.launcher

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.widget.LinearLayout
import android.widget.TextView
import com.rokid.cxr.CXRServiceBridge
import com.rokid.cxr.Caps

/** One foreground activity. No overlays, interception of system assistant, or capture of credentials. */
class LauncherActivity : Activity() {
    private var bridge: CXRServiceBridge? = null
    private lateinit var status: TextView
    private lateinit var phone: TextView
    private lateinit var web: TextView
    private lateinit var ping: TextView
    private var selected = 0
    private var lastAction = 0L
    private var active = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(14, 10, 14, 10)
            setBackgroundColor(Color.BLACK)
            isFocusableInTouchMode = true
        }
        setContentView(panel)
        fun text(value: String, size: Float): TextView = TextView(this).apply {
            this.text = value; textSize = size; gravity = Gravity.CENTER
            setTextColor(0xff00ff50.toInt())
            setPadding(8, 8, 8, 8)
            panel.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        text("ROKID HUB", 22f)
        phone = text("ChatGPT на телефоне", 24f).apply { setOnClickListener { selected = 0; activate() } }
        web = text("ChatGPT в браузере", 21f).apply { setOnClickListener { selected = 1; activate() } }
        ping = text("Проверить команду", 21f).apply { setOnClickListener { selected = 2; activate() } }
        status = text("Соединение…", 16f)
        text("Листать ⇆  •  OK выбрать", 14f)
        render()
        panel.requestFocus()
        try {
            bridge = CXRServiceBridge()
            status.text = "Нажмите OK"
        } catch (_: Throwable) {
            status.text = "Служба связи недоступна"
        }
    }
    override fun onResume() { super.onResume(); active = true }
    override fun onPause() { active = false; super.onPause() }
    private fun render() {
        phone.text = if (selected == 0) "▶ ChatGPT на телефоне" else "ChatGPT на телефоне"
        web.text = if (selected == 1) "▶ ChatGPT в браузере" else "ChatGPT в браузере"
        ping.text = if (selected == 2) "▶ Проверить команду" else "Проверить команду"
        ping.setTextColor(if (selected == 2) 0xff00ff50.toInt() else 0xff298642.toInt())
        phone.setTextColor(if (selected == 0) 0xff00ff50.toInt() else 0xff298642.toInt())
        web.setTextColor(if (selected == 1) 0xff00ff50.toInt() else 0xff298642.toInt())
    }
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code in listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_BUTTON_A)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (code in listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)) {
                    selected = (selected + if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_UP) 2 else 1) % 3; render()
                } else activate()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }
    private fun activate() {
        if (!active || SystemClock.elapsedRealtime() - lastAction < 750) return
        lastAction = SystemClock.elapsedRealtime()
        render()
        if (selected != 1) {
            try {
                val link = bridge ?: throw IllegalStateException()
                val rc = link.sendMessage(if (selected == 0) "rokid_native_open_chatgpt" else "rokid_hub_ping", Caps().apply { write("open") })
                status.text = if (rc == 0) "Команда отправлена. Проверьте телефон." else "Нет связи с телефоном (" + rc + ")"
            } catch (_: Throwable) { status.text = "Команда не отправлена" }
        } else {
            // Actual browser, not a spoofed account form or embedded credential collector.
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://chatgpt.com/")).addCategory(Intent.CATEGORY_BROWSABLE))
            } catch (_: ActivityNotFoundException) {
                status.text = "Браузер на очках отсутствует"
            } catch (_: Exception) {
                status.text = "Не удалось открыть браузер"
            }
        }
    }
}
