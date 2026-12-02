"""Local demo receiver. The first request for each event ID returns 503."""

from http.server import BaseHTTPRequestHandler, HTTPServer

seen = set()


class Receiver(BaseHTTPRequestHandler):
    def do_POST(self):
        if self.path != "/webhook":
            self.send_error(404)
            return
        event_id = self.headers.get("X-Event-Id")
        if not event_id:
            self.send_error(400, "X-Event-Id required")
            return
        self.rfile.read(int(self.headers.get("Content-Length", "0")))
        status = 204 if event_id in seen else 503
        seen.add(event_id)
        print(f"{event_id} -> {status}", flush=True)
        self.send_response(status)
        self.end_headers()


if __name__ == "__main__":
    with HTTPServer(("127.0.0.1", 9090), Receiver) as server:
        server.serve_forever()
