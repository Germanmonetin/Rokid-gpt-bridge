package py.german.rokid.glasses;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private TextView display;
    private int clicks;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);
        panel.setBackgroundColor(Color.BLACK);
        panel.setPadding(16, 12, 16, 12);
        TextView title = new TextView(this);
        title.setText("ROKID NATIVE");
        title.setTextSize(18);
        title.setGravity(Gravity.CENTER);
        title.setTextColor(0xff45cb62);
        panel.addView(title);
        display = new TextView(this);
        display.setText("RV101 • 0.1.0\nПриложение запущено\nOK — тест микрофона");
        display.setGravity(Gravity.CENTER);
        display.setTextSize(22);
        display.setTextColor(0xff00ff50);
        panel.addView(display);
        panel.setFocusableInTouchMode(true);
        panel.setOnClickListener(v -> onInput());
        setContentView(panel);
        panel.requestFocus();
    }
    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER ||
            code == KeyEvent.KEYCODE_SPACE || code == KeyEvent.KEYCODE_BUTTON_A) {
            if (e.getRepeatCount() == 0) onInput();
            return true;
        }
        return super.onKeyDown(code, e);
    }
    private void onInput() {
        clicks++;
        if (running.get()) { cancelled.set(true); return; }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 100);
        } else testMic();
    }
    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request == 100 && grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED && hasWindowFocus()) testMic();
        else if (request == 100) display.setText("Нажмите OK для теста после разрешения микрофона.");
    }
    private void testMic() {
        if (!running.compareAndSet(false, true)) return;
        cancelled.set(false);
        display.setText("Говорите 5 секунд\nOK — остановить");
        new Thread(() -> {
            AudioRecord record = null;
            int peak = 0, samples = 0;
            try {
                int min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                if (min <= 0) throw new IllegalStateException();
                record = new AudioRecord(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 6400));
                if (record.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException();
                record.startRecording();
                short[] buffer = new short[320];
                long until = android.os.SystemClock.elapsedRealtime() + 5000;
                while (!cancelled.get() && android.os.SystemClock.elapsedRealtime() < until) {
                    int n = record.read(buffer, 0, buffer.length, AudioRecord.READ_NON_BLOCKING);
                    if (n < 0) throw new IllegalStateException();
                    if (n == 0) { Thread.sleep(20); continue; }
                    samples += n;
                    for (int i=0; i<n; i++) peak = Math.max(peak, Math.abs((int) buffer[i]));
                }
                final String result = samples > 0 ? "Микрофон: сигнал получен\nУровень: " + (peak * 100 / 32768) + "%\nOK — повторить" : "Микрофон: данных нет\nOK — повторить";
                main.post(() -> { if (!isDestroyed()) display.setText(result); });
            } catch (Exception ex) {
                main.post(() -> { if (!isDestroyed()) display.setText("Микрофон недоступен\nOK — повторить"); });
            } finally {
                if (record != null) { try { record.stop(); } catch(Exception ignored){} record.release(); }
                running.set(false);
            }
        }, "mic-test").start();
    }
    @Override protected void onPause() { cancelled.set(true); super.onPause(); }
}
