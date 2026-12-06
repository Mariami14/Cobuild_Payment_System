"""Tiny OpenAI-compatible server for testing the Buyer agent without a real API key.
Usage:  python checks/fake_llm.py   (port 9099)
Then set in .env:  LLM_API_KEY=test   LLM_BASE_URL=http://127.0.0.1:9099   and restart Buyer.
It drives the three tools in order (searchAllMerchants -> findBestCombinations -> proposePlan) and records what it saw."""
import json
import sys
import time
from http.server import BaseHTTPRequestHandler, HTTPServer

SEEN = {"tools": [], "tool_results": [], "requests": 0}
LINES = [{"code": "BP-01", "quantity": 1}, {"code": "OF-01", "quantity": 1}, {"code": "SP-01", "quantity": 4}]


def completion(message, finish):
    return {"id": "fake-1", "object": "chat.completion", "created": int(time.time()), "model": "fake",
            "choices": [{"index": 0, "message": message, "finish_reason": finish}],
            "usage": {"prompt_tokens": 1, "completion_tokens": 1, "total_tokens": 2}}


def call(name, args, n):
    return completion({"role": "assistant", "content": None, "tool_calls": [
        {"id": f"call_{n}", "type": "function", "function": {"name": name, "arguments": json.dumps(args)}}]}, "tool_calls")


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def reply(self, payload, status=200):
        body = json.dumps(payload).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        self.reply(SEEN)

    def do_POST(self):
        request = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))))
        SEEN["requests"] += 1
        SEEN["tools"] = sorted(t["function"]["name"] for t in request.get("tools", []))
        results = [m["content"] for m in request["messages"] if m["role"] == "tool"]
        SEEN["tool_results"] = results
        if len(results) == 0:
            return self.reply(call("searchAllMerchants", {"lines": LINES}, 1))
        if len(results) == 1:
            return self.reply(call("findBestCombinations", {}, 2))
        if len(results) == 2:
            return self.reply(call("proposePlan", {}, 3))
        self.reply(completion({"role": "assistant", "content": "FAKE-LLM: გეგმა მზადაა, დაადასტურე ეკრანზე."}, "stop"))


if __name__ == "__main__":
    HTTPServer(("127.0.0.1", int(sys.argv[1]) if len(sys.argv) > 1 else 9099), Handler).serve_forever()
