import base64
import json
import os
import shutil
import socket
import subprocess
import tempfile
import time
import urllib.parse
import urllib.request

import appose
import vizarr  # Ensure the Appose environment uses the official Python distribution.
import websocket


def _free_port():
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def _chrome_executable():
    candidates = [
        os.environ.get("CHROME_PATH"),
        "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
        "/Applications/Chromium.app/Contents/MacOS/Chromium",
        "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge",
        shutil.which("google-chrome"),
        shutil.which("chromium"),
        shutil.which("chromium-browser"),
    ]
    for candidate in candidates:
        if candidate and os.path.isfile(candidate) and os.access(candidate, os.X_OK):
            return candidate
    raise RuntimeError("Chrome, Chromium, or Microsoft Edge is required for the Vizarr window")


def _json_url(url, timeout=0.5):
    with urllib.request.urlopen(url, timeout=timeout) as response:
        return json.loads(response.read().decode("utf-8"))


def _viewer_target(port):
    targets = _json_url("http://127.0.0.1:%d/json" % port)
    for target in targets:
        if target.get("type") == "page" and "hms-dbmi.github.io/vizarr" in target.get("url", ""):
            return target
    return None


def _target_by_id(port, target_id):
    for target in _json_url("http://127.0.0.1:%d/json" % port):
        if target.get("id") == target_id:
            return target
    return None


class _Cdp:
    def __init__(self, websocket_url):
        self.ws = websocket.create_connection(
            websocket_url, timeout=2, origin="http://127.0.0.1"
        )
        self.counter = 0

    def call(self, method, params=None):
        self.counter += 1
        request_id = self.counter
        self.ws.send(json.dumps({"id": request_id, "method": method, "params": params or {}}))
        while True:
            reply = json.loads(self.ws.recv())
            if reply.get("id") != request_id:
                continue
            if "error" in reply:
                raise RuntimeError("CDP %s failed: %s" % (method, reply["error"]))
            return reply.get("result", {})

    def close(self):
        try:
            self.ws.close()
        except Exception:
            pass


def _current_url(cdp):
    result = cdp.call(
        "Runtime.evaluate",
        {"expression": "window.location.href", "returnByValue": True},
    )
    return result.get("result", {}).get("value", "")


def _view_state_from_url(url, fallback):
    try:
        values = urllib.parse.parse_qs(urllib.parse.urlsplit(url).query).get("viewState")
        if values:
            parsed = json.loads(values[-1])
            return json.dumps(parsed, separators=(",", ":"))
    except Exception:
        pass
    return fallback


def _capture(cdp, width, height):
    # CDP captures the composited WebGL result, unlike canvas.toDataURL on a
    # non-preserved WebGL drawing buffer.
    result = cdp.call(
        "Page.captureScreenshot",
        {
            "format": "png",
            "fromSurface": True,
            "captureBeyondViewport": False,
            "clip": {"x": 0, "y": 0, "width": width, "height": height, "scale": 1},
        },
    )
    return result.get("data", "")


def _capture_canvas(cdp):
    result = cdp.call(
        "Runtime.evaluate",
        {
            "expression": """
            (() => {
              const canvas = document.querySelector('canvas');
              if (!canvas || canvas.width < 1 || canvas.height < 1) return '';
              try { return canvas.toDataURL('image/png'); } catch (_) { return ''; }
            })()
            """,
            "returnByValue": True,
        },
    )
    data_url = result.get("result", {}).get("value", "")
    if not data_url or "," not in data_url:
        return ""
    return data_url.split(",", 1)[1]


def _set_settings_visible(cdp, visible):
    # Vizarr renders the settings menu as the root's non-canvas child and the
    # DeckGL viewer as the child containing the canvas. Keep the menu hidden in
    # image-only mode while leaving the canvas interactive for pan and zoom.
    expression = """
    (() => {
      const root = document.querySelector('#root');
      if (!root) return false;
      const menu = Array.from(root.children).find((child) => !child.querySelector('canvas'));
      if (!menu) return false;
      menu.style.display = %s;
      return true;
    })()
    """ % (json.dumps("" if visible else "none"))
    cdp.call("Runtime.evaluate", {"expression": expression, "returnByValue": True})


