"""
SmartLab 2.0 论文实验完整运行与评测框架
支持 4 组对照条件（P-D, S-D, S-T, S-A）× 5 个基础模型 × 100 项任务（共 2000 次运行）。
S-A 的提示词、保存门槛、拒绝约定、补丁回退与轮次兜底与线上 AgentLoop.java 对齐。
校验后端 100% 复用 SmartLab 2.0 真实的 WorkflowDefinitionCanonicalizer / WorkflowDefinitionCompiler /
WorkflowTriggerPathSimulator（通过 SmartLabValidatorBridge 进程桥接），以及真实 Draft-07 JSON Schema。
"""
import argparse
import concurrent.futures
import hashlib
import json
import math
import os
import re
import subprocess
import threading
import time
from collections import Counter, defaultdict, deque
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

import jsonschema
import requests

EXP_DIR = Path(__file__).resolve().parent
BACKEND_DIR = EXP_DIR.parent / "Backend"
SCHEMAS_DIR = BACKEND_DIR / "src" / "main" / "resources" / "schemas"
SKILL_MD_PATH = BACKEND_DIR / "src" / "main" / "resources" / "agent" / "skills" / "generate-workflow.md"
SNAPSHOT_PATH = EXP_DIR / "resource_snapshot.json"
STRUCTURED_PATH = EXP_DIR / "resources_structured.json"
NL_PATH = EXP_DIR / "resources_natural_language.txt"
BENCHMARK_PATH = EXP_DIR / "benchmark_100.json"
RESULTS_PATH = EXP_DIR / "results" / "runs_v2.jsonl"

API_URL = "https://api.deepseek.com/chat/completions"
API_KEY = os.environ.get("SMARTLAB_AGENT_API_KEY", "sk-8e91ebe937274b63b0ddb6530c011cf1")
GLM_API_URL = "https://open.bigmodel.cn/api/paas/v4/chat/completions"
GLM_API_KEY = os.environ.get("SMARTLAB_GLM_API_KEY", "61ba9cccab304215910688dc9c70238e.gbFVhESaxyBV7UAq")
TENCENT_API_URL = "https://tokenhub.tencentmaas.com/v1/chat/completions"
TENCENT_API_KEY = os.environ.get("SMARTLAB_TENCENT_API_KEY", "sk-HQhSjqxsiytfemecTUVcP8p8ZZkYKzUHPZNf7hH58uQtDeHd")
ALIYUN_API_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions"
ALIYUN_API_KEY = os.environ.get("SMARTLAB_ALIYUN_API_KEY", "sk-ws-H.XDMDXXE.U278.MEYCIQCV-S-SbEGdVGrWOb8M7Doyi5e75kUos1S_JWdy0AJFsgIhAKEcV_vByjxuPkqMUiLYSsBs_tZKcNbJudP2A8alGTPb")

MODELS = ["deepseek-flash", "deepseek-v4-pro", "qwen3.8-flash", "hy4-flash", "glm-5.3-flash"]
CONDITIONS = ["P-D", "S-D", "S-T", "S-A"]

MAX_AGENT_ROUNDS = 12
MAX_SCHEMA_LOOP_ROUNDS = 6


# =============================================================================
# 1. 加载资源、Schema 与真实工作流建模规范
# =============================================================================

def load_workflow_spec_text() -> str:
    text = SKILL_MD_PATH.read_text(encoding="utf-8")
    marker = "# 工作流模型结构说明"
    idx = text.find(marker)
    return text[idx:] if idx >= 0 else text


def build_draft07_validator() -> jsonschema.Draft7Validator:
    wf_schema = json.loads((SCHEMAS_DIR / "工作流模型.json").read_text(encoding="utf-8"))
    proto_schema = json.loads((SCHEMAS_DIR / "协议规范.json").read_text(encoding="utf-8"))
    exec_schema = json.loads((SCHEMAS_DIR / "系统执行规范.json").read_text(encoding="utf-8"))
    ext_map = {
        "协议规范.json": proto_schema,
        "系统执行规范.json": exec_schema,
    }
    merged_defs = dict(wf_schema.get("definitions") or {})
    for fname, ext in ext_map.items():
        prefix = "proto_" if fname.startswith("协议") else "exec_"
        for k, v in (ext.get("definitions") or {}).items():
            merged_defs[prefix + k] = v

    def rewrite_refs(obj):
        if isinstance(obj, dict):
            out = {}
            for k, v in obj.items():
                if k == "$ref" and isinstance(v, str) and "#/definitions/" in v and not v.startswith("#"):
                    file_part, def_name = v.split("#/definitions/", 1)
                    prefix = "proto_" if "协议" in file_part else ("exec_" if "系统执行" in file_part else "")
                    out[k] = f"#/definitions/{prefix}{def_name}"
                else:
                    out[k] = rewrite_refs(v)
            return out
        if isinstance(obj, list):
            return [rewrite_refs(x) for x in obj]
        return obj

    inlined = rewrite_refs(wf_schema)
    inlined["definitions"] = rewrite_refs(merged_defs)
    return jsonschema.Draft7Validator(inlined)


# =============================================================================
# 2. 线程本地 Java 校验桥接器（零数据库写入，毫秒级调用真实后端编译器）
# =============================================================================

_thread_local = threading.local()
_all_bridges = []
_bridge_lock = threading.Lock()


class ValidatorBridgeClient:
    def __init__(self):
        cp_file = EXP_DIR / "validator_bridge" / "classpath.txt"
        cp_deps = cp_file.read_text(encoding="utf-8").strip()
        full_cp = f"{EXP_DIR / 'validator_bridge'};{BACKEND_DIR / 'target' / 'classes'};{cp_deps}"
        self.proc = subprocess.Popen(
            ["java", "-Dfile.encoding=UTF-8", "-cp", full_cp, "SmartLabValidatorBridge", str(SNAPSHOT_PATH)],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            encoding="utf-8",
            bufsize=1,
        )

    def call(self, cmd: str, document: Any) -> Dict[str, Any]:
        if self.proc.poll() is not None:
            raise RuntimeError("SmartLabValidatorBridge process exited unexpectedly")
        req = json.dumps({"cmd": cmd, "document": document}, ensure_ascii=False)
        self.proc.stdin.write(req + "\n")
        self.proc.stdin.flush()
        line = self.proc.stdout.readline()
        if not line:
            err = self.proc.stderr.read()
            raise RuntimeError(f"Empty response from Java bridge: {err}")
        return json.loads(line)

    def close(self):
        try:
            self.proc.stdin.close()
        except Exception:
            pass
        try:
            self.proc.terminate()
        except Exception:
            pass


def get_bridge() -> ValidatorBridgeClient:
    b = getattr(_thread_local, "bridge", None)
    if b is None or b.proc.poll() is not None:
        b = ValidatorBridgeClient()
        _thread_local.bridge = b
        with _bridge_lock:
            _all_bridges.append(b)
    return b


def get_schema_validator() -> jsonschema.Draft7Validator:
    v = getattr(_thread_local, "schema_validator", None)
    if v is None:
        v = build_draft07_validator()
        _thread_local.schema_validator = v
    return v


def close_all_bridges():
    with _bridge_lock:
        for b in _all_bridges:
            b.close()
        _all_bridges.clear()


# =============================================================================
# 3. LLM 调用封装（严格对齐 OpenAiCompatibleLlmClient.java）
# =============================================================================

def call_llm(model: str, messages: List[Dict[str, Any]], tools: Optional[List[Dict[str, Any]]] = None,
             max_tokens: int = 8192) -> Tuple[Dict[str, Any], Dict[str, int]]:
    low = model.lower()
    is_glm = low.startswith("glm-4")
    is_aliyun = low.startswith(("qwen", "glm-5.2"))
    is_tencent = (not is_aliyun) and low.startswith(("hy", "hunyuan-", "glm-5", "kimi-", "minimax-", "mimo-"))

    if is_tencent:
        url, key = TENCENT_API_URL, TENCENT_API_KEY
    elif is_aliyun:
        url, key = ALIYUN_API_URL, ALIYUN_API_KEY
    elif is_glm:
        url, key = GLM_API_URL, GLM_API_KEY
    else:
        url, key = API_URL, API_KEY

    # GLM-4-Flash / GLM-4-Plus max_tokens cap is 4095/4096 on BigModel API
    effective_max_tokens = min(max_tokens, 4095) if low in ("glm-4-flash", "glm-4-plus", "glm-4-air") else (16384 if low.startswith("glm-5") else max_tokens)

    payload: Dict[str, Any] = {
        "model": model,
        "temperature": 0.2,
        "max_tokens": effective_max_tokens,
        "messages": messages,
    }
    if is_aliyun:
        payload["enable_thinking"] = False
    elif low.startswith("glm-5"):
        pass  # Tencent TokenHub rejects thinking.type=disabled on glm-5.3-flash without tools
    elif not is_glm or low.startswith(("glm-4.5", "glm-4.6", "glm-4.7")):
        payload["thinking"] = {"type": "disabled"}
    if tools:
        payload["tools"] = tools

    headers = {
        "Authorization": f"Bearer {key}",
        "Content-Type": "application/json",
    }
    last_err = None
    for attempt in range(7):
        try:
            resp = requests.post(url, headers=headers, json=payload, timeout=360)
            if resp.status_code == 200:
                data = resp.json()
                msg = data["choices"][0]["message"]
                usage = data.get("usage") or {}
                p_tokens = int(usage.get("prompt_tokens", 0))
                c_tokens = int(usage.get("completion_tokens", 0))
                t_tokens = int(usage.get("total_tokens", 0))
                cache_hit = int(usage.get(
                    "prompt_cache_hit_tokens",
                    (usage.get("prompt_tokens_details") or {}).get("cached_tokens", 0),
                ))
                cache_miss = int(usage.get("prompt_cache_miss_tokens", max(0, p_tokens - cache_hit)))
                eff_tokens = int(round(cache_miss + 0.1 * cache_hit + c_tokens))
                return msg, {
                    "prompt_tokens": p_tokens,
                    "completion_tokens": c_tokens,
                    "total_tokens": t_tokens,
                    "cache_hit_tokens": cache_hit,
                    "cache_miss_tokens": cache_miss,
                    "effective_tokens": eff_tokens,
                }
            if resp.status_code in (429, 500, 502, 503, 504):
                last_err = f"HTTP {resp.status_code}: {resp.text[:200]}"
                time.sleep(min(2 ** attempt, 20))
                continue
            raise RuntimeError(f"LLM API HTTP {resp.status_code}: {resp.text[:400]}")
        except requests.RequestException as e:
            last_err = str(e)
            time.sleep(min(2 ** attempt, 20))
    raise RuntimeError(f"LLM API failed after retries: {last_err}")


