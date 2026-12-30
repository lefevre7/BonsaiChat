"""Serves test files to the phone app over the home Wi-Fi, only while testing.

Bonsai Chat copy of gemma-lab/bonsai2/tools/serve_test_files.py: also lists .gguf files.

  python tools/serve_test_files.py --dir dist --results results [--host IP] [--port 8765]

GET  /                   status page: says the server is up and links every file
GET  /models.json        list of .litertlm and .gguf files in --dir (name, size, sha256)
GET  /<file>             any file directly inside --dir (APK, models, prompts)
POST /results            stores the posted JSON body (max 20 MB) in --results

Binds to the Mac's Wi-Fi address (en0) by default, not to every interface.
Stop it with Ctrl-C when the test is done.
"""

import argparse
import hashlib
import html
import http.server
import json
import os
import subprocess
import time

MAX_RESULT_BYTES = 20 * 1024 * 1024
_SHA_CACHE = {}


def sha256_of(path):
  key = (path, os.path.getmtime(path), os.path.getsize(path))
  if key not in _SHA_CACHE:
    h = hashlib.sha256()
    with open(path, "rb") as f:
      for chunk in iter(lambda: f.read(1 << 22), b""):
        h.update(chunk)
    _SHA_CACHE[key] = h.hexdigest()
  return _SHA_CACHE[key]


def make_handler(serve_dir, results_dir):
  serve_dir = os.path.realpath(serve_dir)

  class Handler(http.server.SimpleHTTPRequestHandler):

    def __init__(self, *a, **kw):
      super().__init__(*a, directory=serve_dir, **kw)

    def do_GET(self):  # pylint: disable=invalid-name
      if self.path in ("/", "/index.html"):
        # A status page, so opening the bare address in a browser shows the
        # server is up (it used to answer 404) and links the files it serves.
        names = sorted(n for n in os.listdir(serve_dir)
                       if os.path.isfile(os.path.join(serve_dir, n)) and not n.startswith("."))
        rows = "".join(
            f'<li><a href="/{html.escape(n)}">{html.escape(n)}</a> '
            f'({os.path.getsize(os.path.join(serve_dir, n)) / 1e6:,.0f} MB)</li>' for n in names)
        body = ("<!doctype html><meta charset=utf-8>"
                "<meta name=viewport content='width=device-width'>"
                "<title>Bonsai test server</title>"
                "<h2>Bonsai test server is running</h2>"
                "<p>Bonsai Chat: Models, then <b>From the computer on Wi-Fi</b>. Bonsai Bench: <b>Get model list</b>. "
                "To install an app, tap its .apk below.</p>"
                f"<ul>{rows}</ul>").encode()
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)
        return
      if self.path == "/models.json":
        models = []
        for name in sorted(os.listdir(serve_dir)):
          p = os.path.join(serve_dir, name)
          if name.endswith((".litertlm", ".gguf")) and os.path.isfile(p):
            models.append({"name": name, "size": os.path.getsize(p), "sha256": sha256_of(p)})
        body = json.dumps({"models": models}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)
        return
      # Only files directly inside serve_dir: no listings, no subfolders.
      name = os.path.basename(self.path.split("?", 1)[0])
      if not name or not os.path.isfile(os.path.join(serve_dir, name)):
        self.send_error(404)
        return
      self.path = "/" + name
      super().do_GET()

    def list_directory(self, path):
      self.send_error(404)
      return None

    def do_POST(self):  # pylint: disable=invalid-name
      if self.path != "/results":
        self.send_error(404)
        return
      length = int(self.headers.get("Content-Length", "0"))
      if length <= 0 or length > MAX_RESULT_BYTES:
        self.send_error(413)
        return
      body = self.rfile.read(length)
      try:
        json.loads(body)
      except ValueError:
        self.send_error(400, "body must be JSON")
        return
      os.makedirs(results_dir, exist_ok=True)
      out = os.path.join(results_dir, time.strftime("result-%Y%m%d-%H%M%S.json"))
      with open(out, "wb") as f:
        f.write(body)
      self.send_response(201)
      self.end_headers()
      print(f"saved {out} ({length:,} bytes)", flush=True)

  return Handler


def default_host():
  try:
    return subprocess.run(["ipconfig", "getifaddr", "en0"], capture_output=True,
                          text=True, check=True).stdout.strip()
  except (OSError, subprocess.CalledProcessError):
    return "127.0.0.1"


def main():
  ap = argparse.ArgumentParser()
  ap.add_argument("--dir", required=True)
  ap.add_argument("--results", required=True)
  ap.add_argument("--host", default=None)
  ap.add_argument("--port", type=int, default=8765)
  args = ap.parse_args()
  host = args.host or default_host()
  server = http.server.ThreadingHTTPServer((host, args.port), make_handler(args.dir, args.results))
  print(f"serving {os.path.realpath(args.dir)} at http://{host}:{args.port}/  (Ctrl-C to stop)", flush=True)
  try:
    server.serve_forever()
  except KeyboardInterrupt:
    pass


if __name__ == "__main__":
  main()
