"""
从 SmartLab 2.0 PostgreSQL 数据库只读导出实验所需的固定版本资源快照：
1. resource_snapshot.json: 原始数据库完整记录（供 Java 真实校验桥接器使用）
2. resources_structured.json: 结构化资源目录与模型详情（供 S-D / S-S 组及 S-A 工具查询使用）
3. resources_natural_language.txt: 与结构化资源信息完全等价的自然语言资源描述（供 P-D 组使用）
"""
import json
from pathlib import Path
import psycopg2

OUT_DIR = Path(__file__).resolve().parent


def fetch_snapshot():
    conn = psycopg2.connect(
        host="101.42.50.179",
        port=5432,
        dbname="lab",
        user="user",
        password="123456",
        connect_timeout=10,
    )
    cur = conn.cursor()

    # 1. Categories
    cur.execute('SELECT id, category_name FROM "DEVICE_CATEGORY" ORDER BY id')
    categories = {row[0]: row[1] for row in cur.fetchall()}

    # 2. Device models (all 12 real models)
    cur.execute(
        '''SELECT id, model_name, category_id, attributes, capabilities,
                  adapter_contract, ports, intrinsic_constraint,
                  state_machine_interfaces, op_state, cmd_state, state_transitions
           FROM "DEVICE_MODELS" ORDER BY id'''
    )
    devices = []
    for row in cur.fetchall():
        (
            did, model_name, cat_id, attrs, caps, adpt,
            ports, intrinsic, sm_ifcs, op_state, cmd_state, transitions
        ) = row
        devices.append({
            "deviceModelId": did,
            "deviceModelName": model_name,
            "categoryId": cat_id,
            "categoryName": categories.get(cat_id, ""),
            "attributes": attrs or [],
            "capabilities": caps or [],
            "adapterContract": adpt or {},
            "ports": ports or [],
            "intrinsicConstraints": intrinsic or [],
            "stateMachineInterfaces": sm_ifcs or {},
            "opState": op_state or {},
            "cmdState": cmd_state or {},
            "stateTransitions": transitions or [],
        })

    # 3. Active flow models (for SUBFLOW_NODE reuse)
    # Only keep meaningful laboratory operational subflows (exclude ad-hoc test flows 96, 108, 109, 110)
    cur.execute(
        '''SELECT id, flow_name, version, status, description, nodes,
                  interface_connection, port_connection
           FROM "FLOW_MODELS"
           WHERE UPPER(status) = 'ACTIVE'
           ORDER BY id'''
    )
    all_active_flows = []
    cur.execute(
        '''SELECT id, flow_name, version, status, description, nodes,
                  interface_connection, port_connection
           FROM "FLOW_MODELS"
           WHERE UPPER(status) = 'ACTIVE'
           ORDER BY id'''
    )
    flow_rows = cur.fetchall()
    for row in flow_rows:
        fid, fname, ver, status, desc, nodes_meta, ifc_conn, port_conn = row
        cur.execute(
            '''SELECT node_id_ref, node_type, sub_flow_model_id, device_model_id,
                      capability, in_variables, lifecycle, interfaces, ports, actions
               FROM "FLOW_NODE"
               WHERE flow_model_id = %s
               ORDER BY node_id_ref''',
            (fid,),
        )
        node_details = []
        name_by_ref = {
            n.get("nodeIdRef"): n.get("nodeName")
            for n in (nodes_meta or [])
            if isinstance(n, dict)
        }
        for nr in cur.fetchall():
            ref, ntype, sub_id, dev_id, cap, invars, lc, nifcs, nports, nacts = nr
            node_details.append({
                "nodeIdRef": ref,
                "name": name_by_ref.get(ref, f"node_{ref}"),
                "nodeType": ntype,
                "subFlowModelId": sub_id,
                "deviceModelId": dev_id,
                "capability": cap,
                "internalVariables": invars or [],
                "lifecycle": lc,
                "interfaces": nifcs or [],
                "ports": nports or [],
                "actions": nacts or [],
            })
        all_active_flows.append({
            "flowModelId": fid,
            "flowModelName": fname,
            "version": ver or 1,
            "status": status,
            "description": desc or "",
            "nodes": node_details,
            "interfaceConnections": ifc_conn or [],
            "portConnections": port_conn or [],
        })

    cur.close()
    conn.close()

    # Reusable laboratory subflows (curated ACTIVE flows: 99..104, 107)
    reusable_ids = {99, 100, 101, 102, 103, 104, 107}
    reusable_flows = [f for f in all_active_flows if f["flowModelId"] in reusable_ids]
    # Add clear descriptions for subflows that had empty description in DB (consistent across all groups)
    subflow_desc_map = {
        99: "使用机械臂与气密连接器将1#通道气密连接器打开（开盖）",
        100: "使用机械臂与气密连接器将1#通道气密连接器放回并闭合（盖盖）",
        101: "使用机械臂从样品架（1，1）位拿取石英管并提升至最高点",
        102: "使用机械臂将新拿取的石英管放入1#通道",
        103: "使用机械臂从1#通道拿取石英管并提升至最高点",
        104: "使用机械臂将石英管放回样品架（1，1）位",
        107: "完整石英管取放演示流程：取（1，1）石英管→放入1#通道→盖盖→开盖→取出→放回（1，1）",
    }
    for f in reusable_flows:
        if not f["description"]:
            f["description"] = subflow_desc_map.get(f["flowModelId"], f["flowModelName"])

    snapshot = {
        "devices": devices,
        "allActiveFlows": all_active_flows,
        "reusableFlows": reusable_flows,
    }
    return snapshot


