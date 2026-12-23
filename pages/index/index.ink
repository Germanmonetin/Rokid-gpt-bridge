<script def>
{
  "navigationBarTitleText": "GPT Bridge"
}
</script>

<script setup>
let recognizer = null;
let listenTimer = null;
let networkRun = 0;
let networkTimer = null;

export default {
  data: {
    voiceButton: 'Микрофон: начать',
    voiceStatus: 'Не проверен',
    transcript: '',
    speechStatus: 'Не проверен',
    networkStatus: 'Не проверено',
    networkBusy: false
  },
  stopVoice() {
    if (listenTimer !== null) { clearTimeout(listenTimer); listenTimer = null; }
    const active = recognizer;
    recognizer = null;
    if (active) { try { active.abort(); } catch (e) {} }
    this.setData({ voiceButton: 'Микрофон: начать' });
  },
  onHide() {
    this.stopVoice();
    networkRun++;
    if (networkTimer !== null) { clearTimeout(networkTimer); networkTimer = null; }
    this.setData({ networkBusy: false });
  },
  onUnload() {
    this.onHide();
  },
  testVoice() {
    if (recognizer) {
      this.stopVoice();
      this.setData({ voiceStatus: 'Остановлен' });
      return;
    }
    if (typeof SpeechRecognition !== 'function') {
      this.setData({ voiceStatus: 'ASR недоступен' });
      return;
    }
    this.setData({ transcript: '', voiceStatus: 'Скажите: Привет, Герман', voiceButton: 'Микрофон: стоп' });
    try {
      const active = new SpeechRecognition();
      recognizer = active;
      active.lang = 'ru-RU';
      active.continuous = false;
      active.interimResults = false;
      active.onresult = (event) => {
        if (recognizer !== active) return;
        const result = event.results[event.resultIndex || 0];
        const best = result && result[0];
        if (best) this.setData({ transcript: best.transcript, voiceStatus: 'Речь распознана' });
      };
      active.onerror = (event) => {
        if (recognizer !== active) return;
        this.stopVoice();
        this.setData({ voiceStatus: 'ASR: ' + (event.error || 'Ошибка') });
      };
      active.onend = () => {
        if (recognizer !== active) return;
        this.stopVoice();
        if (!this.data.transcript) this.setData({ voiceStatus: 'Нет результата' });
      };
      active.start();
      listenTimer = setTimeout(() => {
        if (recognizer === active) {
          this.stopVoice();
          this.setData({ voiceStatus: 'Время ожидания истекло' });
        }
      }, 15000);
    } catch (e) {
      this.stopVoice();
      this.setData({ voiceStatus: 'ASR: ' + String(e.message || e).slice(0, 70) });
    }
  },
  testSpeech() {
    if (recognizer) this.stopVoice();
    try {
      if (typeof SpeechSynthesisUtterance !== 'function' || typeof speechSynthesis === 'undefined') {
        this.setData({ speechStatus: 'TTS недоступен' });
        return;
      }
      const utterance = new SpeechSynthesisUtterance('Привет, Герман. Проверка звука.');
      utterance.lang = 'ru-RU';
      speechSynthesis.speak(utterance);
      this.setData({ speechStatus: 'Команда озвучки отправлена' });
    } catch (e) {
      this.setData({ speechStatus: 'TTS: ' + String(e.message || e).slice(0, 70) });
    }
  },
  async testNetwork() {
    if (this.data.networkBusy) return;
    const run = ++networkRun;
    this.setData({ networkBusy: true, networkStatus: 'Проверка HTTPS...' });
    try {
      const response = await Promise.race([
        fetch('https://api.openai.com/v1/models', { method: 'GET', credentials: 'omit' }),
        new Promise((resolve, reject) => {
          networkTimer = setTimeout(() => reject(new Error('Тайм-аут')), 12000);
        })
      ]);
      if (run !== networkRun) return;
      const status = response.status;
      this.setData({ networkStatus: status === 401 ? 'HTTP 401: доступна, вход не выполнен' : 'Ответ HTTP ' + status });
    } catch (e) {
      if (run === networkRun) this.setData({ networkStatus: 'HTTPS: ' + String(e.message || e).slice(0, 70) });
    } finally {
      if (run === networkRun) {
        if (networkTimer !== null) { clearTimeout(networkTimer); networkTimer = null; }
        this.setData({ networkBusy: false });
      }
    }
  }
};
</script>

<page>
  <view class="panel">
    <text class="title">GPT Bridge</text>
    <text class="subtitle">RV101 / Диагностика</text>
    <button bindtap="testVoice">{{voiceButton}}</button>
    <text class="status">{{voiceStatus}} {{transcript}}</text>
    <button bindtap="testSpeech">Проверить звук</button>
    <text class="status">{{speechStatus}}</text>
    <button bindtap="testNetwork">Проверить HTTPS</button>
    <text class="status">{{networkStatus}}</text>
    <text class="note">Аккаунт ChatGPT не подключён</text>
  </view>
</page>

<style>
.panel {
  width: 100%;
  padding: 12px;
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  color: #40FF5E;
}
.title { font-size: 28px; font-weight: bold; line-height: 32px; }
.subtitle { font-size: 17px; line-height: 23px; margin-bottom: 10px; }
button {
  color: #40FF5E;
  border: 1px solid #40FF5E;
  border-radius: 6px;
  font-size: 19px;
  line-height: 28px;
  padding: 4px;
  text-align: center;
}
button:focus { border: 3px solid #40FF5E; }
.status { font-size: 16px; line-height: 20px; margin-bottom: 8px; }
.note { font-size: 15px; line-height: 20px; margin-top: 5px; }
</style>