def _install_close_action(cdp):
    expression = r"""
    (() => {
      if (document.getElementById('fig-space-close-render')) return;
      window.__figSpaceCloseRequested = false;
      const button = document.createElement('button');
      button.id = 'fig-space-close-render';
      button.textContent = 'Close & render';
      Object.assign(button.style, {
        position: 'fixed', right: '10px', top: '10px', zIndex: '2147483647',
        padding: '7px 12px', border: '1px solid #aaa', borderRadius: '4px',
        color: 'white', background: 'rgba(35,35,35,0.9)', cursor: 'pointer'
      });
      button.addEventListener('click', () => { window.__figSpaceCloseRequested = true; });
      document.body.appendChild(button);
    })()
    """
    cdp.call("Runtime.evaluate", {"expression": expression})


def _close_requested(cdp):
    result = cdp.call(
        "Runtime.evaluate",
        {"expression": "window.__figSpaceCloseRequested === true", "returnByValue": True},
    )
    return bool(result.get("result", {}).get("value", False))


def _hide_close_action(cdp):
    cdp.call(
        "Runtime.evaluate",
        {"expression": "document.getElementById('fig-space-close-render')?.remove()"},
    )


source_url = str(sourceUrl).strip()
saved_state = str(viewState).strip()
show_settings = bool(showSettings)
width = max(1, int(panelW))
height = max(1, int(panelH))
port = _free_port()
profile = tempfile.mkdtemp(prefix="fig-space-vizarr-")

params = {"source": source_url}
if saved_state:
    params["viewState"] = saved_state
viewer_url = "https://hms-dbmi.github.io/vizarr/?" + urllib.parse.urlencode(params)

command = [
    _chrome_executable(),
    "--app=" + viewer_url,
    "--user-data-dir=" + profile,
    "--remote-debugging-address=127.0.0.1",
    "--remote-debugging-port=%d" % port,
    "--remote-allow-origins=*",
    "--no-first-run",
    "--no-default-browser-check",
    "--window-size=%d,%d" % (width, height),
]
process = subprocess.Popen(command, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
cdp = None
last_image = ""
last_state = saved_state

try:
    deadline = time.time() + 30
    target = None
    while time.time() < deadline and process.poll() is None:
        try:
            target = _viewer_target(port)
            if target:
                break
        except Exception:
            pass
        time.sleep(0.2)
    if not target:
        raise RuntimeError("Vizarr browser window did not start")

    cdp = _Cdp(target["webSocketDebuggerUrl"])
    cdp.call("Page.enable")
    cdp.call(
        "Emulation.setDeviceMetricsOverride",
        {
            "width": width,
            "height": height,
            "deviceScaleFactor": 1,
            "mobile": False,
        },
    )
    _install_close_action(cdp)

    # Keep a recent composited frame because the page no longer exists after
    # the user closes its window.
    while process.poll() is None:
        try:
            if _target_by_id(port, target["id"]) is None:
                break
            current_url = _current_url(cdp)
            last_state = _view_state_from_url(current_url, last_state)
            if _close_requested(cdp):
                _hide_close_action(cdp)
                if not show_settings:
                    _set_settings_visible(cdp, False)
                # Let the final DOM change reach the compositor, capture once,
                # and only then close the page.
                time.sleep(0.08)
                frame = _capture(cdp, width, height)
                if frame:
                    last_image = frame
                cdp.call("Page.close")
                break
            if show_settings:
                # Retain a fallback for users who use the native title-bar close.
                # The explicit close action above produces the definitive frame.
                frame = _capture(cdp, width, height)
                if frame:
                    last_image = frame
            else:
                # Reading the DeckGL canvas directly excludes the overlaid menu
                # without changing its visibility, so native window close also
                # has a recent controls-free fallback frame available.
                frame = _capture_canvas(cdp)
                if frame:
                    last_image = frame
        except Exception:
            break
        time.sleep(0.08)

finally:
    if cdp is not None:
        cdp.close()
    if process.poll() is None:
        process.terminate()
    shutil.rmtree(profile, ignore_errors=True)

if not last_image:
    raise RuntimeError("Vizarr closed before a frame could be captured")

task.outputs["image_base64"] = last_image
task.outputs["view_state"] = last_state