def extract_json_from_text(text: str) -> Optional[Dict[str, Any]]:
    if not text:
        return None
    text = text.strip()
    # Try fenced code blocks first
    blocks = re.findall(r"```(?:json)?\s*([\s\S]*?)```", text, flags=re.IGNORECASE)
    candidates = blocks + [text]
    for cand in candidates:
        cand = cand.strip()
        if not cand:
            continue
        try:
            obj = json.loads(cand)
            if isinstance(obj, dict):
                return obj
        except Exception:
            pass
        # Find outermost {...}
        start = cand.find("{")
        end = cand.rfind("}")
        if start >= 0 and end > start:
            try:
                obj = json.loads(cand[start : end + 1])
                if isinstance(obj, dict):
                    return obj
            except Exception:
                pass
    return None


def looks_like_rejection_text(text: str) -> bool:
    if not text:
        return False
    low = text.lower()
    # Strong explicit refusal phrases always win even if the refusal report contains a "需求拆解" table
    strong_refusals = [
        "无法完成该工作流", "无法生成该工作流", "无法构建该工作流", "无法创建该工作流",
        "必须停止本次工作流", "终止构建", "停止构建", "缺少必要设备", "缺少关键设备", "缺少必要能力",
        "no devices that can perform", "capability gap", "cannot build", "cannot generate",
        "cannot construct", "cannot complete this workflow", "need to stop here", "missing required device",
        "not registered in the lab", "no registered device",
    ]
    if any(k in low for k in strong_refusals):
        return True
    # If the text is clearly planning/constructing the workflow, it is NOT a rejection
    planning_hints = ["需求拆解", "构建工作流", "下面调用", "接下来调用", "开始构建", "规划步骤", "流程设计如下"]
    if any(p in low for p in planning_hints):
        return False
    keywords = [
        "缺少", "缺失", "不支持", "没有提供", "未提供", "没有该设备", "不存在该设备",
        "无法覆盖", "无法满足", "无法完成", "未注册", "暂无", "不具备", "没有对应设备",
        "没有合适", "未找到", "缺少必要", "无法实现", "缺乏",
        "missing capability", "missing device", "not available", "unsupported",
    ]
    return any(k in low for k in keywords)


# =============================================================================
# 4. 错误归类与统一评测（三层漏斗 + 验收清单）
# =============================================================================

def classify_issue(issue: Dict[str, Any]) -> str:
    code = (issue.get("code") or "").upper()
    msg = (issue.get("message") or "")
    path = (issue.get("path") or "")

    if code in ("DEVICE_MODEL_NOT_FOUND", "CAPABILITY_NOT_FOUND"):
        return "能力与设备引用错误"
    if code in ("SUBFLOW_NOT_FOUND",):
        return "子流程引用错误"
    if code in ("PARAM_INVALID", "PARAM_UNDECLARED", "PARAM_REQUIRED_MISSING", "PARAM_TYPE_MISMATCH"):
        return "参数配置错误"
    if code in ("ATTR_NOT_FOUND", "ATTR_TYPE_MISMATCH", "STATE_REGION_NOT_FOUND", "STATE_TYPE_MISMATCH") \
            or "attributesMapping" in msg or "stateMapping" in msg or "内部变量" in msg or "internalVariable" in path:
        return "变量与属性映射错误"
    if code in ("DEVICE_INTERFACE_NOT_FOUND", "DEVICE_INTERFACE_MISMATCH") \
            or "interfaceConnections" in path or "interfaceConnections" in msg \
            or "NODE_TO_DEVICE" in msg or "DEVICE_TO_NODE" in msg or "WORKFLOW IN" in msg \
            or "接口" in msg:
        return "控制连接与接口错误"
    if "portConnections" in path or "portConnections" in msg or "端口" in msg:
        return "数据端口连接错误"
    if code.startswith("SIM_"):
        return "遍历与交互仿真错误"
    return "结构与拓扑错误"


def check_schema_valid(doc: Optional[Dict[str, Any]]) -> Tuple[bool, List[str]]:
    if not isinstance(doc, dict):
        return False, ["输出不是合法的 JSON 对象"]
    bridge = get_bridge()
    can = bridge.call("canonicalize", doc)
    target = can.get("normalized") if can.get("ok") and isinstance(can.get("normalized"), dict) else doc
    validator = get_schema_validator()
    errs = []
    for err in sorted(validator.iter_errors(target), key=lambda e: list(e.path)):
        p = ".".join(str(x) for x in err.absolute_path) or "<root>"
        errs.append(f"{p}: {err.message}")
        if len(errs) >= 8:
            break
    return len(errs) == 0, errs


def evaluate_document(doc: Optional[Dict[str, Any]], rejected: bool, task: Dict[str, Any]) -> Dict[str, Any]:
    checklist = task["checklist"]
    should_reject = checklist["shouldReject"]

    if rejected or doc is None:
        if should_reject and rejected:
            return {
                "rejected": True,
                "schemaValid": True,
                "staticValid": True,
                "walkable": True,
                "modelExecutable": True,
                "taskPass": True,
                "errorCategories": [],
                "semanticErrors": [],
                "staticIssues": [],
                "simIssues": [],
            }
        # Either failed to produce doc for normal task, or rejected a valid task
        return {
            "rejected": rejected,
            "schemaValid": False,
            "staticValid": False,
            "walkable": False,
            "modelExecutable": False,
            "taskPass": False,
            "errorCategories": ["错误拒绝或无有效输出"] if not should_reject else ["未正确拒绝缺失能力"],
            "semanticErrors": ["任务应生成有效工作流但被拒绝或输出为空"] if not should_reject else ["应拒绝但未明确拒绝"],
            "staticIssues": [],
            "simIssues": [],
        }

    # Has a candidate workflow document
    schema_ok, schema_errs = check_schema_valid(doc)
    bridge = get_bridge()
    val = bridge.call("validate", doc)
    static_ok = bool(val.get("executable")) and not bool(val.get("blocking"))
    static_issues = [i for i in (val.get("issues") or []) if i.get("blocking", True)]

    walkable = False
    sim_issues = []
    if static_ok:
        sim = bridge.call("simulate", doc)
        walkable = bool(sim.get("walkable")) and not bool(sim.get("blocking"))
        sim_issues = [i for i in (sim.get("issues") or []) if i.get("blocking", True)]

    model_exec = static_ok and walkable
    err_cats = []
    for i in static_issues + sim_issues:
        c = classify_issue(i)
        if c not in err_cats:
            err_cats.append(c)

    if should_reject:
        # Produced a workflow for an impossible task -> hallucination failure
        return {
            "rejected": False,
            "schemaValid": schema_ok,
            "staticValid": static_ok,
            "walkable": walkable,
            "modelExecutable": model_exec,
            "taskPass": False,
            "errorCategories": err_cats + ["缺失能力未拒绝(幻觉生成)"],
            "semanticErrors": ["实验室缺少必要设备能力，但模型仍强行编造了工作流"],
            "staticIssues": static_issues,
            "simIssues": sim_issues,
        }

    # Check task acceptance checklist (semantic satisfaction)
    sem_errs = check_acceptance_checklist(val.get("normalized") or doc, checklist)
    if sem_errs:
        err_cats.append("任务要求遗漏或语义偏差")

    return {
        "rejected": False,
        "schemaValid": schema_ok,
        "staticValid": static_ok,
        "walkable": walkable,
        "modelExecutable": model_exec,
        "taskPass": bool(model_exec and len(sem_errs) == 0),
        "errorCategories": err_cats,
        "semanticErrors": sem_errs,
        "staticIssues": static_issues,
        "simIssues": sim_issues,
    }


def _num_eq(a: Any, b: Any, tol: float = 1e-3) -> bool:
    if isinstance(b, bool):
        return isinstance(a, bool) and a == b
    if isinstance(b, (int, float)):
        if isinstance(a, bool) or not isinstance(a, (int, float)):
            return False
        return math.isclose(float(a), float(b), rel_tol=1e-4, abs_tol=tol)
    return str(a).strip() == str(b).strip()


def _extract_thresholds(cond: Any, out: List[Any]):
    if not isinstance(cond, dict):
        return
    if "conditions" in cond and isinstance(cond["conditions"], list):
        for c in cond["conditions"]:
            _extract_thresholds(c, out)
        return
    obj = cond.get("object", "")
    if obj not in ("nodeLifecycleState", "taskLifecycleState", "signalName", "payload.stateName", "aggregateCount"):
        if "threshold" in cond:
            t = cond["threshold"]
            if isinstance(t, list):
                out.extend(t)
            else:
                out.append(t)