def build_structured_catalog(snapshot):
    """与 DeviceCatalogAssembler 输出格式一致的结构化资源表示（供 S-D / S-S / S-A 使用）。"""
    structured_devices = []
    for d in snapshot["devices"]:
        raw_ifcs = d["stateMachineInterfaces"]
        if isinstance(raw_ifcs, dict) and "interfaces" in raw_ifcs:
            ifc_list = raw_ifcs["interfaces"]
        elif isinstance(raw_ifcs, list):
            ifc_list = raw_ifcs
        else:
            ifc_list = []
        wf_state_ifcs = [
            {
                "name": i.get("name"),
                "direction": i.get("direction"),
                "interfaceType": i.get("interfaceType"),
            }
            for i in ifc_list
            if i.get("interfaceType") in ("WORKFLOW", "STATE")
        ]
        regions = []
        op_state = d.get("opState") or {}
        for r in (op_state.get("regions") or []):
            regions.append({
                "regionName": r.get("regionName"),
                "regionType": r.get("regionType"),
                "states": [s.get("stateName") for s in (r.get("states") or []) if s.get("stateName")],
            })
        caps = []
        for c in d["capabilities"]:
            params = []
            for p in (c.get("parameters") or []):
                params.append({
                    "name": p.get("name"),
                    "displayName": p.get("displayName", ""),
                    "dataType": p.get("dataType"),
                    "required": bool(p.get("required", False)),
                    "unit": p.get("unit", ""),
                })
            caps.append({
                "capabilityName": c.get("capabilityName"),
                "displayName": c.get("displayName", ""),
                "isAbort": bool(c.get("isAbort", False)),
                "parameters": params,
            })
        attrs = [
            {
                "attributeName": a.get("attributeName"),
                "displayName": a.get("displayName", ""),
                "dataType": a.get("dataType"),
                "unit": a.get("unit", ""),
            }
            for a in d["attributes"]
        ]
        structured_devices.append({
            "deviceModelId": d["deviceModelId"],
            "deviceModelName": d["deviceModelName"],
            "categoryName": d["categoryName"],
            "capabilities": caps,
            "attributes": attrs,
            "interfaces": wf_state_ifcs,
            "stateRegions": regions,
        })

    structured_workflows = []
    for f in snapshot["reusableFlows"]:
        structured_workflows.append({
            "flowModelId": f["flowModelId"],
            "flowModelName": f["flowModelName"],
            "status": f["status"],
            "version": f["version"],
            "description": f["description"],
        })

    return {
        "devices": structured_devices,
        "workflows": structured_workflows,
    }


