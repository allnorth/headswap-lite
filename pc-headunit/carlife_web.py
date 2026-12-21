"""Loopback HTTP viewer for the CarLife emulator."""
from http.server import BaseHTTPRequestHandler, HTTPServer
from io import BytesIO
import json
import math
from pathlib import Path
import threading
import time

from carlife_view import TOUCH_DOWN, TOUCH_MOVE, TOUCH_UP, ViewPipeline

ASSETS = Path(__file__).with_name("web")


class BrowserViewer:
    def __init__(self, pipe, image, touch, buttons):
        self.pipe, self.image, self.touch, self.buttons = pipe, image, touch, buttons
        self.jpeg = b""
        self.seq = 0
        self.gesture = None

    def frame(self, after):
        # Size changes and decoder replacement happen on the emulator thread.
        with self.pipe.lock:
            frame = self.pipe.latest.get(after)
            if frame is None or frame[2] != self.pipe.disp:
                return None
        seq, rgb, size = frame
        if seq != self.seq:
            buf = BytesIO()
            self.image.frombytes("RGB", size, rgb).save(buf, "JPEG", quality=78)
            self.jpeg, self.seq = buf.getvalue(), seq
        return seq, self.jpeg

    def release(self):
        if self.gesture is not None:
            _, x, y = self.gesture
            self.gesture = None
            self.touch(TOUCH_UP, x, y)

    def expire(self):
        if self.gesture is not None and time.monotonic() - self.last_touch > 4:
            self.release()

    def control(self, event):
        if not isinstance(event, dict):
            return False
        key = event.get("key")
        if type(key) is int and 0 <= key < len(self.buttons):
            self.buttons[key][1]()
            return True
        action, x, y, pointer = (event.get(k) for k in ("action", "x", "y", "pointer"))
        if (type(action) is not int or action not in (TOUCH_DOWN, TOUCH_MOVE, TOUCH_UP)
                or not isinstance(pointer, str) or not 1 <= len(pointer) <= 64
                or any(type(n) not in (int, float) or not 0 <= n <= 1 or not math.isfinite(n) for n in (x, y))):
            return False
        w, h = self.pipe.video
        if not w or not h or not self.seq:
            return False
        if action == TOUCH_DOWN:
            self.release()
        elif self.gesture is None or self.gesture[0] != pointer:
            return False
        px, py = min(w - 1, int(x * w)), min(h - 1, int(y * h))
        self.gesture = None if action == TOUCH_UP else (pointer, px, py)
        self.last_touch = time.monotonic()
        self.touch(action, px, py)
        return True


class BrowserHandler(BaseHTTPRequestHandler):
    def setup(self):
        self.request.settimeout(2)
        super().setup()

    def log_message(self, fmt, *args):
        pass

    def reply(self, status, data=b"", content_type="text/plain", **headers):
        try:
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.send_header("Content-Security-Policy",
                             "default-src 'self'; img-src 'self' blob:; frame-ancestors 'none'; form-action 'none'")
            for key, value in headers.items():
                self.send_header(key, str(value))
            self.end_headers()
            self.wfile.write(data)
        except OSError:
            pass

    def local_host(self):
        port = self.server.server_port
        return self.headers.get("Host") in (f"127.0.0.1:{port}", f"localhost:{port}")

    def do_GET(self):
        if not self.local_host():
            self.reply(403)
            return
        path, _, query = self.path.partition("?")
        viewer = self.server.viewer
        if path == "/":
            self.reply(200, (ASSETS / "index.html").read_bytes(), "text/html; charset=utf-8")
        elif path in ("/viewer.js", "/viewer.css"):
            content_type = "text/javascript" if path.endswith(".js") else "text/css"
            self.reply(200, (ASSETS / path[1:]).read_bytes(), content_type)
        elif path == "/buttons":
            self.reply(200, json.dumps([label for label, _ in viewer.buttons]).encode(), "application/json")
        elif path == "/frame":
            after = query
            frame = viewer.frame(int(after) if after.isascii() and after.isdecimal() and len(after) < 16 else 0)
            if frame is None:
                self.reply(204)
            else:
                seq, jpeg = frame
                self.reply(200, jpeg, "image/jpeg", **{"X-Frame-Sequence": seq})
        else:
            self.reply(404)

    def do_POST(self):
        if self.path != "/control":
            self.reply(404)
            return
        if not self.local_host() or self.headers.get("Origin") != f"http://{self.headers.get('Host')}":
            self.reply(403)
            return
        size = self.headers.get("Content-Length", "")
        if (self.headers.get_content_type() != "application/json"
                or not size.isascii() or not size.isdecimal() or len(size) > 3
                or not 0 < int(size) <= 512):
            self.reply(400)
            return
        try:
            event = json.loads(self.rfile.read(int(size)))
        except (ValueError, OSError):
            self.reply(400)
            return
        self.reply(204 if self.server.viewer.control(event) else 400)


def run_browser(hu, port, buttons):
    import signal
    from PIL import Image
    from carlife_view import find_ffmpeg

    ffmpeg = find_ffmpeg()
    if not ffmpeg:
        raise RuntimeError("Browser viewer requires ffmpeg in PATH")
    pipe = ViewPipeline(ffmpeg, None, (1347, 848), hu.log, ("-threads", "1"))
    failure = []

    def work():
        try:
            hu.run()
        except Exception as exc:
            failure.append(exc)
            hu.finish(str(exc))

    with HTTPServer(("127.0.0.1", port), BrowserHandler) as server:
        server.timeout = 0.25
        server.viewer = BrowserViewer(pipe, Image, hu.send_touch_event, buttons)
        hu.video_sink, hu.size_sink = pipe.on_video, pipe.set_video_size
        signal.signal(signal.SIGINT, lambda *_: hu.finish("Ctrl+C"))
        signal.signal(signal.SIGTERM, lambda *_: hu.finish("terminated"))
        worker = threading.Thread(target=work, name="hu-session")
        print(f"CarLife HU browser: http://127.0.0.1:{server.server_port}/", flush=True)
        worker.start()
        try:
            while worker.is_alive() and not hu.stop.is_set():
                server.handle_request()
                server.viewer.expire()
        finally:
            server.viewer.release()
            hu.finish("browser server stopped")
            worker.join()
            pipe.close()
    if failure:
        raise RuntimeError(f"CarLife session failed: {failure[0]}") from failure[0]
    return 0