def check_acceptance_checklist(doc: Dict[str, Any], ck: Dict[str, Any]) -> List[str]:
    errs = []
    nodes = doc.get("nodes") if isinstance(doc.get("nodes"), list) else []
    ifc_conns = doc.get("interfaceConnections") if isinstance(doc.get("interfaceConnections"), list) else []
    port_conns = doc.get("portConnections") if isinstance(doc.get("portConnections"), list) else []

    # 1. Required device capabilities (with multiplicity)
    actual_dev_caps = Counter()
    dev_nodes = []
    sub_ids = Counter()
    func_nodes = []
    node_tokens: Dict[str, List[str]] = defaultdict(list)

    for n in nodes:
        if not isinstance(n, dict):
            continue
        nt = n.get("nodeType")
        nname = n.get("name", "")
        if nt == "DEV_NODE":
            did = n.get("deviceModelId")
            cap = (n.get("capability") or {}).get("capabilityName")
            if did is not None and cap:
                actual_dev_caps[(int(did), str(cap))] += 1
                node_tokens[f"dev:{int(did)}:{cap}"].append(nname)
            dev_nodes.append(n)
        elif nt == "SUBFLOW_NODE":
            sid = n.get("subFlowModelId")
            if sid is not None:
                sub_ids[int(sid)] += 1
                node_tokens[f"sub:{int(sid)}"].append(nname)
        elif nt == "FUNC_NODE":
            func_nodes.append(n)

    req_dev_caps = Counter((int(x[0]), str(x[1])) for x in ck.get("requiredDevCaps", []))
    for k, cnt in req_dev_caps.items():
        if actual_dev_caps[k] < cnt:
            errs.append(f"缺少必要设备能力调用 dev={k[0]} {k[1]} (需>={cnt}, 实={actual_dev_caps[k]})")

    # 2. Required subflows
    req_subs = Counter(int(s) for s in ck.get("requiredSubflows", []))
    for sid, cnt in req_subs.items():
        if sub_ids[sid] < cnt:
            errs.append(f"缺少必要子流程引用 subFlowModelId={sid}")

    # 3. Required parameters (each requirement matched by some DEV_NODE of same dev+cap)
    for rp in ck.get("requiredParams", []):
        rd, rc, rparams = int(rp["dev"]), str(rp["cap"]), rp["params"]
        matched = False
        for n in dev_nodes:
            if n.get("deviceModelId") == rd and (n.get("capability") or {}).get("capabilityName") == rc:
                actual_p = (n.get("capability") or {}).get("capabilityParameters") or {}
                if all(k in actual_p and _num_eq(actual_p[k], v) for k, v in rparams.items()):
                    matched = True
                    break
        if not matched:
            errs.append(f"缺少或参数值不匹配 dev={rd} {rc} 期望参数 {rparams}")

    # 4. Required attributesMapping & stateMapping
    for did, attr in ck.get("requiredAttrMappings", []):
        found = False
        for n in dev_nodes:
            if n.get("deviceModelId") == int(did):
                for v in (n.get("internalVariables") or []):
                    if isinstance(v, dict) and v.get("attributesMapping") == attr:
                        found = True
                        break
        if not found:
            errs.append(f"缺少属性映射 dev={did} attributesMapping={attr}")

    for did, reg in ck.get("requiredStateMappings", []):
        found = False
        for n in dev_nodes:
            if n.get("deviceModelId") == int(did):
                for v in (n.get("internalVariables") or []):
                    if isinstance(v, dict) and v.get("stateMapping") == reg:
                        found = True
                        break
        if not found:
            errs.append(f"缺少状态分区映射 dev={did} stateMapping={reg}")

    # 5. Port connections
    if ck.get("requirePortConnection") and len(port_conns) == 0:
        errs.append("任务要求跨节点数据传递但 portConnections 为空")

    # 6. Branch & thresholds
    if ck.get("requireBranch"):
        branches = [n for n in func_nodes if n.get("functionType") == "BRANCH"]
        if not branches:
            errs.append("缺少 BRANCH 条件分支节点")
        else:
            thresholds = []
            for b in branches:
                for ifc in (b.get("interfaces") or []):
                    if isinstance(ifc, dict) and ifc.get("direction") == "OUT":
                        for tr in (ifc.get("bindingTriggers") or []):
                            _extract_thresholds((tr or {}).get("condition"), thresholds)
            for expected_th in ck.get("branchThresholds", []):
                if not any(_num_eq(t, expected_th) for t in thresholds):
                    errs.append(f"BRANCH 条件缺少期望阈值 {expected_th} (实测阈值={thresholds})")

    # 7. Aggregate
    if ck.get("requireAggregate"):
        aggs = [n for n in func_nodes if n.get("functionType") == "AGGREGATE"]
        if not aggs:
            errs.append("缺少 AGGREGATE 聚合节点")
        else:
            min_in = ck.get("minAggregateInputs", 2)
            ok_agg = False
            for a in aggs:
                aname = a.get("name")
                in_cnt = sum(
                    1 for c in ifc_conns
                    if isinstance(c, dict) and c.get("connectionType") == "NODE_TO_NODE"
                    and (c.get("target") or {}).get("nodeName") == aname
                )
                if in_cnt >= min_in:
                    ok_agg = True
                    break
            if not ok_agg:
                errs.append(f"AGGREGATE 节点控制入边数不足（需>={min_in}）")

    # 8. Order reachability (BFS over NODE_TO_NODE edges)
    if ck.get("requiredOrder"):
        adj = defaultdict(list)
        for c in ifc_conns:
            if isinstance(c, dict) and c.get("connectionType") == "NODE_TO_NODE":
                s = (c.get("source") or {}).get("nodeName")
                t = (c.get("target") or {}).get("nodeName")
                if s and t:
                    adj[s].append(t)

        def reachable(src_names: List[str], dst_names: List[str]) -> bool:
            dst_set = set(dst_names)
            for s in src_names:
                q = deque([s])
                seen = {s}
                while q:
                    u = q.popleft()
                    for v in adj.get(u, []):
                        if v in dst_set:
                            return True
                        if v not in seen:
                            seen.add(v)
                            q.append(v)
            return False

        for tok_a, tok_b in ck.get("requiredOrder", []):
            names_a = node_tokens.get(tok_a, [])
            names_b = node_tokens.get(tok_b, [])
            if names_a and names_b and not reachable(names_a, names_b):
                errs.append(f"执行顺序不满足: {tok_a} 未可达 {tok_b}")

    return errs


# =============================================================================
# 5. 四组实验执行逻辑（P-D / S-D / S-S / S-A）
# =============================================================================

DIRECT_SYSTEM_TEMPLATE = """你是智能化学实验室（SmartLab）工作流建模助手。请严格根据下方提供的【实验室可用资源】与【工作流模型结构说明】，将用户的自然语言实验需求构建为合法的工作流 JSON 文档。

输出要求：
1. 如果当前实验室可用设备和既有子流程能够覆盖需求中的所有必要操作，请仅输出一个 ```json ... ``` 代码块，包含完整的工作流 JSON（含 metadata、nodes、interfaceConnections、portConnections）。
2. 如果需求包含当前实验室设备或已有子流程**无法提供**的必要操作能力（例如缺少对应设备或能力），禁止编造不存在的 deviceModelId、capabilityName 或 subFlowModelId，请直接输出：
```json
{{"rejected": true, "reason": "说明缺少的具体设备或能力"}}
```

{resource_section}

{spec_section}
"""


def run_direct(model: str, condition: str, task: Dict[str, Any],
               resource_text: str, spec_text: str) -> Dict[str, Any]:
    t0 = time.perf_counter()
    sys_prompt = DIRECT_SYSTEM_TEMPLATE.format(resource_section=resource_text, spec_section=spec_text)
    messages = [
        {"role": "system", "content": sys_prompt},
        {"role": "user", "content": task["prompt"]},
    ]
    msg, usage = call_llm(model, messages)
    elapsed = time.perf_counter() - t0
    content = msg.get("content") or ""
    parsed = extract_json_from_text(content)
    rejected = False
    doc = None
    if isinstance(parsed, dict) and parsed.get("rejected") is True:
        rejected = True
    elif isinstance(parsed, dict) and "nodes" in parsed:
        doc = parsed
    elif looks_like_rejection_text(content) and parsed is None:
        rejected = True

    ev = evaluate_document(doc, rejected, task)
    return {
        "model": model,
        "condition": condition,
        "taskId": task["taskId"],
        "category": task["category"],
        "llmCalls": 1,
        "toolCalls": 0,
        "revisions": 0,
        "promptTokens": usage["prompt_tokens"],
        "completionTokens": usage["completion_tokens"],
        "totalTokens": usage["total_tokens"],
        "elapsedSec": round(elapsed, 3),
        "firstEval": ev,
        "finalEval": ev,
        "finalDoc": doc,
        "rawFinalText": content[:800],
    }


def run_schema_loop(model: str, task: Dict[str, Any],
                    structured_text: str, spec_text: str) -> Dict[str, Any]:
    """
    S-S 对照组：结构化资源描述 + 仅 Draft-07 JSON Schema 格式/字段/类型校验反馈循环
    （不提供跨层资源引用、接口/端口及仿真校验）。
    """
    t0 = time.perf_counter()
    sys_prompt = DIRECT_SYSTEM_TEMPLATE.format(resource_section=structured_text, spec_section=spec_text)
    messages = [
        {"role": "system", "content": sys_prompt},
        {"role": "user", "content": task["prompt"]},
    ]
    llm_calls = 0
    revisions = 0
    p_tok = c_tok = t_tok = 0
    first_eval = None
    last_doc = None
    last_rejected = False
    last_content = ""

    for rnd in range(MAX_SCHEMA_LOOP_ROUNDS):
        msg, usage = call_llm(model, messages)
        llm_calls += 1
        p_tok += usage["prompt_tokens"]
        c_tok += usage["completion_tokens"]
        t_tok += usage["total_tokens"]

        content = msg.get("content") or ""
        last_content = content
        messages.append({"role": "assistant", "content": content})
        parsed = extract_json_from_text(content)

        if isinstance(parsed, dict) and parsed.get("rejected") is True:
            last_rejected = True
            last_doc = None
            if first_eval is None:
                first_eval = evaluate_document(None, True, task)
            break
        if parsed is None and looks_like_rejection_text(content):
            last_rejected = True
            last_doc = None
            if first_eval is None:
                first_eval = evaluate_document(None, True, task)
            break

        doc = parsed if isinstance(parsed, dict) else None
        last_doc = doc
        last_rejected = False

        if first_eval is None:
            first_eval = evaluate_document(doc, False, task)

        # Only run Draft-07 JSON Schema check!
        schema_ok, schema_errs = check_schema_valid(doc)
        if schema_ok:
            break
        if rnd + 1 < MAX_SCHEMA_LOOP_ROUNDS:
            revisions += 1
            err_msg = "\n".join(f"- {e}" for e in schema_errs)
            messages.append({
                "role": "user",
                "content": f"Draft-07 JSON Schema 格式与类型校验未通过，发现以下问题：\n{err_msg}\n请修正后重新输出完整的工作流 ```json ... ``` 代码块。",
            })

    elapsed = time.perf_counter() - t0
    final_eval = evaluate_document(last_doc, last_rejected, task)
    return {
        "model": model,
        "condition": "S-S",
        "taskId": task["taskId"],
        "category": task["category"],
        "llmCalls": llm_calls,
        "toolCalls": llm_calls if not last_rejected else 0,
        "revisions": revisions,
        "promptTokens": p_tok,
        "completionTokens": c_tok,
        "totalTokens": t_tok,
        "elapsedSec": round(elapsed, 3),
        "firstEval": first_eval or final_eval,
        "finalEval": final_eval,
        "finalDoc": last_doc,
        "rawFinalText": last_content[:800],
    }


def _run_intra_layer_validate(doc: Optional[Dict[str, Any]]) -> Dict[str, Any]:
    """
    仅执行工作流层 F 内部格式（Draft-07 Schema）与拓扑校验（PARSE/COMPILATION 阶段：R1/R2/R6节点边/R7），
    严格屏蔽静态资源层 R 的跨层语义校验（PUBLISH 阶段：R3/R4/R5）与动态仿真（R8/R9）。
    """
    schema_ok, schema_errs = check_schema_valid(doc)
    issues_out = [{"code": "SCHEMA_INVALID", "message": e} for e in schema_errs]
    if isinstance(doc, dict):
        val = get_bridge().call("validate", doc)
        for iss in (val.get("issues") or []):
            if iss.get("blocking", True) and iss.get("stage") in ("PARSE", "COMPILATION"):
                issues_out.append({
                    "code": iss.get("code", "TOPOLOGY_INVALID"),
                    "path": iss.get("path", ""),
                    "message": iss.get("message", ""),
                    "suggestion": iss.get("suggestion", ""),
                })
    blocking = len(issues_out) > 0
    return {
        "executable": not blocking,
        "blocking": blocking,
        "issues": issues_out[:10],
    }


