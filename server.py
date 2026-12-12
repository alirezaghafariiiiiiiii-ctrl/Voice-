import asyncio, hmac, inspect, json, os, tempfile, threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse, parse_qs

BASE = Path(__file__).resolve().parent
os.chdir(BASE)
if (BASE / ".env").exists():
    for line in (BASE / ".env").read_text(encoding="utf-8").splitlines():
        if "=" in line and not line.lstrip().startswith("#"):
            k, v = line.split("=", 1)
            os.environ.setdefault(k.strip(), v.strip().strip("\"'"))

from engine import PatrickEngine
import knowledge, openrouter, tools

TOKEN = os.environ.get("APP_SECRET_TOKEN", "")
if len(TOKEN) < 16:
    raise SystemExit("APP_SECRET_TOKEN (حداقل ۱۶ کاراکتر) را در .env بگذارید")
USER = os.environ.get("APP_USER_ID", "app")
engine, lock = PatrickEngine(), threading.Lock()

def run(x):
    return asyncio.run(x) if inspect.iscoroutine(x) else x

def media(prompt, raw, kind):
    r = run(openrouter.ask_openrouter_media(prompt, raw, kind, "تو پاتریک هستی؛ فارسی جواب بده."))
    return r[0] if isinstance(r, tuple) else r

class H(BaseHTTPRequestHandler):
    timeout = 120

    def send(self, code, body, ctype="application/json; charset=utf-8"):
        if not isinstance(body, bytes):
            body = json.dumps(body, ensure_ascii=False, default=str).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def authed(self):
        ok = hmac.compare_digest(self.headers.get("X-Token", "").encode(), TOKEN.encode())
        if not ok:
            self.send(401, {"error": "توکن نادرست است"})
        return ok

    def do_GET(self):
        if self.path == "/health":
            return self.send(200, {"ok": True})
        if not self.authed():
            return
        if self.path != "/stats":
            return self.send(404, {})
        todos = BASE / "todos.json"
        self.send(200, {"memory": knowledge.get_stats(),
                        "todos": json.loads(todos.read_text("utf-8")) if todos.exists() else []})

    def do_POST(self):
        if not self.authed():
            return
        url = urlparse(self.path)
        try:
            size = int(self.headers.get("Content-Length", 0))
            if not 0 < size <= 15_000_000:
                return self.send(413, {"error": "حجم نامعتبر"})
            raw = self.rfile.read(size)
            if url.path == "/media":
                q = parse_qs(url.query)
                kind = q.get("kind", ["image"])[0]
                if kind == "voice":
                    heard = media("فقط متن دقیق گفته‌شده را بنویس.", raw, kind)
                    with lock:
                        ans, tag = engine.reply(USER, heard)
                    return self.send(200, {"transcript": heard, "reply": ans})
                return self.send(200, {"reply": media(q.get("prompt", ["این تصویر را توضیح بده"])[0], raw, kind)})
            text = json.loads(raw)["text"]
            if url.path == "/chat":
                with lock:
                    ans, tag = engine.reply(USER, text)
                self.send(200, {"reply": ans, "tag": tag})
            elif url.path == "/chat/stream":
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream; charset=utf-8")
                self.send_header("Cache-Control", "no-cache")
                self.end_headers()
                with lock:
                    for part, final, tag in engine.reply_stream(USER, text):
                        d = json.dumps({"text": part, "final": final}, ensure_ascii=False)
                        self.wfile.write(f"data: {d}\n\n".encode())
                        self.wfile.flush()
            elif url.path == "/tts":
                with tempfile.TemporaryDirectory() as tmp:
                    out = os.path.join(tmp, "a.mp3")
                    run(tools.text_to_voice(text, out))
                    self.send(200, Path(out).read_bytes(), "audio/mpeg")
            else:
                self.send(404, {})
        except Exception as e:
            print("error:", repr(e))
            try:
                self.send(500, {"error": "خطای سرور؛ لاگ ترموکس را ببینید"})
            except OSError:
                pass

ThreadingHTTPServer((os.environ.get("APP_HOST", "127.0.0.1"), 8080), H).serve_forever()
