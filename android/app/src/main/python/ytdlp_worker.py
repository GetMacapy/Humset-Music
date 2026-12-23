"""Long-running yt-dlp worker for Humset.

Reads one JSON request per line on stdin:  {"id": 1, "video": "dQw4w9WgXcQ"}
Writes one JSON reply per line on stdout:  {"id": 1, "ok": true, "url": ..., ...}

Keeping one process alive saves Python start-up, and the connection to YouTube stays
open between lookups, so a lookup costs two requests and no new connection. Lookups
never receive account cookies.
"""
import gzip
import http.client
import importlib
import io
import json
import os
import queue
import re
import shutil
import sys
import threading
import time
import traceback
import urllib.request
import zipfile
from concurrent.futures import ThreadPoolExecutor

# On the Mac this script sits in the helpers folder; on Android the app imports it as a
# module and says where the helpers folder is.
HELPERS = os.environ.get("HUMSET_HELPERS") or os.path.dirname(os.path.abspath(__file__))
ZIPAPP = os.environ.get("HUMSET_YTDLP", os.path.join(HELPERS, "yt-dlp"))
os.environ["YTDLP_NO_PLUGINS"] = "1"


def unpacked():
    """The zipapp as a plain folder. Python compiles a zip's source again at every start but
    keeps the result for a folder, which makes starting several times faster."""
    st = os.stat(ZIPAPP)
    name = "ytdlp-%d-%d-%d" % (st.st_ino, st.st_size, st.st_mtime_ns)
    home = os.path.join(HELPERS, name)
    if not os.path.isdir(home):
        tmp = "%s.%d.tmp" % (home, os.getpid())
        with zipfile.ZipFile(ZIPAPP) as z:
            z.extractall(tmp, [n for n in z.namelist() if n.startswith("yt_dlp/")])
        os.rename(tmp, home)
        for old in os.listdir(HELPERS):
            if old.startswith("ytdlp-") and old != name:
                shutil.rmtree(os.path.join(HELPERS, old), ignore_errors=True)
    return home


_package_path = None
yt_dlp = None


def load_package():
    global _package_path
    try:
        _package_path = unpacked()
        sys.dont_write_bytecode = False
    except OSError:  # If extraction fails, import directly from the archive.
        _package_path = ZIPAPP
    sys.path.insert(0, _package_path)
    importlib.invalidate_caches()
    return importlib.import_module("yt_dlp")


FORMAT = "bestaudio[ext=m4a]/bestaudio[acodec^=mp4a]/140/bestaudio"
# For listening on mobile data (an Android setting): the smallest audio there is.
LOW_FORMAT = "worstaudio[ext=m4a]/worstaudio[acodec^=mp4a]/139/worstaudio/" + FORMAT


def js_runtimes():
    rt = {}
    deno = os.path.join(HELPERS, "deno")
    if os.access(deno, os.X_OK):
        rt["deno"] = {"path": deno}
    node = os.environ.get("HUMSET_NODE")
    if node and os.access(node, os.X_OK):
        rt["node"] = {"path": node}
    return rt


OPTS = {
    "quiet": True,
    "no_warnings": True,
    "noprogress": True,
    "noplaylist": True,
    "skip_download": True,
    "format": FORMAT,
    "cachedir": os.path.join(HELPERS, "cache"),
    "socket_timeout": 10,
    "extractor_retries": 1,
    "js_runtimes": js_runtimes(),
    "logger": None,
}

_out = threading.Lock()


class Quiet:
    def debug(self, msg):
        pass

    def info(self, msg):
        pass

    def warning(self, msg):
        pass

    def error(self, msg):
        pass


# --- One connection kept open -------------------------------------------------

class Connections:
    """Open connections to YouTube, for the next lookup to use. Opening one takes three
    round trips, as long as the lookup itself."""

    IDLE = 200  # YouTube closes them after four minutes.

    def __init__(self):
        self.lock = threading.Lock()
        self.free = {}

    def take(self, host):
        with self.lock:
            held = self.free.get(host, [])
            while held:
                conn, since = held.pop()
                if time.monotonic() - since < self.IDLE:
                    return conn
                conn.close()
        return None

    def give(self, host, conn):
        with self.lock:
            self.free.setdefault(host, []).append((conn, time.monotonic()))

    def drop(self):
        with self.lock:
            for held in self.free.values():
                for conn, _ in held:
                    conn.close()
            self.free.clear()


