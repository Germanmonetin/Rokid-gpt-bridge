"""Single-owner, authenticated Rokid voice gateway. No recordings or chat logs on disk."""
import base64
import binascii
import hmac
import io
import json
import os
import re
import secrets
import threading
import time
import urllib.error
import urllib.request
import wave
from collections import deque
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

MAX_BODY = 1_250_000
MAX_AUDIO = 640_044  # 20 seconds of 16 kHz mono PCM plus WAV header
MAX_TEXT = 4_000
MAX_HISTORY = 10
SECRET_DIR = Path(os.environ.get("ROKID_SECRET_DIR", "/run/rokid-secrets"))
MODEL = os.environ.get("OPENAI_MODEL", "gpt-6.1-terra")
TRANSCRIBE_MODEL = os.environ.get("OPENAI_TRANSCRIBE_MODEL", "gpt-transcribe")
API = "https://api.openai.com/v1"
RATE = deque()
RATE_LOCK = threading.Lock()
ACTIVE = threading.BoundedSemaphore(1)

class Problem(Exception):
    def __init__(self, status, code):
        self.status, self.code = status, code

def read_secret(name):
    try:
        value = (SECRET_DIR / name).read_text(encoding="utf-8").strip()
        return value if len(value) <= 512 else ""
    except OSError:
        return ""

def is_ready():
    return bool(read_secret("openai-key") and len(read_secret("pairing-token")) >= 32)

def clean_history(value):
    if not isinstance(value, list) or len(value) > MAX_HISTORY:
        raise Problem(400, "invalid_history")
    out = []
    for i, item in enumerate(value):
        if not isinstance(item, dict) or item.get("role") != ("user" if i % 2 == 0 else "assistant"):
            raise Problem(400, "invalid_history")
        text = item.get("content")
        if not isinstance(text, str) or not text.strip() or len(text) > MAX_TEXT:
            raise Problem(400, "invalid_history")
        out.append({"role": item["role"], "content": text})
    if len(out) % 2:
        raise Problem(400, "invalid_history")
    return out

def decode_audio(value):
    if not isinstance(value, str) or len(value) > 860_000:
        raise Problem(400, "invalid_audio")
    try:
        data = base64.b64decode(value, validate=True)
        if not 44 < len(data) <= MAX_AUDIO:
            raise ValueError()
        with wave.open(io.BytesIO(data), "rb") as reader:
            n = reader.getnframes()
            if reader.getnchannels() != 1 or reader.getsampwidth() != 2 or reader.getframerate() != 16000 or n < 1600 or n > 320000 or reader.getcomptype() != "NONE":
                raise ValueError()
            pcm = reader.readframes(n)
            if len(pcm) != n * 2:
                raise ValueError()
        # Repack only validated samples. Never forward arbitrary trailing bytes.
        result = io.BytesIO()
        with wave.open(result, "wb") as writer:
            writer.setnchannels(1); writer.setsampwidth(2); writer.setframerate(16000); writer.writeframes(pcm)
        return result.getvalue()
    except (binascii.Error, ValueError, wave.Error, EOFError):
        raise Problem(400, "invalid_audio") from None

def upstream(path, key, body, content_type):
    request = urllib.request.Request(API + path, data=body, method="POST",
        headers={"Authorization": "Bearer " + key, "Content-Type": content_type})
    try:
        with urllib.request.urlopen(request, timeout=65) as response:
            return json.loads(response.read(2_000_000))
    except urllib.error.HTTPError as exc:
        # Only status classification: never log keys, user text or upstream response body.
        if exc.code in (401, 403):
            raise Problem(502, "openai_auth") from None
        if exc.code == 429:
            raise Problem(429, "openai_limit") from None
        raise Problem(502, "openai_error") from None
    except (OSError, ValueError):
        raise Problem(502, "openai_connection") from None

def transcribe(key, wav):
    boundary = "rokid-" + secrets.token_hex(16)
    chunks = []
    for name, value in (("model", TRANSCRIBE_MODEL),):
        chunks.extend([f"--{boundary}\r\nContent-Disposition: form-data; name=\"{name}\"\r\n\r\n".encode(), value.encode(), b"\r\n"])
    chunks.extend([f"--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"question.wav\"\r\nContent-Type: audio/wav\r\n\r\n".encode(), wav, f"\r\n--{boundary}--\r\n".encode()])
    result = upstream("/audio/transcriptions", key, b"".join(chunks), "multipart/form-data; boundary=" + boundary)
    text = result.get("text")
    if not isinstance(text, str) or not text.strip():
        raise Problem(422, "no_speech")
    return text.strip()[:MAX_TEXT]

