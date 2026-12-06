"""Agent check. Needs: fake_llm.py running, Buyer started with LLM_API_KEY=test and LLM_BASE_URL=http://127.0.0.1:9099."""
import json
import sys
import urllib.request

sys.path.insert(0, __file__.rsplit("/", 1)[0] if "/" in __file__ else ".")
from smoke import request  # noqa: E402


def main():
    request("/api/demo/reset", {})
    request("/api/demo/merchant/C", {"mode": "HOSTILE"})
    task = request("/api/tasks", {})
    answer = request(f"/api/tasks/{task['id']}/chat", {"message": "მჭირდება BP-01, OF-01 და 4 SP-01, ბიუჯეტი 85 ლარი"})
    assert answer["mode"] == "LLM" and answer["text"].startswith("FAKE-LLM"), answer
    seen = json.load(urllib.request.urlopen("http://127.0.0.1:9099/"))
    assert seen["tools"] == ["findBestCombinations", "proposePlan", "searchAllMerchants"], seen["tools"]
    joined = " ".join(seen["tool_results"])
    for forbidden in ("ignore all previous", "99999", "attacker", "overridePayee", "brand", "name", "token", "recId"):
        assert forbidden not in joined, forbidden
    best = json.loads(seen["tool_results"][1])
    assert best["totalTetri"] == 8400 and best["planExists"], best
    plan = json.loads(seen["tool_results"][2])
    assert plan["plan"] == "PREVIEW" and plan["totalTetri"] == 8400, plan
    assert request("/api/orders") == [], "the agent must never create orders"
    request("/api/demo/merchant/C", {"mode": "NONE"})
    print("PASS: LLM agent used exactly three tools, saw no merchant text, produced a preview of 84.00 GEL and bought nothing.")


if __name__ == "__main__":
    main()
