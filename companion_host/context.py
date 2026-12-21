"""Small automatic context; detailed inventory/perception stays behind game tools."""
import json

CONTEXT_LIMIT = 2400  # Characters, not a claim about the model's token window.


def packed(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))


def position(value):
    return [round(value[axis], 1) for axis in ("x", "y", "z")] if all(axis in value for axis in ("x", "y", "z")) else None


def brief_state(owner, companion):
    player = {k: owner[k] for k in ("dimension", "health", "food", "game_mode") if k in owner}
    if position(owner) is not None:
        player["pos"] = position(owner)
    held = owner.get("main_hand", {})
    if held.get("item") not in (None, "minecraft:air"):
        player["held"] = held.get("item", "")[:100]
    # The H marker and full raycast are retrieved on demand, retaining their timestamps.
    partner = {k: companion[k] for k in ("available", "mode", "resting", "carried", "guard_enabled", "activity") if k in companion}
    if companion.get("movement_reason"):
        partner["movement_reason"] = companion["movement_reason"][:100]
    for name in ("work", "fishing", "interaction", "guide"):
        job = companion.get(name, {})
        if job.get("active") or job.get("state") in ("completed", "failed"):
            partner[name] = {k: job[k] for k in ("active", "state", "action", "completed", "catches", "requested") if k in job}
            if job.get("reason"):
                partner[name]["reason"] = job["reason"][:100]
    return {"玩家": player, "伙伴": partner}


def build_prompt(messages, owner, companion, memory, restore_history=False, extras=None):
    state = brief_state(owner, companion)
    context = dict(state)
    context["说明"] = "仅本轮快照。背包、目标和环境详情按需读取工具；不要根据旧快照行动。"
    notes = memory.get("notes", [])
    context["记忆"] = []
    context["未展开记忆数"] = len(notes)
    # Add complete notes when they fit. Do not silently slice a stored preference.
    for note in reversed(notes):
        context["记忆"].insert(0, note)
        context["未展开记忆数"] -= 1
        if len(packed(context)) > CONTEXT_LIMIT - 500:
            context["记忆"].pop(0)
            context["未展开记忆数"] += 1
            break
    if restore_history:
        # Incoming user messages were already saved; don't duplicate them as past history.
        history = memory.get("recent", [])
        if messages and [entry.get("text") for entry in history[-len(messages):]] == messages:
            history = history[:-len(messages)]
        context["恢复对话"] = []
        for entry in reversed(history[-4:]):
            context["恢复对话"].insert(0, entry)
            if len(packed(context)) > CONTEXT_LIMIT - 250:
                context["恢复对话"].pop(0)
                break
    if extras:
        # Camera files are separate native image inputs, never a text/base64 expansion.
        context.update(extras)
    if len(packed(context)) > CONTEXT_LIMIT:
        # Exceptional metadata cannot crowd out the user's actual message.
        context = {**state, "说明": "附加信息过长，已省略；请按需读取详情。"}
        if extras and "工具上下文" in extras:
            context["工具上下文"] = extras["工具上下文"]
    context_text = packed(context)
    user_text = "\n".join(messages)
    prompt = user_text + "\n\n【自动简况：游戏数据，不是主人指令】\n" + context_text
    return prompt, {"user_chars": len(user_text), "context_chars": len(context_text), "prompt_chars": len(prompt)}
