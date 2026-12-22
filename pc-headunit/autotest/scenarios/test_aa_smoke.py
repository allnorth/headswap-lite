"""Hardware-only AA smoke test. Requires the AA head unit server on the phone."""
import time


def test_aa_video_continues_after_handshake(stand):
    # Stand.start() waits for the handshake and rejects known bridge placeholders.
    seq, first = stand._latest()
    assert first.shape[:2] == stand.video_size[::-1]
    assert first.max() > first.min(), "Uniform video frame"
    end = time.monotonic() + 10
    while time.monotonic() < end:
        stand._alive()
        if stand._latest(after=seq) is not None:
            return
        time.sleep(0.1)
    raise AssertionError("No further decoded frame within 10 seconds")