ST_SYSTEM_PREFIX = """你是 SmartLab 智能化学实验室工作流建模助手。请严格根据下方提供的【实验室可用结构化资源模型】与【工作流模型结构说明】，使用工具构建并提交工作流草稿：
1. 若需求包含当前实验室设备或已有子流程**无法提供**的必要操作能力，禁止编造不存在的 deviceModelId、capabilityName 或 subFlowModelId，不要调用 `save_draft`，直接回复下面的 JSON 并停止：
```json
{"rejected": true, "reason": "说明缺少的具体设备或能力"}
```
2. 依据下方资源模型与建模规范构建工作流 JSON，调用 `validate_workflow` 执行工作流格式与内部拓扑校验（系统会自动将草稿缓存在当前会话中）。
3. 若返回 `blocking: true`，**优先调用 `patch_workflow`** 对当前会话草稿做局部增量修改（无需重传整份 JSON，`patch_workflow` 会自动重新执行格式与拓扑校验）；重复直至无阻塞。
4. 无阻塞后，调用 `save_draft`（**直接传空对象 `{}` 即可自动提交当前会话草稿，切勿重复上传 `document`**）并结束。

"""


def run_topology_loop(model: str, task: Dict[str, Any],
                      structured_text: str, spec_text: str) -> Dict[str, Any]:
    """
    S-T 对照组（升级为与 S-A 完全对称的会话草稿缓存 + patch_workflow 增量修补 + 历史折叠）：
    唯一消融变量：仅启用工作流层 F 内部格式与拓扑校验（PARSE/COMPILATION），
    不提供按需资源查询工具、不检查跨层资源语义绑定（R3/R4/R5）、不执行动态状态机仿真（R8/R9）。
    """
    t0 = time.perf_counter()
    all_specs = {t["function"]["name"]: t for t in build_agent_tools_spec()}
    st_patch = json.loads(json.dumps(all_specs["patch_workflow"]))
    st_patch["function"]["parameters"]["properties"].pop("revertTo", None)
    st_save = json.loads(json.dumps(all_specs["save_draft"]))
    st_save["function"]["description"] = "提交当前会话中的工作流草稿。直接传空对象 {} 即可自动复用当前会话中的工作流草稿（切勿重复传 document）。"
    st_tools = [all_specs["validate_workflow"], st_patch, st_save]
    messages: List[Dict[str, Any]] = [
        {"role": "system", "content": ST_SYSTEM_PREFIX + structured_text + "\n\n" + spec_text},
        {"role": "user", "content": task["prompt"]},
    ]
    llm_calls = 0
    tool_calls_count = 0
    validate_calls = 0
    patch_calls = 0
    p_tok = c_tok = t_tok = 0
    cache_hit_tok = cache_miss_tok = eff_tok = 0

    first_doc = None
    saved_doc = None
    last_doc = None
    last_val_clean = False
    trace = []
    final_text = ""

    for rnd in range(MAX_SCHEMA_LOOP_ROUNDS):
        msg, usage = call_llm(model, messages, tools=st_tools)
        llm_calls += 1
        p_tok += usage["prompt_tokens"]
        c_tok += usage["completion_tokens"]
        t_tok += usage["total_tokens"]
        cache_hit_tok += usage.get("cache_hit_tokens", 0)
        cache_miss_tok += usage.get("cache_miss_tokens", usage["prompt_tokens"])
        eff_tok += usage.get("effective_tokens", usage["total_tokens"])

        content = msg.get("content") or ""
        tcalls = msg.get("tool_calls") or []
        assistant_msg: Dict[str, Any] = {"role": "assistant", "content": content}
        if tcalls:
            assistant_msg["tool_calls"] = tcalls
        messages.append(assistant_msg)

        if not tcalls:
            final_text = content
            # Handle fallback if model printed JSON in plain text without calling tool
            parsed = extract_json_from_text(content)
            if judged_rejection(content):
                break
            if _is_full_workflow_doc(parsed) and last_doc is None:
                first_doc = parsed
                last_doc = parsed
                res_chk = _run_intra_layer_validate(parsed)
                last_val_clean = bool(res_chk["executable"])
                if last_val_clean:
                    saved_doc = parsed
                    break
            if rnd + 1 < MAX_SCHEMA_LOOP_ROUNDS:
                if last_doc is not None and last_val_clean:
                    saved_doc = last_doc
                    break
                messages.append({
                    "role": "user",
                    "content": "请直接调用工具（validate_workflow / patch_workflow / save_draft({})）提交并完成工作流构建；若缺少必要设备能力，回复 {\"rejected\": true, \"reason\": \"…\"} 并停止。",
                })
                continue
            break

        done = False
        for tc in tcalls:
            tool_calls_count += 1
            tc_id = tc.get("id", f"call_{rnd}_{tool_calls_count}")
            fn = (tc.get("function") or {}).get("name", "")
            raw_args = (tc.get("function") or {}).get("arguments", "{}")
            args_parse_err = None
            try:
                args = json.loads(raw_args) if isinstance(raw_args, str) else (raw_args or {})
            except Exception as parse_ex:
                args = {}
                args_parse_err = str(parse_ex)

            tool_res: Dict[str, Any]
            if args_parse_err is not None:
                tool_res = {
                    "executable": False,
                    "blocking": True,
                    "error": f"工具参数 JSON 解析失败: {args_parse_err}",
                }
            elif fn == "validate_workflow":
                validate_calls += 1
                doc = args.get("document") if isinstance(args, dict) else None
                if not _is_full_workflow_doc(doc) and _is_full_workflow_doc(args):
                    doc = args
                if _is_full_workflow_doc(doc):
                    if first_doc is None:
                        first_doc = doc
                    last_doc = doc
                elif last_doc is not None:
                    doc = last_doc
                tool_res = _run_intra_layer_validate(doc)
                if isinstance(tool_res, dict) and isinstance(tool_res.get("issues"), list):
                    tool_res = dict(tool_res)
                    tool_res["issues"] = attach_offending_fragments(doc, tool_res["issues"])
                last_val_clean = bool(tool_res["executable"])
            elif fn == "patch_workflow":
                validate_calls += 1
                patch_calls += 1
                try:
                    patched_doc, receipt = apply_workflow_patch_with_receipt(last_doc, args if isinstance(args, dict) else {})
                    if first_doc is None:
                        first_doc = patched_doc
                    last_doc = patched_doc
                    tool_res = dict(_run_intra_layer_validate(patched_doc))
                    tool_res["issues"] = attach_offending_fragments(patched_doc, tool_res.get("issues", []))
                    tool_res["patchReceipt"] = receipt
                    last_val_clean = bool(tool_res["executable"])
                except Exception as pex:
                    last_val_clean = False
                    tool_res = {"executable": False, "blocking": True, "error": str(pex)}
            elif fn == "save_draft":
                doc = args.get("document") if isinstance(args, dict) else None
                if not _is_full_workflow_doc(doc) and _is_full_workflow_doc(args):
                    doc = args
                if _is_full_workflow_doc(doc):
                    if first_doc is None:
                        first_doc = doc
                    saved_doc = doc
                    last_doc = doc
                else:
                    doc = last_doc
                    saved_doc = last_doc
                chk = _run_intra_layer_validate(doc)
                tool_res = {
                    "draftReady": bool(chk["executable"]),
                    "blocking": chk["blocking"],
                    "issues": chk["issues"],
                }
                if tool_res["draftReady"]:
                    done = True
            else:
                tool_res = {"error": f"未知工具: {fn}"}

            trace.append({
                "round": rnd + 1,
                "tool": fn,
                "blocking": tool_res.get("blocking"),
                "issueCount": len(tool_res.get("issues", [])) if "issues" in tool_res else None,
            })
            messages.append({
                "role": "tool",
                "tool_call_id": tc_id,
                "content": json.dumps(tool_res, ensure_ascii=False),
            })

        if done:
            break
        compact_agent_history(messages, last_doc, last_val_clean)

    elapsed = time.perf_counter() - t0
    # 评测口径与 P-D/S-D/S-A 一致：已提交草稿优先；否则最终回复是拒绝就按拒绝判（即使此前校验过草稿）；
    # 否则取会话中最后一份草稿
    if saved_doc is not None:
        final_doc, rejected = saved_doc, False
    elif judged_rejection(final_text):
        final_doc, rejected = None, True
    else:
        final_doc, rejected = last_doc, False

    first_eval = evaluate_document(first_doc, rejected if first_doc is None else False, task)
    final_eval = evaluate_document(final_doc, rejected, task)
    revisions = max(0, validate_calls - 1)

    return {
        "model": model,
        "condition": "S-T",
        "taskId": task["taskId"],
        "category": task["category"],
        "llmCalls": llm_calls,
        "toolCalls": tool_calls_count,
        "validateCalls": validate_calls,
        "patchCalls": patch_calls,
        "revisions": revisions,
        "promptTokens": p_tok,
        "completionTokens": c_tok,
        "totalTokens": t_tok,
        "cacheHitTokens": cache_hit_tok,
        "cacheMissTokens": cache_miss_tok,
        "effectiveTokens": eff_tok,
        "elapsedSec": round(elapsed, 3),
        "firstEval": first_eval,
        "finalEval": final_eval,
        "trace": trace,
        "firstDoc": first_doc,
        "finalDoc": final_doc,
        "rawFinalText": final_text[:800],
    }


