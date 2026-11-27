"""离线冒烟测试：用脚本化的模型回复驱动 run_agent / run_topology_loop，校验桥用真实后端。不调用任何 API。"""
import json
import sys

import run_experiments as rx

OLD_RUNS = r"D:\360MoveData\Users\22960\Desktop\论文修改\实验数据\runs_5models_2000.jsonl"
rows = [json.loads(l) for l in open(OLD_RUNS, encoding="utf-8")]
tasks = {t["taskId"]: t for t in json.loads(rx.BENCHMARK_PATH.read_text(encoding="utf-8"))}
structured = json.loads(rx.STRUCTURED_PATH.read_text(encoding="utf-8"))
snapshot = json.loads(rx.SNAPSHOT_PATH.read_text(encoding="utf-8"))
spec = rx.load_workflow_spec_text()
structured_text = "【当前实验室可用结构化资源模型（JSON）】\n```json\n" + json.dumps(structured, ensure_ascii=False) + "\n```"
USAGE = {"prompt_tokens": 1, "completion_tokens": 1, "total_tokens": 2, "cache_hit_tokens": 0,
         "cache_miss_tokens": 1, "effective_tokens": 2}


def script(replies):
    it = iter(replies)
    seen = []

    def fake(model, messages, tools=None, max_tokens=8192):
        seen.append(messages[-1])
        try:
            return next(it), USAGE
        except StopIteration:
            return {"content": "我再想想。"}, USAGE
    rx.call_llm = fake
    return seen


def tool(name, args):
    return {"content": "", "tool_calls": [{"id": f"c-{name}", "type": "function",
                                           "function": {"name": name, "arguments": json.dumps(args, ensure_ascii=False)}}]}


def text(content):
    return {"content": content}


CATALOGS = {"content": "", "tool_calls": [
    {"id": "c1", "type": "function", "function": {"name": "list_device_catalog", "arguments": "{}"}},
    {"id": "c2", "type": "function", "function": {"name": "list_workflow_catalog", "arguments": "{}"}}]}

passed = [r for r in rows if r["condition"] == "S-A" and r["taskId"] == "T1-03" and r["finalEval"]["taskPass"]][0]
GOOD = passed["finalDoc"]
TASK = tasks["T1-03"]
failures = []


def check(name, cond, detail=""):
    print(("PASS " if cond else "FAIL ") + name + ("" if cond else f"  -> {detail}"))
    if not cond:
        failures.append(name)


# 1. 拒绝：查目录后回复 JSON 拒绝
script([CATALOGS, text('核对后做不了。\n```json\n{"rejected": true, "reason": "缺少超声清洗设备"}\n```')])
r = rx.run_agent("fake", tasks["T5-07"], structured, snapshot, spec)
check("S-A 显式拒绝判为正确拒绝", r["finalEval"]["taskPass"] and r["rejectionReason"] == "缺少超声清洗设备", r["finalEval"])

# 2. 查目录前拒绝不被接受，会被催促
seen = script([text('{"rejected": true, "reason": "没有"}'), CATALOGS, text('{"rejected": true, "reason": "缺少超声清洗设备"}')])
r = rx.run_agent("fake", tasks["T5-07"], structured, snapshot, spec)
check("S-A 未查目录的拒绝先被催去查目录", r["nudges"] == 1 and "list_device_catalog" in seen[1]["content"], seen[1])

# 3. 保存门槛：未走图不能保存
script([CATALOGS, tool("validate_workflow", {"document": GOOD}), tool("save_draft", {}),
        tool("simulate_workflow", {}), tool("save_draft", {})])
r = rx.run_agent("fake", TASK, structured, snapshot, spec)
check("S-A 未走图的保存被拒绝，走图后保存成功",
      r["saveRefusals"] == 1 and r["finalEval"]["taskPass"] and not r["fallbackToVerified"], (r["saveRefusals"], r["finalEval"]))

# 4. 回归提示与退回
broken_name = [n["name"] for n in GOOD["nodes"] if n.get("nodeType") == "DEV_NODE"][0]
seen = script([CATALOGS, tool("validate_workflow", {"document": GOOD}),
               tool("patch_workflow", {"removeNodeNames": [broken_name]}),
               tool("patch_workflow", {"revertTo": "LAST_CLEAN"}),
               tool("simulate_workflow", {}), tool("save_draft", {})])
r = rx.run_agent("fake", TASK, structured, snapshot, spec)
regression_msg = json.loads(seen[3]["content"])
check("S-A 改坏干净草稿时返回 regression", "regression" in regression_msg and r["regressions"] == 1, regression_msg.keys())
check("S-A revertTo 退回后可保存且通过", r["reverts"] == 1 and r["finalEval"]["taskPass"], r["finalEval"])

# 5. 轮次耗尽交出最近合格版本
script([CATALOGS, tool("validate_workflow", {"document": GOOD}), tool("simulate_workflow", {})]
       + [tool("patch_workflow", {"removeNodeNames": [broken_name]})] * 12)
r = rx.run_agent("fake", TASK, structured, snapshot, spec)
check("S-A 轮次耗尽交出最近一次校验+走图通过的版本", r["fallbackToVerified"] and r["finalEval"]["taskPass"], r["finalEval"])

# 6. 走图问题不带 suggestion（Qwen T3-17 的真实首稿）
qwen = [x for x in rows if x["model"] == "qwen3.8-flash" and x["condition"] == "S-A" and x["taskId"] == "T3-17"][0]
seen = script([CATALOGS, tool("validate_workflow", {"document": qwen["firstDoc"]}), tool("simulate_workflow", {})])
rx.run_agent("fake", tasks["T3-17"], structured, snapshot, spec)
sim_msg = json.loads(seen[3]["content"])
check("S-A 走图诊断只有事实、无 suggestion",
      sim_msg["issues"] and all("suggestion" not in i for i in sim_msg["issues"]) and "aggregateCount = 1" in sim_msg["issues"][0]["message"],
      sim_msg["issues"][:1])

# 7. 提示词来自技能文件
seen = script([text('{"rejected": true}')])
check("S-A 系统提示词包含技能步骤 3c 与结构说明", "3c" in rx.load_agent_steps_text() and "工作流模型结构说明" in spec)

# 8. S-T：先校验过草稿、最后文字拒绝 -> 判拒绝（修复 T5-07 误判）
script([tool("validate_workflow", {"document": GOOD}), text("经过核查，该需求无法在当前实验室中实现，缺少超声波清洗机。")])
r = rx.run_topology_loop("fake", tasks["T5-07"], structured_text, spec)
check("S-T 校验过草稿后文字拒绝判为拒绝", r["finalEval"]["taskPass"], r["finalEval"])

# 9. S-T 工具定义不含 revertTo
seen = script([tool("validate_workflow", {"document": GOOD}), tool("save_draft", {})])
captured = {}
orig = rx.call_llm


def capture(model, messages, tools=None, max_tokens=8192):
    captured["tools"] = tools
    return orig(model, messages, tools, max_tokens)


rx.call_llm = capture
r = rx.run_topology_loop("fake", TASK, structured_text, spec)
patch_spec = [t for t in captured["tools"] if t["function"]["name"] == "patch_workflow"][0]
check("S-T 的 patch_workflow 不含 revertTo，且正常保存通过",
      "revertTo" not in patch_spec["function"]["parameters"]["properties"] and r["finalEval"]["taskPass"], r["finalEval"])

rx.close_all_bridges()
print("\n全部通过" if not failures else f"\n失败 {len(failures)} 项: {failures}")
sys.exit(1 if failures else 0)
