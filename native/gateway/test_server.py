import base64
import io
import json
import tempfile
import unittest
import wave
from pathlib import Path
from unittest.mock import patch
import server

def wav(seconds=1, rate=16000):
    b=io.BytesIO()
    with wave.open(b,"wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(rate); w.writeframes(b"\x00\x00"*int(seconds*rate))
    return b.getvalue()

class Tests(unittest.TestCase):
    def test_audio(self):
        raw=wav()
        self.assertEqual(server.decode_audio(base64.b64encode(raw).decode()), raw)
    def test_reject_invalid_audio(self):
        for raw in [b"garbage", wav(21), wav(rate=8000), wav(.01)]:
            with self.assertRaises(server.Problem):
                server.decode_audio(base64.b64encode(raw).decode())
    def test_history(self):
        self.assertEqual(server.clean_history([]),[])
        with self.assertRaises(server.Problem):
            server.clean_history([{"role":"system","content":"x"}])
        with self.assertRaises(server.Problem):
            server.clean_history([{"role":"user","content":"x"}])
    @patch("server.upstream")
    def test_voice_chain(self, upstream):
        upstream.side_effect=[{"text":"Привет"},{"output":[{"type":"message","content":[{"type":"output_text","text":"Привет!"}]}]}]
        r=server.ask({"history":[],"audio":base64.b64encode(wav()).decode()},"test-only")
        self.assertEqual(r,{"question":"Привет","answer":"Привет!"})
        payload=json.loads(upstream.call_args.args[2])
        self.assertFalse(payload["store"])
        self.assertEqual(payload["input"][-1]["content"],"Привет")
    def test_ready_without_secrets(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(server,"SECRET_DIR",Path(folder)):
            self.assertFalse(server.is_ready())
            (Path(folder)/"pairing-token").write_text("a"*40)
            (Path(folder)/"openai-key").write_text("fake")
            self.assertTrue(server.is_ready())
if __name__=="__main__":
    unittest.main()