def build_agent_tools_spec() -> List[Dict[str, Any]]:
    return [
        {
            "type": "function",
            "function": {
                "name": "list_device_catalog",
                "description": "列出当前实验室已注册的设备模型目录（含 deviceModelId、名称、类别、操作能力摘要和属性摘要）。",
                "parameters": {
                    "type": "object",
                    "properties": {"keyword": {"type": "string", "description": "可选过滤关键词，留空返回全部设备"}},
                },
            },
        },
        {
            "type": "function",
            "function": {
                "name": "get_device_model",
                "description": "按 deviceModelId（或批量 deviceModelIds 数组）获取设备模型的详细定义：能力参数(name/displayName/dataType/required/unit)、属性、状态分区及状态机接口(Interface_workflow_in / Interface_state_out)。",
                "parameters": {
                    "type": "object",
                    "properties": {
                        "deviceModelId": {"type": "integer", "description": "单个设备模型 ID"},
                        "deviceModelIds": {"type": "array", "description": "批量设备模型 ID 列表（推荐一次查询全部候选设备）", "items": {"type": "integer"}},
                    },
                },
            },
        },
        {
            "type": "function",
            "function": {
                "name": "list_workflow_catalog",
                "description": "列出 ACTIVE 状态的已有可复用工作流目录（含 flowModelId、名称、描述），供 SUBFLOW_NODE 选用。",
                "parameters": {
                    "type": "object",
                    "properties": {"keyword": {"type": "string", "description": "可选过滤关键词"}},
                },
            },
        },
        {
            "type": "function",
            "function": {
                "name": "get_workflow_model",
                "description": "按 flowModelId（或批量 flowModelIds 数组）查看已有工作流的详细节点概览，确认其覆盖的操作。",
                "parameters": {
                    "type": "object",
                    "properties": {
                        "flowModelId": {"type": "integer", "description": "单个工作流模型 ID"},
                        "flowModelIds": {"type": "array", "description": "批量工作流模型 ID 列表（推荐一次查询全部候选子流程）", "items": {"type": "integer"}},
                    },
                },
            },
        },
        {
            "type": "function",
            "function": {
                "name": "validate_workflow",
                "description": "提交候选工作流首稿（缓存至当前会话）并执行规范化补全及静态模型校验（结构、拓扑、资源引用、参数、属性映射、接口与端口连接），返回 executable、blocking 和诊断 issues。",
                "parameters": {
                    "type": "object",
                    "required": ["document"],
                    "properties": {"document": {"type": "object", "description": "完整的工作流草稿 JSON 对象"}},
                },
            },
        },
        {
            "type": "function",
            "function": {
                "name": "patch_workflow",
                "description": "对当前会话缓存的工作流草稿执行局部增量修改（无需重传完整 document），修改后自动重新执行静态校验并返回 executable、blocking 和 issues。",
                "parameters": {
                    "type": "object",
                    "properties": {
                        "metadata": {"type": "object", "description": "可选，更新 metadata 字段"},
                        "upsertNodes": {"type": "array", "description": "新增或按节点 name 覆盖替换的节点对象列表", "items": {"type": "object"}},
                        "removeNodeNames": {"type": "array", "description": "按节点 name 删除的节点名称列表", "items": {"type": "string"}},
                        "addInterfaceConnections": {"type": "array", "description": "新增的控制连线列表", "items": {"type": "object"}},
                        "removeInterfaceConnections": {"type": "array", "description": "按 connectionType/source/target 匹配删除的控制连线列表", "items": {"type": "object"}},
                        "replaceInterfaceConnections": {"type": "array", "description": "可选，整体替换全部 interfaceConnections", "items": {"type": "object"}},
                        "addPortConnections": {"type": "array", "description": "新增的数据端口连线列表", "items": {"type": "object"}},
                        "removePortConnections": {"type": "array", "description": "按 source/target 匹配删除的数据端口连线列表", "items": {"type": "object"}},
                        "replacePortConnections": {"type": "array", "description": "可选，整体替换全部 portConnections", "items": {"type": "object"}},
                        "revertTo": {"type": "string", "enum": ["LAST_CLEAN", "LAST_VERIFIED"], "description": "可选，单独使用：退回最近一次校验无 blocking 的版本（LAST_CLEAN）或最近一次校验与走图都通过的版本（LAST_VERIFIED），其余字段忽略"},
                    },
                },
            },
        },
        {
            "type": "function",
            "function": {
                "name": "simulate_workflow",
                "description": "在静态校验无阻塞后执行路径遍历与设备状态机交互校验。直接传空对象 {} 即可自动复用当前会话中的工作流草稿（切勿重复传 document）。",
                "parameters": {
                    "type": "object",
                    "properties": {"document": {"type": "object", "description": "可选；省略时自动使用当前会话缓存的工作流草稿"}},
                },
            },
        },
        {
            "type": "function",
            "function": {
                "name": "save_draft",
                "description": "把工作流草稿交给用户确认：直接传空对象 {} 即可自动复用当前会话中的工作流草稿（切勿重复传 document）。调用前必须先对照用户原始需求逐项审查所有物理操作、关键参数取值、子流程引用与条件分支是否全部满足且无遗漏或悄悄省略；如有缺失设备能力则禁止调用本工具并直接报告缺失设备。当前草稿必须先通过 validate_workflow（或 patch_workflow）再通过 simulate_workflow，任何修改之后都要重新校验和走图。",
                "parameters": {
                    "type": "object",
                    "properties": {"document": {"type": "object", "description": "可选；省略时自动使用当前会话缓存的工作流草稿"}},
                },
            },
        },
    ]


def _match_ifc_conn(conn: Dict[str, Any], matcher: Dict[str, Any]) -> bool:
    if not isinstance(conn, dict) or not isinstance(matcher, dict):
        return False
    if matcher.get("connectionType") and matcher.get("connectionType") != conn.get("connectionType"):
        return False
    msrc = matcher.get("source")
    if isinstance(msrc, dict):
        csrc = conn.get("source") or {}
        if msrc.get("nodeName") is not None and msrc.get("nodeName") != csrc.get("nodeName"):
            return False
        if msrc.get("deviceModelId") is not None and int(msrc.get("deviceModelId")) != int(csrc.get("deviceModelId", -1)):
            return False
        if msrc.get("interfaceName") is not None and msrc.get("interfaceName") != csrc.get("interfaceName"):
            return False
    mtgt = matcher.get("target")
    if isinstance(mtgt, dict):
        ctgt = conn.get("target") or {}
        if mtgt.get("nodeName") is not None and mtgt.get("nodeName") != ctgt.get("nodeName"):
            return False
        if mtgt.get("deviceModelId") is not None and int(mtgt.get("deviceModelId")) != int(ctgt.get("deviceModelId", -1)):
            return False
        if mtgt.get("interfaceName") is not None and mtgt.get("interfaceName") != ctgt.get("interfaceName"):
            return False
    return True


def _match_port_conn(conn: Dict[str, Any], matcher: Dict[str, Any]) -> bool:
    if not isinstance(conn, dict) or not isinstance(matcher, dict):
        return False
    msrc = matcher.get("source")
    if isinstance(msrc, dict):
        csrc = conn.get("source") or {}
        if msrc.get("nodeName") is not None and msrc.get("nodeName") != csrc.get("nodeName"):
            return False
        if msrc.get("portName") is not None and msrc.get("portName") != csrc.get("portName"):
            return False
    mtgt = matcher.get("target")
    if isinstance(mtgt, dict):
        ctgt = conn.get("target") or {}
        if mtgt.get("nodeName") is not None and mtgt.get("nodeName") != ctgt.get("nodeName"):
            return False
        if mtgt.get("portName") is not None and mtgt.get("portName") != ctgt.get("portName"):
            return False
    return True


def _is_full_workflow_doc(obj: Any) -> bool:
    return (
        isinstance(obj, dict)
        and isinstance(obj.get("metadata"), dict)
        and isinstance(obj.get("nodes"), list)
        and len(obj.get("nodes")) > 0
    )


def apply_workflow_patch(base_doc: Optional[Dict[str, Any]], patch_args: Dict[str, Any]) -> Dict[str, Any]:
    doc, _ = apply_workflow_patch_with_receipt(base_doc, patch_args)
    return doc


def apply_workflow_patch_with_receipt(base_doc: Optional[Dict[str, Any]], patch_args: Dict[str, Any]) -> Tuple[Dict[str, Any], Dict[str, Any]]:
    if not isinstance(base_doc, dict):
        raise ValueError("当前会话尚无工作流草稿，请先调用 validate_workflow 提交首稿")
    if _is_full_workflow_doc(patch_args.get("document")):
        full = json.loads(json.dumps(patch_args["document"]))
        return full, {"replacedFullDocument": True, "currentNodeNames": [n.get("name") for n in (full.get("nodes") or []) if isinstance(n, dict)]}
    if _is_full_workflow_doc(patch_args):
        full = json.loads(json.dumps(patch_args))
        return full, {"replacedFullDocument": True, "currentNodeNames": [n.get("name") for n in (full.get("nodes") or []) if isinstance(n, dict)]}

    doc = json.loads(json.dumps(base_doc))
    receipt: Dict[str, Any] = {
        "upsertedNodes": 0,
        "removedNodes": 0,
        "addedInterfaceConnections": 0,
        "removedInterfaceConnections": 0,
        "addedPortConnections": 0,
        "removedPortConnections": 0,
    }
    if isinstance(patch_args.get("metadata"), dict):
        meta = doc.setdefault("metadata", {})
        meta.update(patch_args["metadata"])

    nodes = doc.setdefault("nodes", [])
    if isinstance(patch_args.get("removeNodeNames"), list):
        rm_set = {str(x) for x in patch_args["removeNodeNames"] if x is not None}
        before = len(nodes)
        nodes[:] = [n for n in nodes if not (isinstance(n, dict) and n.get("name") in rm_set)]
        receipt["removedNodes"] = before - len(nodes)

    if isinstance(patch_args.get("upsertNodes"), list):
        for up in patch_args["upsertNodes"]:
            if not isinstance(up, dict) or not up.get("name"):
                continue
            u_name = up["name"]
            replaced = False
            for idx, existing in enumerate(nodes):
                if isinstance(existing, dict) and existing.get("name") == u_name:
                    nodes[idx] = json.loads(json.dumps(up))
                    replaced = True
                    break
            if not replaced:
                nodes.append(json.loads(json.dumps(up)))
            receipt["upsertedNodes"] += 1

    if isinstance(patch_args.get("replaceInterfaceConnections"), list):
        doc["interfaceConnections"] = json.loads(json.dumps(patch_args["replaceInterfaceConnections"]))
        receipt["replacedInterfaceConnections"] = len(doc["interfaceConnections"])
    else:
        ifc = doc.setdefault("interfaceConnections", [])
        if isinstance(patch_args.get("removeInterfaceConnections"), list):
            before = len(ifc)
            for matcher in patch_args["removeInterfaceConnections"]:
                if isinstance(matcher, dict):
                    ifc[:] = [c for c in ifc if not _match_ifc_conn(c, matcher)]
            receipt["removedInterfaceConnections"] = before - len(ifc)
        if isinstance(patch_args.get("addInterfaceConnections"), list):
            for add in patch_args["addInterfaceConnections"]:
                if isinstance(add, dict) and add not in ifc:
                    ifc.append(json.loads(json.dumps(add)))
                    receipt["addedInterfaceConnections"] += 1

    if isinstance(patch_args.get("replacePortConnections"), list):
        doc["portConnections"] = json.loads(json.dumps(patch_args["replacePortConnections"]))
        receipt["replacedPortConnections"] = len(doc["portConnections"])
    else:
        pconns = doc.setdefault("portConnections", [])
        if isinstance(patch_args.get("removePortConnections"), list):
            before = len(pconns)
            for matcher in patch_args["removePortConnections"]:
                if isinstance(matcher, dict):
                    pconns[:] = [c for c in pconns if not _match_port_conn(c, matcher)]
            receipt["removedPortConnections"] = before - len(pconns)
        if isinstance(patch_args.get("addPortConnections"), list):
            for add in patch_args["addPortConnections"]:
                if isinstance(add, dict) and add not in pconns:
                    pconns.append(json.loads(json.dumps(add)))
                    receipt["addedPortConnections"] += 1

    receipt["currentNodeNames"] = [n.get("name") for n in nodes if isinstance(n, dict)]
    return doc, receipt