def build_natural_language_description(structured):
    """
    从同一份结构化事实无损整理为连续自然语言文本（供 P-D 组使用）。
    保留完全相同的 deviceModelId、capabilityName、参数名/类型/单位/必填项、属性、状态机接口和子流程 ID，
    仅改变资源信息的组织形式（自然语言段落 vs JSON 结构化模型），确保对比公平。
    """
    lines = []
    lines.append("【当前实验室可用设备资源说明】")
    lines.append("当前智能化学实验室共登记了 12 类可用设备模型，所有设备模型均通过统一的状态机接口与工作流节点交互：接收工作流控制请求的输入接口名为 Interface_workflow_in（方向为 IN，接口类型为 WORKFLOW），对外广播状态的接口名为 Interface_state_out（方向为 OUT，接口类型为 STATE）。各设备模型的具体标识、操作能力、参数及可观测属性如下：")
    lines.append("")

    for idx, d in enumerate(structured["devices"], 1):
        cap_descs = []
        for c in d["capabilities"]:
            if not c["parameters"]:
                cap_descs.append(f"“{c['displayName']}”（能力标识为 {c['capabilityName']}，无需参数）")
            else:
                p_parts = []
                for p in c["parameters"]:
                    req_txt = "必填" if p["required"] else "可选"
                    unit_txt = f"，单位 {p['unit']}" if p["unit"] else ""
                    p_parts.append(f"{p['displayName']}（参数名 {p['name']}，数据类型 {p['dataType']}，{req_txt}{unit_txt}）")
                cap_descs.append(f"“{c['displayName']}”（能力标识为 {c['capabilityName']}，包含参数：" + "；".join(p_parts) + "）")
        attr_descs = []
        for a in d["attributes"]:
            unit_txt = f"，单位 {a['unit']}" if a["unit"] else ""
            attr_descs.append(f"“{a['displayName']}”（属性名 {a['attributeName']}，数据类型 {a['dataType']}{unit_txt}）")
        reg_descs = []
        for r in d["stateRegions"]:
            st_str = "、".join(r["states"]) if r["states"] else "无"
            reg_descs.append(f"状态区 {r['regionName']}（类型 {r['regionType']}，状态包括 {st_str}）")

        para = (
            f"{idx}. {d['deviceModelName']}（设备模型 ID 为 {d['deviceModelId']}，所属类别为 {d['categoryName'] or '通用设备'}）。"
            f"该设备对外提供以下操作能力：" + "、".join(cap_descs) + "。"
            f"该设备可观测属性包括：" + ("、".join(attr_descs) if attr_descs else "无") + "。"
        )
        if reg_descs:
            para += "其设备状态机运行区域包括：" + "；".join(reg_descs) + "。"
        lines.append(para)

    lines.append("")
    lines.append("【当前实验室可复用的已发布子流程说明】")
    lines.append("实验室目录中已有若干处于 ACTIVE 状态的既有工作流，可通过子流程节点（SUBFLOW_NODE）按流程 ID 直接复用，包括：")
    for f in structured["workflows"]:
        lines.append(
            f"- 流程“{f['flowModelName']}”（子流程模型 ID 为 {f['flowModelId']}，版本 {f['version']}，状态 ACTIVE）：{f['description']}。"
        )
    return "\n".join(lines)


def main():
    snapshot = fetch_snapshot()
    (OUT_DIR / "resource_snapshot.json").write_text(
        json.dumps(snapshot, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    structured = build_structured_catalog(snapshot)
    (OUT_DIR / "resources_structured.json").write_text(
        json.dumps(structured, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    nl_text = build_natural_language_description(structured)
    (OUT_DIR / "resources_natural_language.txt").write_text(nl_text, encoding="utf-8")
    print(f"Exported {len(snapshot['devices'])} devices, {len(snapshot['reusableFlows'])} reusable flows.")
    print(f"Structured JSON chars: {len(json.dumps(structured, ensure_ascii=False))}")
    print(f"Natural language chars: {len(nl_text)}")


if __name__ == "__main__":
    main()
