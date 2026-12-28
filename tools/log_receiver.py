#!/usr/bin/env python3
"""Receives CLUNK log files on your own network and saves them to a folder.

    python3 log_receiver.py /path/to/folder [port]

Then enter http://THIS-COMPUTER:8080/upload under Settings > Upload log files.
Anyone on the network can send it CSV files, so keep it off the internet. It never overwrites a file.
"""
import http.server, os, re, sys

folder = sys.argv[1]
port = int(sys.argv[2]) if len(sys.argv) > 2 else 8080
LIMIT = 200_000_000


class Receiver(http.server.BaseHTTPRequestHandler):
    timeout = 60

    def do_POST(self):
        name = self.headers.get("X-File-Name", "")
        size = int(self.headers.get("Content-Length") or -1)
        if not re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9._-]{0,120}\.csv", name) or not 0 < size <= LIMIT:
            return self.answer(400)
        path = os.path.join(folder, name)
        if os.path.exists(path) and os.path.getsize(path) == size:
            self.rfile.read(size)
            return self.answer(200)  # Sent before, but the phone missed the answer.
        part, left = path + ".part", size
        with open(part, "wb") as f:
            while left and (data := self.rfile.read(min(left, 1 << 16))):
                f.write(data)
                left -= len(data)
        if left or os.path.exists(path):
            os.remove(part)
            return self.answer(409 if not left else 400)
        os.rename(part, path)
        self.answer(200)

    def answer(self, code):
        self.send_response(code)
        self.send_header("Content-Length", "0")
        self.end_headers()


os.makedirs(folder, exist_ok=True)
http.server.ThreadingHTTPServer(("", port), Receiver).serve_forever()