connections = Connections()


def keep_alive():
    """Teach yt-dlp to reuse connections. Anything unusual goes to its own handler."""
    from yt_dlp.networking.common import (
        Features, RequestHandler, Response, register_preference, register_rh)
    from yt_dlp.networking.exceptions import HTTPError, TransportError, UnsupportedRequest

    @register_rh
    class HumsetRH(RequestHandler):
        _SUPPORTED_URL_SCHEMES = ("https",)
        _SUPPORTED_PROXY_SCHEMES = ()
        _SUPPORTED_FEATURES = (Features.NO_PROXY,)
        _tls = None

        def _check_extensions(self, extensions):
            super()._check_extensions(extensions)
            extensions.pop("cookiejar", None)
            extensions.pop("timeout", None)

        def _validate(self, request):
            super()._validate(request)
            host = urllib.request.urlparse(request.url).hostname or ""
            if not host.endswith(".youtube.com"):
                raise UnsupportedRequest("not a lookup")
            if request.data is not None and not isinstance(request.data, bytes):
                raise UnsupportedRequest("streamed body")

        def _exchange(self, conn, request, path, headers, timeout):
            conn.timeout = timeout
            if conn.sock:
                conn.sock.settimeout(timeout)
            conn.request(request.method, path, request.data, headers)
            resp = conn.getresponse()
            conn.sock and conn.sock.settimeout(self._calculate_timeout(request))
            return resp, resp.read()

        def _send(self, request):
            url = urllib.request.urlparse(request.url)
            path = (url.path or "/") + ("?" + url.query if url.query else "")
            headers = self._get_headers(request)
            headers["Accept-Encoding"] = "gzip"
            jar = self._get_cookiejar(request)
            plain = urllib.request.Request(request.url, headers=headers)
            jar.add_cookie_header(plain)
            headers = dict(plain.header_items())
            limit = self._calculate_timeout(request)

            resp = None
            conn = connections.take(url.netloc)
            if conn:
                try:
                    # A connection that died quietly must not cost the whole timeout.
                    resp, body = self._exchange(conn, request, path, headers, min(limit, 3))
                except (OSError, http.client.HTTPException):
                    conn.close()
            if resp is None:
                if HumsetRH._tls is None:
                    HumsetRH._tls = self._make_sslcontext()
                conn = http.client.HTTPSConnection(url.netloc, timeout=min(limit, 5), context=HumsetRH._tls)
                try:
                    conn.connect()
                    resp, body = self._exchange(conn, request, path, headers, limit)
                except (OSError, http.client.HTTPException) as e:
                    conn.close()
                    raise TransportError(cause=e) from e
            if resp.will_close:
                conn.close()
            else:
                connections.give(url.netloc, conn)

            jar.extract_cookies(resp, plain)
            if resp.status in (301, 302, 303, 307, 308):
                raise RuntimeError("redirected")  # yt-dlp's own handler follows it.
            if resp.headers.get("Content-Encoding") == "gzip":
                body = gzip.decompress(body)
                del resp.headers["Content-Encoding"]
            out = Response(io.BytesIO(body), request.url, resp.headers, resp.status, resp.reason)
            if resp.status >= 400:
                raise HTTPError(out)
            return out

    @register_preference(HumsetRH)
    def first(handler, request):
        return 1000


def setup_networking():
    try:
        keep_alive()
    except Exception:  # yt-dlp's own handler is available if its internals changed.
        pass


# --- Lookups --------------------------------------------------------------------

# The visionos client answers with a plain link to the audio. The video playlists yt-dlp
# would fetch after it hold nothing we use. The watch page before it has to stay: without
# it YouTube refuses songs that otherwise play (measured 2026-12-19, six of six).
FAST_CLIENTS = [c for c in os.environ.get("HUMSET_CLIENTS", "visionos").split(",") if c]
FAST_ARGS = {
    "player_client": FAST_CLIENTS,
    "skip": ["hls", "dash", "translated_subs"],
}

# Ready-made YoutubeDL objects. Kept apart from threads, because on Android each lookup
# may arrive on a new one and making the object takes a while.
_ready = {}
_ready_lock = threading.Lock()