def attach_offending_fragments(doc: Optional[Dict[str, Any]], issues: List[Dict[str, Any]]) -> List[Dict[str, Any]]:
    """
    编译器式出错原文回显：不提供具体改法，仅把触发该诊断的当前草稿片段（出错边或出错节点原文）附在对应 issue 上，
    解决历史折叠与多轮 patch 后模型看不到当前草稿出错位置的问题。
    """
    if not isinstance(doc, dict) or not isinstance(issues, list) or not issues:
        return issues or []
    nodes = doc.get("nodes") if isinstance(doc.get("nodes"), list) else []
    nodes_by_name = {n.get("name"): n for n in nodes if isinstance(n, dict) and n.get("name")}
    ifc_conns = doc.get("interfaceConnections") if isinstance(doc.get("interfaceConnections"), list) else []
    port_conns = doc.get("portConnections") if isinstance(doc.get("portConnections"), list) else []

    enriched = []
    for raw_iss in issues:
        if not isinstance(raw_iss, dict):
            enriched.append(raw_iss)
            continue
        iss = dict(raw_iss)
        msg = str(iss.get("message") or "")
        path = str(iss.get("path") or "")
        combined = f"{path} {msg}"

        frag: Any = None
        m_ifc = re.search(r"interfaceConnections\[(\d+)\]", combined)
        m_port = re.search(r"portConnections\[(\d+)\]", combined)
        if m_ifc:
            idx = int(m_ifc.group(1))
            if 0 <= idx < len(ifc_conns):
                frag = {"interfaceConnectionsIndex": idx, "currentEdge": ifc_conns[idx]}
        elif m_port:
            idx = int(m_port.group(1))
            if 0 <= idx < len(port_conns):
                frag = {"portConnectionsIndex": idx, "currentEdge": port_conns[idx]}
        elif "START" in msg and "END" in msg and "只能包含一个" in msg:
            frag = {
                "currentNodes": [
                    {"name": n.get("name"), "nodeType": n.get("nodeType"), "functionType": n.get("functionType")}
                    for n in nodes if isinstance(n, dict)
                ]
            }
        else:
            # Match offending node name from `节点<name>.` or `nodes.<name>` or simulation stalled `<name> 没有可处理的触发器事件`
            target_node_name = None
            m_cn = re.search(r"节点\s*([^\s.:：，；（]+)", msg)
            if m_cn and m_cn.group(1) in nodes_by_name:
                target_node_name = m_cn.group(1)
            if not target_node_name:
                m_path = re.search(r"nodes\.([^\s.]+)", path)
                if m_path and m_path.group(1) in nodes_by_name:
                    target_node_name = m_path.group(1)
            if not target_node_name:
                m_sim = re.match(r"^([^\s]+)\s+没有可处理的触发器事件", msg)
                if m_sim and m_sim.group(1) in nodes_by_name:
                    target_node_name = m_sim.group(1)
            if target_node_name:
                node_obj = nodes_by_name[target_node_name]
                related_edges = [
                    c for c in ifc_conns
                    if isinstance(c, dict) and (
                        (isinstance(c.get("source"), dict) and c["source"].get("nodeName") == target_node_name)
                        or (isinstance(c.get("target"), dict) and c["target"].get("nodeName") == target_node_name)
                    )
                ]
                frag = {
                    "currentNode": node_obj,
                    "relatedInterfaceConnections": related_edges,
                }

        if frag is not None:
            iss["offendingFragment"] = frag
        enriched.append(iss)
    return enriched


def _summarize_cached_draft(doc: Dict[str, Any]) -> str:
    summary = {
        "_cachedInSession": True,
        "flowModelName": (doc.get("metadata") or {}).get("flowModelName"),
        "nodes": [
            {
                k: v for k, v in {
                    "name": n.get("name"),
                    "nodeType": n.get("nodeType"),
                    "functionType": n.get("functionType"),
                    "deviceModelId": n.get("deviceModelId"),
                    "subFlowModelId": n.get("subFlowModelId"),
                    "capability": n.get("capability"),
                }.items() if v is not None
            }
            for n in (doc.get("nodes") or []) if isinstance(n, dict)
        ],
        "interfaceConnectionsCount": len(doc.get("interfaceConnections") or []),
        "portConnectionsCount": len(doc.get("portConnections") or []),
    }
    return json.dumps(summary, ensure_ascii=False)


def compact_agent_history(messages: List[Dict[str, Any]], current_doc: Optional[Dict[str, Any]],
                          last_val_clean: bool) -> None:
    """
    优化 3：历史上下文折叠裁剪（Context Compaction，严格对齐 AgentLoop.compactHistory）
    - 当存在多次 validate_workflow / patch_workflow / simulate_workflow 调用时，将已被新版本覆盖的旧版巨型 JSON 参数折叠为简短占位符；
    - 若 simulate_workflow 或 save_draft 被模型误传了重复的完整 document 参数，自动将其折叠为 "{}"，避免在上下文中重复堆积多份草稿。
    """
    draft_call_locs = []
    for m_idx, m in enumerate(messages):
        if m.get("role") == "assistant" and m.get("tool_calls"):
            for tc_idx, tc in enumerate(m["tool_calls"]):
                fn = (tc.get("function") or {}).get("name", "")
                if fn in ("validate_workflow", "patch_workflow"):
                    draft_call_locs.append((m_idx, tc_idx, fn))
                elif fn in ("simulate_workflow", "save_draft"):
                    raw_a = (tc.get("function") or {}).get("arguments", "")
                    if len(raw_a) > 100:
                        tc["function"]["arguments"] = "{}"

    # Fold all older validate_workflow calls when a newer full validate_workflow exists
    full_val_locs = [(m_idx, tc_idx) for (m_idx, tc_idx, fn) in draft_call_locs if fn == "validate_workflow"]
    for m_idx, tc_idx in full_val_locs[:-1]:
        tc = messages[m_idx]["tool_calls"][tc_idx]
        tc["function"]["arguments"] = json.dumps({"_compacted": "已由后续最新草稿覆盖"}, ensure_ascii=False)

    # Also fold older patch_workflow calls except the most recent one
    patch_locs = [(m_idx, tc_idx) for (m_idx, tc_idx, fn) in draft_call_locs if fn == "patch_workflow"]
    for m_idx, tc_idx in patch_locs[:-1]:
        tc = messages[m_idx]["tool_calls"][tc_idx]
        if len((tc.get("function") or {}).get("arguments", "")) > 200:
            tc["function"]["arguments"] = json.dumps({"_compacted": "增量补丁已合并至当前会话草稿"}, ensure_ascii=False)


CONCEPTS_MD_PATH = BACKEND_DIR / "src" / "main" / "resources" / "agent" / "prompts" / "concepts.md"
SPEC_MARKER = "# 工作流模型结构说明"


def load_agent_steps_text() -> str:
    """技能文件中工作流模型结构说明之前的部分：线上智能体的操作步骤，S-A 与线上共用同一份。"""
    text = SKILL_MD_PATH.read_text(encoding="utf-8")
    idx = text.find(SPEC_MARKER)
    return (text[:idx] if idx >= 0 else text).strip()


def _load_concepts() -> List[Tuple[str, List[str], str]]:
    """与 AgentConceptDictionary.parse 相同的解析规则。"""
    md = CONCEPTS_MD_PATH.read_text(encoding="utf-8").replace("\r\n", "\n")
    concepts = []
    for part in re.split(r"(?m)^## ", md):
        part = part.strip()
        if not part or part.startswith("# "):
            continue
        title, _, rest = part.partition("\n")
        rest = rest.strip()
        keywords: List[str] = []
        if rest.lower().startswith("keywords:"):
            line, _, body = rest.partition("\n")
            keywords = [k.strip() for k in re.split(r"[,，]", line[len("keywords:"):]) if k.strip()]
            rest = body.strip()
        if title.strip() and rest:
            concepts.append((title.strip(), keywords, rest))
    return concepts


CONCEPTS = _load_concepts()
QUESTION_HINTS = ["请确认", "请补充", "需要确认", "向你确认", "先不保存", "请明确", "等你确认", "歧义"]


def agent_nudge(device_catalog: bool, workflow_catalog: bool, last_validate_clean: Optional[bool],
                last_walkable: Optional[bool], assistant_text: str) -> str:
    """逐字对齐 AgentNudge.build / nextAction。"""
    if not device_catalog or not workflow_catalog:
        missing = [n for n, ok in (("list_device_catalog", device_catalog), ("list_workflow_catalog", workflow_catalog)) if not ok]
        tools = " 和 ".join(missing)
        action = ("不要用散文结束，也不要向人提问。先调用 " + tools + "，对候选设备再 get_device_model。") if not device_catalog \
            else ("不要用散文结束，也不要向人提问。先调用 " + tools + "。")
    elif last_validate_clean is None:
        action = ("设备目录和流程目录已经查过，不要再整表列出。不要向人提问。"
                  "对初筛设备调用 get_device_model 做终判，按结构说明编写稿件并调用 validate_workflow。"
                  "含糊处按最合理解读，写进 metadata.description。"
                  "若确认设备和已有流程都无法完成某项必要操作，按第 3c 步回复 {\"rejected\": true, \"reason\": \"…\"}。")
    elif not last_validate_clean:
        action = "根据最近一次 validate_workflow 的 issues 改稿后再校验。需要重新查看设备或流程时可以重新调用对应工具。不要向人提问。"
    elif last_walkable is None:
        action = "校验已无 blocking。按第 7 步调用 simulate_workflow。不要向人提问。"
    elif not last_walkable:
        action = ("走图未通过。根据 simulate_workflow 的 issues 改稿后从第 5 步再校验；"
                  "SIM_NO_ADAPTER_EVENT 通常改稿走不通，停止并向人说明。不要向人提问。")
    elif any(h in (assistant_text or "") for h in QUESTION_HINTS):
        action = ("走图已通过。不要向人确认。先按第 8 步检查稿是否覆盖需求和细节；"
                  "若还漏了数据端口或条件变量，先按下面的概念改稿，改完重新校验和 simulate_workflow，通过后 save_draft。")
    else:
        action = "走图已通过。按第 8 步对照需求核对细节，到位后立即调用 save_draft；改过稿要重新校验和走图。不要向人确认。"
    haystack = (assistant_text or "").lower()
    cards = []
    for title, keywords, body in CONCEPTS:
        if len(cards) >= 3:
            break
        if any(k.lower() in haystack for k in keywords if k):
            cards.append("【" + title + "】\n" + body)
    if not cards:
        return action
    return action + "\n\n下面是针对你刚才疑问的概念说明，用来写稿，不是让你再向人确认：\n\n" + "\n\n".join(cards)


