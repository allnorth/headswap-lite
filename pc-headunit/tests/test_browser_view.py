"""Loopback HTTP and real H.264 decoding without a physical phone."""
from http.client import HTTPConnection
from http.server import HTTPServer
from io import BytesIO
import json
from pathlib import Path
import subprocess
import sys
import threading
import time

from PIL import Image

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from carlife_view import ViewPipeline, find_ffmpeg
from carlife_web import BrowserHandler, BrowserViewer


def test_browser_frame_and_controls():
    ffmpeg = find_ffmpeg()
    assert ffmpeg, "ffmpeg is required for browser viewer checks"
    video = subprocess.check_output([
        ffmpeg, "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i",
        "color=red:s=64x32:r=15", "-frames:v", "10", "-c:v", "libx264",
        "-preset", "ultrafast", "-tune", "zerolatency", "-f", "h264", "pipe:1",
    ], timeout=10)
    pipe = ViewPipeline(ffmpeg, 0.5, (1280, 720), decoder_args=("-threads", "1"))
    gestures, keys = [], []
    pipe.set_video_size(64, 32)
    pipe.on_video(video)
    # End the source so the decoder flushes the synthetic clip.
    pipe.decoder.q.put(None)
    with HTTPServer(("127.0.0.1", 0), BrowserHandler) as server:
        server.viewer = BrowserViewer(pipe, Image, lambda *args: gestures.append(args),
                                      [("Back", lambda: keys.append("Back"))])
        thread = threading.Thread(target=server.serve_forever)
        thread.start()
        connection = HTTPConnection("127.0.0.1", server.server_port, timeout=3)
        origin = f"http://127.0.0.1:{server.server_port}"

        def request(method, path, body=None, headers=None):
            connection.request(method, path, body, headers or {})
            response = connection.getresponse()
            return response.status, response.read(), response.getheader("X-Frame-Sequence")

        def control(event, source=origin):
            return request("POST", "/control", json.dumps(event),
                           {"Origin": source, "Content-Type": "application/json"})[0]

        try:
            assert b"CarLife HU" in request("GET", "/")[1]
            assert request("GET", "/viewer.js")[0] == 200
            assert request("GET", "/frame", headers={"Host": "foreign.invalid"})[0] == 403
            assert json.loads(request("GET", "/buttons")[1]) == ["Back"]
            deadline = time.monotonic() + 5
            while time.monotonic() < deadline:
                status, jpeg, seq = request("GET", "/frame?0")
                if status == 200:
                    break
                time.sleep(0.025)
            assert status == 200
            image = Image.open(BytesIO(jpeg))
            assert image.size == (32, 16)
            r, g, b = image.getpixel((16, 8))
            assert r > 230 and max(g, b) < 30
            assert thread.is_alive()
            assert request("GET", "/frame?" + str(pipe.latest.seq))[0] == 204

            down = {"action": 0, "x": 0, "y": 0, "pointer": "tab"}
            assert control(down, "http://foreign.invalid") == 403
            assert control(dict(down, x=-0.1)) == 400
            assert control(down) == 204
            assert control(dict(down, action=2, x=0.5, y=0.5)) == 204
            assert control(dict(down, action=1, x=1, y=1, pointer="other")) == 400
            assert control(dict(down, action=1, x=1, y=1)) == 204
            assert gestures == [(0, 0, 0), (2, 32, 16), (1, 63, 31)]
            assert control({"key": 0}) == 204
            assert keys == ["Back"]
        finally:
            connection.close()
            server.shutdown()
            thread.join()
            pipe.close()