def make(fast, low):
    opts = dict(OPTS)
    opts["logger"] = Quiet()
    if low:
        opts["format"] = LOW_FORMAT
    if fast:
        opts["extractor_args"] = {"youtube": FAST_ARGS}
    y = yt_dlp.YoutubeDL(opts)
    y.get_info_extractor("Youtube")
    return y


def shelf(fast, low):
    with _ready_lock:
        return _ready.setdefault((fast, low), queue.LifoQueue())


def ask(vid, fast, low):
    q = shelf(fast, low)
    try:
        y = q.get_nowait()
    except queue.Empty:
        y = make(fast, low)
    try:
        return y.extract_info("https://music.youtube.com/watch?v=" + vid, download=False)
    finally:
        q.put(y)


def refusal_kind(msg):
    """Distinguish service refusals from incidental numbers in IDs and URLs."""
    m = msg.lower()
    if "not a bot" in m:
        return "blocked"
    if "too many requests" in m or re.search(r"\bhttp(?: error| status(?: code)?)?(?:\s*[:=]\s*|\s+)429\b", m):
        return "rate_limited"
    return None


def final(msg):
    """Whether asking again another way would only repeat the same answer."""
    m = msg.lower()
    return (
        refusal_kind(m) is not None
        or "unavailable" in m and "video" in m
        or "unable to download" in m and "http error" not in m
    )


def extract(vid, low=False):
    if FAST_CLIENTS:
        try:
            return ask(vid, True, low), "fast"
        except Exception as e:  # noqa: BLE001
            if final(str(e)):
                raise
    return ask(vid, False, low), "full"


def prewarm():
    """Do the one-time work of a first lookup ahead of it. No network."""
    try:
        q = shelf(True, False)
        if q.empty():
            q.put(make(True, False))
    except Exception:  # noqa: BLE001
        pass


def network_changed():
    """The old network's connections are dead; don't wait for them."""
    connections.drop()


def reply(obj):
    line = json.dumps(obj, separators=(",", ":"))
    with _out:
        sys.stdout.write(line + "\n")
        sys.stdout.flush()


def lookup(req):
    reply(answer(req.get("id"), req.get("video", ""), bool(req.get("low"))))


def resolve(vid, low=False):
    """One lookup as a JSON string, for the Android app, which calls in directly."""
    return json.dumps(answer(0, vid, low), separators=(",", ":"))


def version():
    """Called by the Android app at launch, on a background thread."""
    prewarm()
    return yt_dlp.version.__version__


def reload_package():
    """Reload a replaced archive in embedded Python, with all lookups stopped by the caller."""
    global yt_dlp
    connections.drop()
    _ready.clear()
    yt_dlp = None
    if _package_path in sys.path:
        sys.path.remove(_package_path)
    for name in tuple(sys.modules):
        if name == "yt_dlp" or name.startswith("yt_dlp."):
            del sys.modules[name]
    yt_dlp = load_package()
    setup_networking()
    return version()


def answer(rid, vid, low=False):
    try:
        info, path = extract(vid, low)
        fmt = info
        if "requested_formats" in info and info["requested_formats"]:
            fmt = info["requested_formats"][0]
        url = fmt.get("url")
        if not url:
            raise RuntimeError("no audio link in the response")
        return {
            "id": rid,
            "ok": True,
            "url": url,
            "ext": fmt.get("ext"),
            "acodec": fmt.get("acodec"),
            "abr": fmt.get("abr"),
            "duration": info.get("duration"),
            "headers": fmt.get("http_headers") or {},
            "path": path,
        }
    except Exception as e:  # noqa: BLE001
        msg = str(e)
        kind = refusal_kind(msg)
        low = msg.lower()
        if kind is None and ("unavailable" in low or "private" in low or "removed" in low or "not available" in low):
            kind = "unavailable"
        return {"id": rid, "ok": False, "kind": kind or "error", "error": msg.strip()[:500]}


def main():
    reply({"id": 0, "ok": True, "ready": True, "version": reload_package(),
           "runtimes": sorted(OPTS["js_runtimes"].keys())})
    pool = ThreadPoolExecutor(max_workers=3)
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            req = json.loads(line)
        except ValueError:
            continue
        if req.get("cmd") == "network_changed":
            network_changed()
            continue
        pool.submit(lookup, req)
    pool.shutdown(wait=False, cancel_futures=True)


if __name__ == "__main__":
    try:
        main()
    except Exception:  # noqa: BLE001
        traceback.print_exc()
        sys.exit(1)