def explicit_rejection(text: str) -> Optional[str]:
    """回复中的 {"rejected": true, "reason": ...}；四组共用的拒绝约定。不是拒绝时返回 None。"""
    parsed = extract_json_from_text(text or "")
    if isinstance(parsed, dict) and parsed.get("rejected") is True:
        return str(parsed.get("reason") or "")
    return None


def judged_rejection(text: str) -> bool:
    """评测口径：显式 JSON 拒绝，或不含工作流文档的拒绝性文字。四组一致。"""
    if explicit_rejection(text) is not None:
        return True
    return looks_like_rejection_text(text) and not _is_full_workflow_doc(extract_json_from_text(text or ""))


def strip_simulation_suggestions(issues: List[Dict[str, Any]]) -> List[Dict[str, Any]]:
    """对齐 AgentDocuments：走图问题只把事实交给模型，不带仿真服务写给人的改法。"""
    out = []
    for iss in issues or []:
        if isinstance(iss, dict) and iss.get("stage") == "SIMULATION":
            iss = {k: v for k, v in iss.items() if k != "suggestion"}
        out.append(iss)
    return out


def draft_key(doc: Optional[Dict[str, Any]]) -> Optional[str]:
    if not isinstance(doc, dict):
        return None
    return hashlib.sha256(json.dumps(doc, ensure_ascii=False, sort_keys=True).encode("utf-8")).hexdigest()


def run_agent(model: str, task: Dict[str, Any], structured: Dict[str, Any],
              snapshot: Dict[str, Any], spec_text: str) -> Dict[str, Any]:
    """
    S-A：与 AgentLoop.java 对齐的完整智能体。
    - 提示词：技能文件的操作步骤 + 工作流模型结构说明（与线上同一份）；
    - 保存门槛：当前版本须先后通过校验与走图；
    - patch_workflow 把无 blocking 的草稿改出 blocking 时返回 regression，可 revertTo 退回；
    - 模型以 {"rejected": true} 回复即按拒绝收尾；其余纯文本按 AgentNudge 催促；
    - 轮次耗尽时交出最近一份校验与走图都通过的版本；
    - 走图问题不向模型透出 suggestion。
    """
    t0 = time.perf_counter()
    tools = build_agent_tools_spec()
    devices_by_id = {d["deviceModelId"]: d for d in structured["devices"]}
    flows_by_id = {f["flowModelId"]: f for f in snapshot["reusableFlows"]}

    messages: List[Dict[str, Any]] = [
        {"role": "system", "content": load_agent_steps_text() + "\n\n" + spec_text},
        {"role": "user", "content": task["prompt"]},
    ]

    llm_calls = tool_calls_count = validate_calls = patch_calls = simulate_calls = query_calls = 0
    p_tok = c_tok = t_tok = 0
    cache_hit_tok = cache_miss_tok = eff_tok = 0

    first_doc = None
    stage1_pass_doc = None
    saved_doc = None
    last_doc = None
    trace = []
    final_text = ""

    device_catalog = workflow_catalog = False
    last_val_clean: Optional[bool] = None
    last_walkable: Optional[bool] = None
    validated_key = walkable_key = None
    last_clean_doc = last_verified_doc = None
    rejection_reason: Optional[str] = None
    regressions = reverts = save_refusals = nudges = 0

    def record_validate(doc, res):
        nonlocal last_val_clean, last_walkable, validated_key, last_clean_doc, stage1_pass_doc
        last_val_clean = bool(res.get("executable")) and not bool(res.get("blocking"))
        last_walkable = None
        if last_val_clean and isinstance(doc, dict):
            validated_key = draft_key(doc)
            last_clean_doc = json.loads(json.dumps(doc))
            if stage1_pass_doc is None:
                stage1_pass_doc = doc

    for rnd in range(MAX_AGENT_ROUNDS):
        msg, usage = call_llm(model, messages, tools=tools)
        llm_calls += 1
        p_tok += usage["prompt_tokens"]
        c_tok += usage["completion_tokens"]
        t_tok += usage["total_tokens"]
        cache_hit_tok += usage.get("cache_hit_tokens", 0)
        cache_miss_tok += usage.get("cache_miss_tokens", usage["prompt_tokens"])
        eff_tok += usage.get("effective_tokens", usage["total_tokens"])

        content = msg.get("content") or ""
        tcalls = msg.get("tool_calls") or []
        assistant_msg: Dict[str, Any] = {"role": "assistant", "content": content}
        if tcalls:
            assistant_msg["tool_calls"] = tcalls
        messages.append(assistant_msg)

        if not tcalls:
            final_text = content
            reason = explicit_rejection(content)
            if reason is not None and device_catalog and workflow_catalog:
                rejection_reason = reason
                break
            if rnd + 1 < MAX_AGENT_ROUNDS:
                nudges += 1
                messages.append({"role": "user", "content": agent_nudge(
                    device_catalog, workflow_catalog, last_val_clean, last_walkable, content)})
                continue
            break

        done = False
        for tc in tcalls:
            tool_calls_count += 1
            tc_id = tc.get("id", f"call_{rnd}_{tool_calls_count}")
            fn = (tc.get("function") or {}).get("name", "")
            raw_args = (tc.get("function") or {}).get("arguments", "{}")
            args_parse_err = None
            try:
                args = json.loads(raw_args) if isinstance(raw_args, str) else (raw_args or {})
            except Exception as parse_ex:
                args = {}
                args_parse_err = str(parse_ex)
            if not isinstance(args, dict):
                args = {}

            tool_res: Dict[str, Any]
            if args_parse_err is not None:
                tool_res = {"error": f"工具参数不是合法 JSON（可能被长度截断）: {args_parse_err}"}

            elif fn == "list_device_catalog":
                query_calls += 1
                device_catalog = True
                kw = str(args.get("keyword", "") or "").strip().lower()
                items = []
                for d in structured["devices"]:
                    summary = {
                        "deviceModelId": d["deviceModelId"],
                        "deviceModelName": d["deviceModelName"],
                        "categoryName": d["categoryName"],
                        "capabilities": [
                            {"capabilityName": c["capabilityName"], "displayName": c["displayName"]}
                            for c in d["capabilities"]
                        ],
                        "attributes": [
                            {"attributeName": a["attributeName"], "displayName": a["displayName"], "dataType": a["dataType"]}
                            for a in d["attributes"]
                        ],
                    }
                    if not kw or kw in json.dumps(summary, ensure_ascii=False).lower():
                        items.append(summary)
                tool_res = {"devices": items}

            elif fn == "get_device_model":
                query_calls += 1
                dids = args.get("deviceModelIds")
                if isinstance(dids, list) and dids:
                    found, missing = [], []
                    for x in dids:
                        try:
                            ix = int(x)
                        except Exception:
                            continue
                        (found if ix in devices_by_id else missing).append(devices_by_id.get(ix, ix))
                    tool_res = {"devices": found}
                    if missing:
                        tool_res["missingDeviceModelIds"] = missing
                else:
                    d = devices_by_id.get(args.get("deviceModelId"))
                    tool_res = {"device": d} if d else {"error": f"设备模型不存在: {args.get('deviceModelId')}"}

            elif fn == "list_workflow_catalog":
                query_calls += 1
                workflow_catalog = True
                kw = str(args.get("keyword", "") or "").strip().lower()
                tool_res = {"workflows": [
                    w for w in structured["workflows"]
                    if not kw or kw in json.dumps(w, ensure_ascii=False).lower()
                ]}

            elif fn == "get_workflow_model":
                query_calls += 1

                def _wf_summary(f_obj):
                    return {
                        "flowModelId": f_obj["flowModelId"],
                        "flowModelName": f_obj["flowModelName"],
                        "status": f_obj["status"],
                        "description": f_obj["description"],
                        "nodesOverview": [
                            {
                                "name": n.get("name"),
                                "nodeType": n.get("nodeType"),
                                "deviceModelId": n.get("deviceModelId"),
                                "subFlowModelId": n.get("subFlowModelId"),
                                "capabilityName": (n.get("capability") or {}).get("capabilityName"),
                            }
                            for n in f_obj.get("nodes", [])
                        ],
                    }
                fids = args.get("flowModelIds")
                if isinstance(fids, list) and fids:
                    found, missing = [], []
                    for x in fids:
                        try:
                            ix = int(x)
                        except Exception:
                            continue
                        if ix in flows_by_id:
                            found.append(_wf_summary(flows_by_id[ix]))
                        else:
                            missing.append(ix)
                    tool_res = {"workflows": found}
                    if missing:
                        tool_res["missingFlowModelIds"] = missing
                else:
                    f_obj = flows_by_id.get(args.get("flowModelId"))
                    tool_res = _wf_summary(f_obj) if f_obj else {"error": f"工作流模型不存在或非 ACTIVE: {args.get('flowModelId')}"}

            elif fn == "validate_workflow":
                validate_calls += 1
                doc = args.get("document")
                if not _is_full_workflow_doc(doc) and _is_full_workflow_doc(args):
                    doc = args
                if not _is_full_workflow_doc(doc):
                    tool_res = {"error": "缺少 document（工作流草稿）"}
                else:
                    if first_doc is None:
                        first_doc = doc
                    last_doc = doc
                    val = get_bridge().call("validate", doc)
                    tool_res = {
                        "executable": val.get("executable", False),
                        "blocking": val.get("blocking", True),
                        "issues": attach_offending_fragments(doc, val.get("issues", [])),
                    }
                    record_validate(doc, tool_res)

            elif fn == "patch_workflow":
                validate_calls += 1
                patch_calls += 1
                patch_from_clean = last_doc is not None and draft_key(last_doc) == validated_key
                revert = str(args.get("revertTo") or "").strip()
                try:
                    if revert:
                        target = {"LAST_CLEAN": last_clean_doc, "LAST_VERIFIED": last_verified_doc}.get(revert)
                        if target is None:
                            raise ValueError(f"没有可退回的版本：{revert}。LAST_CLEAN 需要此前有过一次无 blocking 的校验，"
                                             "LAST_VERIFIED 还需要同一版本走图通过")
                        patched_doc, receipt = json.loads(json.dumps(target)), {"revertedTo": revert}
                        reverts += 1
                    else:
                        patched_doc, receipt = apply_workflow_patch_with_receipt(last_doc, args)
                    if first_doc is None:
                        first_doc = patched_doc
                    last_doc = patched_doc
                    val = get_bridge().call("validate", patched_doc)
                    tool_res = {
                        "executable": val.get("executable", False),
                        "blocking": val.get("blocking", True),
                        "issues": attach_offending_fragments(patched_doc, val.get("issues", [])),
                        "patchReceipt": receipt,
                    }
                    record_validate(patched_doc, tool_res)
                    if patch_from_clean and tool_res["blocking"]:
                        regressions += 1
                        tool_res["regression"] = {
                            "message": "修改前的草稿校验无 blocking，修改后出现了 blocking。",
                            "revertTo": [n for n, d in (("LAST_CLEAN", last_clean_doc), ("LAST_VERIFIED", last_verified_doc)) if d is not None],
                        }
                except Exception as pex:
                    tool_res = {"error": str(pex)}

            elif fn == "simulate_workflow":
                simulate_calls += 1
                doc = args.get("document")
                if not _is_full_workflow_doc(doc) and _is_full_workflow_doc(args):
                    doc = args
                if _is_full_workflow_doc(doc):
                    if first_doc is None:
                        first_doc = doc
                    last_doc = doc
                else:
                    doc = last_doc
                if doc is None:
                    tool_res = {"error": "缺少 document（工作流草稿）"}
                else:
                    sim = get_bridge().call("simulate", doc)
                    walkable = bool(sim.get("walkable", False)) and not bool(sim.get("blocking", False))
                    tool_res = {
                        "walkable": sim.get("walkable", False),
                        "blocking": sim.get("blocking", True),
                        "pathTaken": sim.get("pathTaken", []),
                        "paths": sim.get("paths", [])[:5],
                        "issues": attach_offending_fragments(doc, strip_simulation_suggestions(sim.get("issues", []))),
                    }
                    last_walkable = walkable
                    if walkable:
                        walkable_key = draft_key(doc)
                        if walkable_key == validated_key:
                            last_verified_doc = json.loads(json.dumps(doc))

            elif fn == "save_draft":
                doc = args.get("document")
                if not _is_full_workflow_doc(doc) and _is_full_workflow_doc(args):
                    doc = args
                if _is_full_workflow_doc(doc):
                    if first_doc is None:
                        first_doc = doc
                    last_doc = doc
                current_key = draft_key(last_doc)
                if not device_catalog:
                    blocked = "保存前必须先成功调用 list_device_catalog"
                elif not workflow_catalog:
                    blocked = "保存前必须先成功调用 list_workflow_catalog"
                elif last_val_clean is None:
                    blocked = "保存前必须先调用 validate_workflow"
                elif current_key is None:
                    blocked = "当前会话没有草稿，先调用 validate_workflow 提交草稿"
                elif current_key != validated_key:
                    blocked = "当前草稿还没有通过校验：最近一次修改之后需要 validate_workflow 或 patch_workflow 无 blocking"
                elif current_key != walkable_key:
                    blocked = "当前草稿还没有通过 simulate_workflow 走图；修改过草稿后需要重新走图"
                else:
                    blocked = None
                if blocked:
                    save_refusals += 1
                    tool_res = {"error": blocked}
                else:
                    saved_doc = last_doc
                    tool_res = {"status": "AWAITING_CONFIRMATION", "cardGenerated": True,
                                "message": "确认卡片已生成。现在用 2～4 句把流程讲清楚，然后停止。"}
                    done = True
            else:
                tool_res = {"error": f"未注册的工具: {fn}"}

            trace.append({
                "round": rnd + 1,
                "tool": fn,
                "blocking": tool_res.get("blocking") if fn in ("validate_workflow", "patch_workflow", "simulate_workflow") else None,
                "issueCount": len(tool_res.get("issues", [])) if "issues" in tool_res else None,
                "error": tool_res.get("error"),
                "regression": bool(tool_res.get("regression")) or None,
            })
            messages.append({
                "role": "tool",
                "tool_call_id": tc_id,
                "content": json.dumps(tool_res, ensure_ascii=False),
            })
            if done:
                break

        if done:
            break
        compact_agent_history(messages, last_doc, bool(last_val_clean))

    elapsed = time.perf_counter() - t0
    fallback = False
    if saved_doc is not None:
        final_doc, rejected = saved_doc, False
    elif rejection_reason is not None:
        final_doc, rejected = None, True
    elif last_verified_doc is not None:
        final_doc, rejected, fallback = last_verified_doc, False, True
    else:
        final_doc, rejected = None, judged_rejection(final_text)

    first_eval = evaluate_document(first_doc, rejected if first_doc is None else False, task)
    stage1_eval = evaluate_document(stage1_pass_doc, False, task) if stage1_pass_doc is not None else None
    final_eval = evaluate_document(final_doc, rejected, task)

    return {
        "model": model,
        "condition": "S-A",
        "taskId": task["taskId"],
        "category": task["category"],
        "llmCalls": llm_calls,
        "toolCalls": tool_calls_count,
        "queryCalls": query_calls,
        "validateCalls": validate_calls,
        "patchCalls": patch_calls,
        "simulateCalls": simulate_calls,
        "revisions": max(0, validate_calls - 1),
        "regressions": regressions,
        "reverts": reverts,
        "saveRefusals": save_refusals,
        "nudges": nudges,
        "rejectionReason": rejection_reason,
        "fallbackToVerified": fallback,
        "promptTokens": p_tok,
        "completionTokens": c_tok,
        "totalTokens": t_tok,
        "cacheHitTokens": cache_hit_tok,
        "cacheMissTokens": cache_miss_tok,
        "effectiveTokens": eff_tok,
        "elapsedSec": round(elapsed, 3),
        "firstEval": first_eval,
        "stage1Eval": stage1_eval,
        "finalEval": final_eval,
        "trace": trace,
        "firstDoc": first_doc,
        "finalDoc": final_doc,
        "rawFinalText": final_text[:800],
    }