def respond(key, history, question):
    payload = {"model": MODEL, "store": False, "max_output_tokens": 700,
               "instructions": "Ты голосовой помощник пользователя умных очков. Отвечай на языке пользователя (по умолчанию русском). Начинай с главного, обычно 1–4 коротких предложения. Не утверждай, что видишь камеру, управляешь телефоном или имеешь доступ к его ChatGPT или истории других чатов. При необходимости можно дать более развернутый ответ. Обычный текст, без Markdown-таблиц.",
               "input": history + [{"role":"user", "content":question}]}
    data = upstream("/responses", key, json.dumps(payload, ensure_ascii=False).encode(), "application/json")
    pieces = []
    for item in data.get("output", []):
        if item.get("type") != "message":
            continue
        for part in item.get("content", []):
            value = part.get("text") if part.get("type") == "output_text" else part.get("refusal") if part.get("type") == "refusal" else None
            if isinstance(value, str) and value.strip():
                pieces.append(value.strip())
    answer = "\n".join(pieces).strip()
    if not answer:
        raise Problem(502, "no_answer")
    return answer[:MAX_TEXT]

def ask(payload, key):
    history = clean_history(payload.get("history", []))
    if "text" in payload and "audio" not in payload:
        question = payload["text"]
        if not isinstance(question, str) or not question.strip() or len(question) > MAX_TEXT:
            raise Problem(400, "invalid_text")
        question = question.strip()
    elif "audio" in payload and "text" not in payload:
        question = transcribe(key, decode_audio(payload["audio"]))
    else:
        raise Problem(400, "invalid_request")
    return {"question": question, "answer": respond(key, history, question)}

class Handler(BaseHTTPRequestHandler):
    server_version = "RokidGateway/0.2"
    def log_message(self, fmt, *args):
        # No request contents, identifiers or tokens stored.
        pass
    def setup(self):
        super().setup()
        self.connection.settimeout(15)
    def send_json(self, status, payload):
        raw = json.dumps(payload, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.end_headers()
        try:
            self.wfile.write(raw)
        except OSError:
            pass
    def authorized(self):
        token = read_secret("pairing-token")
        provided = self.headers.get("Authorization", "")
        return len(token) >= 32 and hmac.compare_digest(provided.encode(), ("Bearer " + token).encode())
    def do_GET(self):
        if self.path == "/health":
            self.send_json(200, {"service":"rokid-native", "version":"0.2.0"})
        elif self.path == "/v1/status":
            if not self.authorized():
                return self.send_json(401, {"error":"unauthorized"})
            self.send_json(200, {"ready":is_ready(), "model":MODEL})
        else:
            self.send_json(404, {"error":"not_found"})
    def do_POST(self):
        if self.path != "/v1/ask":
            return self.send_json(404, {"error":"not_found"})
        if not self.authorized():
            return self.send_json(401, {"error":"unauthorized"})
        key = read_secret("openai-key")
        if not key:
            return self.send_json(503, {"error":"not_configured"})
        if not ACTIVE.acquire(blocking=False):
            return self.send_json(429, {"error":"busy"})
        try:
            if self.headers.get("Transfer-Encoding") or self.headers.get_content_type() != "application/json":
                raise Problem(400, "invalid_request")
            try:
                n = int(self.headers.get("Content-Length", "0"))
            except ValueError:
                raise Problem(400, "invalid_request") from None
            if not 0 < n <= MAX_BODY:
                raise Problem(413, "too_large")
            with RATE_LOCK:
                now = time.monotonic()
                while RATE and now - RATE[0] >= 60:
                    RATE.popleft()
                if len(RATE) >= 6:
                    raise Problem(429, "rate_limit")
                RATE.append(now)
            try:
                payload = json.loads(self.rfile.read(n))
            except (OSError, ValueError):
                raise Problem(400, "invalid_request") from None
            if not isinstance(payload, dict):
                raise Problem(400, "invalid_request")
            self.send_json(200, ask(payload, key))
        except Problem as exc:
            self.send_json(exc.status, {"error":exc.code})
        except Exception:
            self.send_json(500, {"error":"internal_error"})
        finally:
            ACTIVE.release()

if __name__ == "__main__":
    server = ThreadingHTTPServer(("0.0.0.0", 8080), Handler)
    server.serve_forever()
