import http.server
import socketserver
import socket
import os
import sys

PORT = 8080

def get_ip():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(('8.8.8.8', 80))
        ip = s.getsockname()[0]
    except Exception:
        ip = '127.0.0.1'
    finally:
        s.close()
    return ip

class Handler(http.server.SimpleHTTPRequestHandler):
    def end_headers(self):
        self.send_header('Cache-Control', 'no-cache')
        self.send_header('Service-Worker-Allowed', '/')
        self.send_header('Access-Control-Allow-Origin', '*')
        super().end_headers()

class MultiThreadedServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True

local_ip = get_ip()
web_dir = os.path.dirname(os.path.abspath(__file__))
os.chdir(web_dir)

print("=" * 60)
print("✈️  AeroSpeed Multi-Threaded Flight Tracker Server")
print("=" * 60)
print(f"Local URL:   http://localhost:{PORT}")
print(f"Network URL: http://{local_ip}:{PORT}")
print("=" * 60)

with MultiThreadedServer(("", PORT), Handler) as httpd:
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        print("\nServer stopped.")
