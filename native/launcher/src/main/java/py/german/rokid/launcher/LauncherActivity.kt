package py.german.rokid.launcher

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.rokid.cxr.CXRServiceBridge
import com.rokid.cxr.Caps
import org.json.JSONObject

/** Native HUD. Commands are explicit user selections; no browser or background capture. */
class LauncherActivity : Activity() {
    data class Item(val name: String, val command: String)
    private val handler = Handler(Looper.getMainLooper())
    private var bridge: CXRServiceBridge? = null
    private lateinit var root: LinearLayout
    private val green = 0xff00ff50.toInt()
    private val dim = 0xff169c38.toInt()
    private var title = "ROKID HUB"
    private var body = ""
    private var status = ""
    private var thumb: Bitmap? = null
    private var items = listOf<Item>()
    private var selected = 0
    private var screen = "home"
    private var active = false
    private var lastAction = 0L
    private var awaiting = false
    private var requestGeneration = 0
    private val homeItems = listOf(
        Item("Мои чаты", "hub_chats"),
        Item("Голосовой ассистент", "hub_voice"),
        Item("Камера", "hub_camera"),
        Item("Моя галерея", "hub_gallery"),
        Item("Аудиоплеер", "hub_player"),
        Item("ChatGPT на телефоне", "rokid_native_open_chatgpt")
    )

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(12, 8, 12, 8)
            setBackgroundColor(Color.BLACK)
            isFocusableInTouchMode = true
        }
        setContentView(root)
        home()
        root.requestFocus()
        try {
            bridge = CXRServiceBridge().also { b ->
                b.subscribe("hub_screen_v1", CXRServiceBridge.MsgCallback { _, caps, bytes ->
                    val json = try {
                        if (caps != null && caps.size() > 0) caps.at(0).getString()
                        else if (bytes != null && bytes.isNotEmpty()) String(bytes, Charsets.UTF_8) else null
                    } catch (_: Exception) { null }
                    if (json != null && json.length <= 6000) handler.post { if (!isDestroyed) receive(json) }
                })
            }
        } catch (_: Throwable) { status = "Нет службы связи"; render() }
    }
    override fun onResume() { super.onResume(); active = true }
    override fun onPause() { active = false; super.onPause() }
    override fun onDestroy() { handler.removeCallbacksAndMessages(null); thumb?.recycle(); super.onDestroy() }

    private fun home() {
        requestGeneration++; awaiting = false; screen = "home"
        title = "ROKID HUB"; body = ""; status = ""
        root.removeAllViews(); thumb?.recycle(); thumb = null
        items = homeItems; selected = 0; render()
    }
    private fun receive(raw: String) {
        try {
            val data = JSONObject(raw)
            val newItems = ArrayList<Item>()
            val list = data.optJSONArray("items")
            if (list != null) for (i in 0 until minOf(list.length(), 12)) {
                val obj = list.getJSONObject(i)
                val cmd = obj.optString("cmd")
                if (cmd.matches(Regex("[a-zA-Z0-9_]{1,48}"))) newItems.add(Item(obj.optString("name").take(42), cmd))
            }
            val previous = items.getOrNull(selected)?.command
            screen = data.optString("screen", "page").take(30)
            title = data.optString("title").take(36)
            body = data.optString("body").take(300)
            status = data.optString("status").take(80)
            root.removeAllViews(); thumb?.recycle(); thumb = decodeThumb(data.optString("thumb"))
            items = newItems + Item("Главное меню", "local_home")
            selected = items.indexOfFirst { it.command == previous }.takeIf { it >= 0 } ?: 0
            requestGeneration++; awaiting = false; render()
        } catch (_: Exception) { status = "Ответ не прочитан"; render() }
    }
    private fun decodeThumb(value: String): Bitmap? {
        if (value.isBlank() || value.length > 1000) return null
        return try {
            val bits = Base64.decode(value, Base64.NO_WRAP)
            if (bits.size != 648) return null
            val px = IntArray(96*54) { i -> if ((bits[i/8].toInt() and (1 shl (7-i%8))) != 0) green else Color.BLACK }
            Bitmap.createBitmap(px, 96, 54, Bitmap.Config.ARGB_8888)
        } catch (_: Exception) { null }
    }
    private fun text(value: String, size: Float, color: Int = green): TextView = TextView(this).apply {
        text = value; textSize = size; setTextColor(color); gravity = Gravity.CENTER
        setPadding(3, 3, 3, 3); maxLines = 6
        root.addView(this, LinearLayout.LayoutParams(-1, -2))
    }
    private fun render() {
        root.removeAllViews()
        text(title, 20f)
        if (body.isNotBlank()) text(body, if (screen == "answer") 17f else 16f)
        thumb?.let { bmp ->
            root.addView(ImageView(this).apply { setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_CENTER },
                LinearLayout.LayoutParams(-1, (68 * resources.displayMetrics.density).toInt()))
        }
        val visible = if (body.length > 75 || thumb != null) 2 else 3
        val start = (selected - visible / 2).coerceIn(0, (items.size-visible).coerceAtLeast(0))
        for (i in start until minOf(start + visible, items.size)) {
            val item = items[i]
            text((if(i == selected) "▶ " else "   ") + item.name, 20f, if(i == selected) green else dim).apply {
                maxLines = 1; setOnClickListener { selected = i; activate() }
            }
        }
        val instruction = if (status.isNotBlank()) status else "⇆  OK   " + (selected + 1) + "/" + items.size
        text(instruction, 13f, dim).maxLines = 2
    }
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_DOWN && screen != "home") { home(); return true }
        val nav = code in listOf(KeyEvent.KEYCODE_DPAD_UP,KeyEvent.KEYCODE_DPAD_DOWN,KeyEvent.KEYCODE_DPAD_LEFT,KeyEvent.KEYCODE_DPAD_RIGHT)
        val ok = code in listOf(KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_SPACE,KeyEvent.KEYCODE_BUTTON_A)
        if (nav || ok) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && items.isNotEmpty()) {
                if (nav) {
                    selected = (selected + if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_LEFT) items.size-1 else 1) % items.size
                    render()
                } else activate()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }
    private fun activate() {
        if (!active || items.isEmpty() || SystemClock.elapsedRealtime() - lastAction < 500) return
        val item = items[selected]
        if (item.command == "local_home") { home(); return }
        if (awaiting && item.command !in listOf("hub_voice_send","hub_voice_cancel")) return
        lastAction = SystemClock.elapsedRealtime()
        try {
            val b = bridge ?: throw IllegalStateException()
            val result = b.sendMessage(item.command, Caps().apply { write("open") })
            if (result == 0) {
                status = "Ожидание телефона…"; awaiting = true
                val g = ++requestGeneration
                handler.postDelayed({ if (g == requestGeneration && awaiting) { awaiting = false; status="Нет ответа. Повторите OK"; render() } }, 6500L)
            } else { status = "Нет связи (" + result + ")"; awaiting = false }
        } catch (_: Throwable) { status = "Связь недоступна"; awaiting = false }
        render()
    }
}