# =============================================================================
# 6. 主调度器（断点续跑 + 并发执行）
# =============================================================================

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--workers", type=int, default=12)
    parser.add_argument("--models", nargs="+", default=MODELS)
    parser.add_argument("--conditions", nargs="+", default=CONDITIONS)
    parser.add_argument("--task-ids", nargs="*", default=None)
    parser.add_argument("--limit", type=int, default=0)
    parser.add_argument("--force", action="store_true", help="强制重跑指定条件/模型的任务并覆盖旧结果")
    parser.add_argument("--results", default=str(RESULTS_PATH), help="结果 jsonl 路径（断点续跑按此文件判断已完成的任务）")
    args = parser.parse_args()
    results_path = Path(args.results)

    snapshot = json.loads(SNAPSHOT_PATH.read_text(encoding="utf-8"))
    structured = json.loads(STRUCTURED_PATH.read_text(encoding="utf-8"))
    nl_text = NL_PATH.read_text(encoding="utf-8")
    structured_text = (
        "【当前实验室可用结构化资源模型（JSON）】\n```json\n"
        + json.dumps(structured, ensure_ascii=False, indent=2)
        + "\n```"
    )
    spec_text = load_workflow_spec_text()
    tasks = json.loads(BENCHMARK_PATH.read_text(encoding="utf-8"))

    if args.task_ids:
        wanted = set(args.task_ids)
        tasks = [t for t in tasks if t["taskId"] in wanted]
    elif args.limit > 0:
        tasks = tasks[: args.limit]

    results_path.parent.mkdir(parents=True, exist_ok=True)
    completed = set()
    if results_path.exists():
        for line in results_path.read_text(encoding="utf-8").splitlines():
            line = line.strip()
            if not line:
                continue
            try:
                rec = json.loads(line)
                if not rec.get("runtimeError"):
                    completed.add((rec["model"], rec["condition"], rec["taskId"]))
            except Exception:
                pass

    jobs = []
    for model in args.models:
        for cond in args.conditions:
            for t in tasks:
                key = (model, cond, t["taskId"])
                if args.force or key not in completed:
                    jobs.append((model, cond, t))

    print(f"Already completed: {len(completed)} | Remaining jobs: {len(jobs)} | Workers: {args.workers}")
    if not jobs:
        print("All jobs already completed!")
        return

    write_lock = threading.Lock()
    done_cnt = 0
    t_start = time.perf_counter()

    def execute_job(job):
        model, cond, t = job
        try:
            if cond == "P-D":
                return run_direct(model, "P-D", t, nl_text, spec_text)
            elif cond == "S-D":
                return run_direct(model, "S-D", t, structured_text, spec_text)
            elif cond == "S-S":
                return run_schema_loop(model, t, structured_text, spec_text)
            elif cond == "S-T":
                return run_topology_loop(model, t, structured_text, spec_text)
            elif cond == "S-A":
                return run_agent(model, t, structured, snapshot, spec_text)
            raise ValueError(cond)
        except Exception as exc:
            return {
                "model": model,
                "condition": cond,
                "taskId": t["taskId"],
                "category": t["category"],
                "runtimeError": str(exc),
            }

    try:
        with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as pool:
            futs = [pool.submit(execute_job, j) for j in jobs]
            for fut in concurrent.futures.as_completed(futs):
                res = fut.result()
                with write_lock:
                    with results_path.open("a", encoding="utf-8") as f:
                        f.write(json.dumps(res, ensure_ascii=False) + "\n")
                    done_cnt += 1
                    fe = res.get("finalEval") or {}
                    status = (
                        f"ERR:{res['runtimeError'][:60]}"
                        if res.get("runtimeError")
                        else f"schema={int(fe.get('schemaValid',0))} exec={int(fe.get('modelExecutable',0))} pass={int(fe.get('taskPass',0))} calls={res.get('llmCalls',0)} t={res.get('elapsedSec',0)}s"
                    )
                    if done_cnt % 10 == 0 or done_cnt == len(jobs) or len(jobs) <= 32:
                        elapsed_all = time.perf_counter() - t_start
                        print(f"[{done_cnt}/{len(jobs)} | {elapsed_all:.1f}s] {res['model']} | {res['condition']} | {res['taskId']} -> {status}", flush=True)
    finally:
        close_all_bridges()


if __name__ == "__main__":
    main()
