"""Focused native localImage transport checks against a stable Minecraft frame."""
import hashlib
import json
from pathlib import Path
import time

from .probe import MODEL, isolated_config
from .rpc import AppServer


def run(root=None):
    root = Path(root or Path(__file__).resolve().parents[1])
    frame = root / "build" / "vision-probe" / "current.png"
    report = {"model": MODEL, "effort": "low", "frame": str(frame),
              "sha256": hashlib.sha256(frame.read_bytes()).hexdigest(), "checks": []}
    server = AppServer(root, config=isolated_config())
    try:
        server.start()
        for mode in ("turn_start_localImage", "tool_callback_turn_steer_localImage"):
            tools = [] if mode.startswith("turn_start") else [{"type": "function", "name": "capture_probe",
                "description": "Request the current Minecraft view.", "inputSchema": {"type": "object", "properties": {}, "additionalProperties": False}}]
            thread = server.request("thread/start", {"model": MODEL, "allowProviderModelFallback": False,
                "ephemeral": True, "cwd": str(root), "approvalPolicy": "never", "sandbox": "read-only",
                "environments": [], "selectedCapabilityRoots": [], "runtimeWorkspaceRoots": [],
                "config": isolated_config(), "dynamicTools": tools,
                "baseInstructions": "You are a Minecraft companion vision transport probe. Describe only what is actually visible. Do not access files or tools other than the supplied capture_probe when requested. Respond briefly in Chinese. If an image is missing, say so honestly."})
            check = {"mode": mode, "actual_model": thread.get("model"), "tool_called": False}
            report["checks"].append(check)
            tid = thread["thread"]["id"]
            prompt = "描述画面的地面、天空、可见生物，以及左上角界面。只说实际看见的内容。"
            inputs = [{"type": "text", "text": prompt}]
            if tools:
                inputs[0]["text"] = "先调用 capture_probe 获取当前画面，再" + prompt
            else:
                inputs.append({"type": "localImage", "path": str(frame)})
            started = time.monotonic()
            turn = server.request("turn/start", {"threadId": tid, "model": MODEL, "effort": "low", "input": inputs})
            turn_id = turn["turn"]["id"]
            text = []
            while time.monotonic() - started < 100:
                event = server.events.get(timeout=100)
                method, params = event.get("method"), event.get("params", {})
                if params.get("threadId", tid) != tid:
                    continue
                if method == "item/tool/call":
                    check["tool_called"] = True
                    check["steer_response"] = server.request("turn/steer", {"threadId": tid,
                        "expectedTurnId": turn_id, "input": [{"type": "text", "text": "这是刚才请求的当前游戏画面，请根据图片描述。"},
                            {"type": "localImage", "path": str(frame)}]})
                    server.respond(event["id"], {"success": True, "contentItems": [{"type": "inputText",
                        "text": json.dumps({"width": 854, "height": 480, "view": "player", "image_delivered_via": "turn/steer localImage"})}]})
                elif method == "item/agentMessage/delta":
                    check.setdefault("first_visible_latency_s", round(time.monotonic() - started, 3))
                    text.append(params.get("delta", ""))
                elif method == "turn/completed":
                    check["status"] = params.get("turn", {}).get("status")
                    check["error"] = params.get("turn", {}).get("error")
                    break
                elif method == "transport/closed":
                    raise RuntimeError("Transport closed")
            check["text"] = "".join(text)
            check["total_latency_s"] = round(time.monotonic() - started, 3)
            response = check["text"]
            check["visual_match"] = ("草" in response and any(x in response for x in ("夜", "昏暗", "黑", "星"))
                and "马" in response and any(x in response for x in ("地图", "小地圖", "雷达")))
            check["success"] = check.get("status") == "completed" and check["visual_match"]
            if not check["success"]:
                break
    except Exception as exc:
        report["error"] = str(exc)[:1200]
    finally:
        server.close()
        report["success"] = len(report["checks"]) == 2 and all(x.get("success") for x in report["checks"])
        (root / "dist" / "terra-vision-probe-0.6.0.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    return report


if __name__ == "__main__":
    print(json.dumps(run(), ensure_ascii=True, indent=2))
