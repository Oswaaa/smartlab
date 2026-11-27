"""
生成覆盖 SmartLab 2.0 全部 12 类真实设备模型（ID 35-47）与 7 个 ACTIVE 子流程（ID 99-104, 107）的
100 项分层自然语言实验需求基准集（benchmark_100.json），每项任务附带机器可判定的验收清单。

分组结构（共 100 项）：
- T1: 顺序与多设备协同（25 项）
- T2: 复杂参数配置与多段控制（20 项）
- T3: 属性/状态映射与跨节点数据依赖（20 项）
- T4: 分支、汇聚与子流程复用（25 项，含压轴 11 步全流程自动化催化反应实验 T4-25）
- T5: 能力缺失拒绝识别负样本（10 项）
"""
import json
from pathlib import Path

OUT_DIR = Path(__file__).resolve().parent


def task(
    tid, category, title, prompt,
    should_reject=False,
    dev_caps=None,        # list of [devId, capName] (allow duplicates for repeated calls)
    params=None,          # list of {"dev": id, "cap": name, "params": {k: v}}
    subflows=None,        # list of flowModelId
    order=None,           # list of [tokenA, tokenB], token = "dev:41:capability_1" or "sub:101"
    attr_maps=None,       # list of [devId, attrName]
    state_maps=None,      # list of [devId, regionName]
    require_port=False,
    require_branch=False,
    branch_thresholds=None,
    require_aggregate=False,
    min_agg_inputs=2,
):
    return {
        "taskId": tid,
        "category": category,
        "title": title,
        "prompt": prompt,
        "checklist": {
            "shouldReject": should_reject,
            "requiredDevCaps": dev_caps or [],
            "requiredParams": params or [],
            "requiredSubflows": subflows or [],
            "requiredOrder": order or [],
            "requiredAttrMappings": attr_maps or [],
            "requiredStateMappings": state_maps or [],
            "requirePortConnection": require_port,
            "requireBranch": require_branch,
            "branchThresholds": branch_thresholds or [],
            "requireAggregate": require_aggregate,
            "minAggregateInputs": min_agg_inputs if require_aggregate else 0,
        },
    }


def build_benchmark():
    tasks = []

    # =========================================================================
    # T1: 顺序与多设备协同（25 项）
    # =========================================================================
    tasks.append(task(
        "T1-01", "T1", "电磁阀快速通气吹扫",
        "设计一个气路快速通气实验流程：先打开电磁阀，再关闭电磁阀。",
        dev_caps=[[35, "capability_1"], [35, "capability_2"]],
        order=[["dev:35:capability_1", "dev:35:capability_2"]],
    ))
    tasks.append(task(
        "T1-02", "T1", "机械臂复位后电磁阀快速吹扫",
        "设计一个流程：先执行机械臂电机复位，然后打开电磁阀，随后关闭电磁阀以实现后半段管路快速通气。",
        dev_caps=[[44, "capability_8"], [35, "capability_1"], [35, "capability_2"]],
        order=[["dev:44:capability_8", "dev:35:capability_1"], ["dev:35:capability_1", "dev:35:capability_2"]],
    ))
    tasks.append(task(
        "T1-03", "T1", "反应釜单段加热与停止",
        "设计一个流程：将反应釜加热至 120℃ 并加热 15 分钟，完成后停止加热。",
        dev_caps=[[41, "capability_1"], [41, "capability_3"]],
        params=[{"dev": 41, "cap": "capability_1", "params": {"parameter_1": 120.0, "parameter_2": 15}}],
        order=[["dev:41:capability_1", "dev:41:capability_3"]],
    ))
    tasks.append(task(
        "T1-04", "T1", "反应釜加压与配气",
        "设计一个流程：先对反应釜加压至 1.2 MPa，再将气质流量计气体流量设为 40 ml/min。",
        dev_caps=[[41, "capability_2"], [38, "capability_1"]],
        params=[
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 1.2}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 40.0}},
        ],
        order=[["dev:41:capability_2", "dev:38:capability_1"]],
    ))
    tasks.append(task(
        "T1-05", "T1", "气路开阀、配气与关阀",
        "设计一个气路控制流程：先打开电动阀，随后将气质流量计流量设为 60 ml/min，最后关闭电动阀。",
        dev_caps=[[42, "capability_1"], [38, "capability_1"], [42, "capability_2"]],
        params=[{"dev": 38, "cap": "capability_1", "params": {"parameter_1": 60.0}}],
        order=[["dev:42:capability_1", "dev:38:capability_1"], ["dev:38:capability_1", "dev:42:capability_2"]],
    ))
    tasks.append(task(
        "T1-06", "T1", "反应釜泄压流程",
        "设计一个后段泄压流程：先打开电磁阀，再将反应釜压力调节到 0 MPa 完成泄压。",
        dev_caps=[[35, "capability_1"], [41, "capability_2"]],
        params=[{"dev": 41, "cap": "capability_2", "params": {"parameter_1": 0.0}}],
        order=[["dev:35:capability_1", "dev:41:capability_2"]],
    ))
    tasks.append(task(
        "T1-07", "T1", "温控外设顺序预热",
        "设计一个顺序预热流程：依次将热阱目标温度设为 150℃，保温箱保温温度设为 80℃，色谱仪伴热控温设为 180℃。",
        dev_caps=[[37, "capability_1"], [39, "capability_1"], [40, "capability_1"]],
        params=[
            {"dev": 37, "cap": "capability_1", "params": {"parameter_1": 150.0}},
            {"dev": 39, "cap": "capability_1", "params": {"parameter_1": 80.0}},
            {"dev": 40, "cap": "capability_1", "params": {"parameter_1": 180.0}},
        ],
        order=[["dev:37:capability_1", "dev:39:capability_1"], ["dev:39:capability_1", "dev:40:capability_1"]],
    ))
    tasks.append(task(
        "T1-08", "T1", "PLC 接管与通道使能",
        "设计一个流程：先由 PLC 控制模型获取控制权，再使能 1 号通道（控制模式设为 true），最后释放控制权。",
        dev_caps=[[43, "capability_1"], [43, "capability_5"], [43, "capability_2"]],
        params=[{"dev": 43, "cap": "capability_5", "params": {"parameter_1": 1, "parameter_2": True}}],
        order=[["dev:43:capability_1", "dev:43:capability_5"], ["dev:43:capability_5", "dev:43:capability_2"]],
    ))
    tasks.append(task(
        "T1-09", "T1", "气密连接器闭合与摄像头检测",
        "设计一个顺序流程：先以输出电平 1 闭合气密连接器，随后调用摄像头检测 1 号气密连接器（编号传 1）。",
        dev_caps=[[45, "capability_2"], [47, "capability_1"]],
        params=[
            {"dev": 45, "cap": "capability_2", "params": {"parameter_1": 1}},
            {"dev": 47, "cap": "capability_1", "params": {"parameter_1": 1}},
        ],
        order=[["dev:45:capability_2", "dev:47:capability_1"]],
    ))
    tasks.append(task(
        "T1-10", "T1", "气动矫正器开合协同机械臂复位",
        "设计一个机械辅助准备流程：先以开关电平 1 打开气动矫正器，再执行机械臂复位，最后以开关电平 0 关闭气动矫正器。",
        dev_caps=[[46, "capability_1"], [44, "capability_8"], [46, "capability_2"]],
        params=[
            {"dev": 46, "cap": "capability_1", "params": {"parameter_1": 1}},
            {"dev": 46, "cap": "capability_2", "params": {"parameter_1": 0}},
        ],
        order=[["dev:46:capability_1", "dev:44:capability_8"], ["dev:44:capability_8", "dev:46:capability_2"]],
    ))
    tasks.append(task(
        "T1-11", "T1", "反应釜加压、配气、加热标准段",
        "设计一个反应流程：先将反应釜加压至 1.5 MPa，再将气质流量计设为 50 ml/min，接着反应釜加热至 220℃ 持续 20 分钟。",
        dev_caps=[[41, "capability_2"], [38, "capability_1"], [41, "capability_1"]],
        params=[
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 1.5}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 50.0}},
            {"dev": 41, "cap": "capability_1", "params": {"parameter_1": 220.0, "parameter_2": 20}},
        ],
        order=[["dev:41:capability_2", "dev:38:capability_1"], ["dev:38:capability_1", "dev:41:capability_1"]],
    ))
    tasks.append(task(
        "T1-12", "T1", "双阀联动吹扫与流量设定",
        "设计一个管路吹扫流程：先打开电动阀，再打开电磁阀，接着设置气质流量计流量为 80 ml/min，最后依次关闭电磁阀和电动阀。",
        dev_caps=[[42, "capability_1"], [35, "capability_1"], [38, "capability_1"], [35, "capability_2"], [42, "capability_2"]],
        params=[{"dev": 38, "cap": "capability_1", "params": {"parameter_1": 80.0}}],
        order=[
            ["dev:42:capability_1", "dev:35:capability_1"],
            ["dev:35:capability_1", "dev:38:capability_1"],
            ["dev:38:capability_1", "dev:35:capability_2"],
            ["dev:35:capability_2", "dev:42:capability_2"],
        ],
    ))
    tasks.append(task(
        "T1-13", "T1", "预热伴热与反应釜加热协同",
        "设计一个高温催化实验流程：先将色谱仪伴热温度设为 200℃，再将热阱设为 180℃，之后反应釜加压至 0.8 MPa 并加热到 260℃ 持续 30 分钟。",
        dev_caps=[[40, "capability_1"], [37, "capability_1"], [41, "capability_2"], [41, "capability_1"]],
        params=[
            {"dev": 40, "cap": "capability_1", "params": {"parameter_1": 200.0}},
            {"dev": 37, "cap": "capability_1", "params": {"parameter_1": 180.0}},
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 0.8}},
            {"dev": 41, "cap": "capability_1", "params": {"parameter_1": 260.0, "parameter_2": 30}},
        ],
        order=[
            ["dev:40:capability_1", "dev:37:capability_1"],
            ["dev:37:capability_1", "dev:41:capability_2"],
            ["dev:41:capability_2", "dev:41:capability_1"],
        ],
    ))
    tasks.append(task(
        "T1-14", "T1", "反应釜停热停压与关阀收尾",
        "设计一个反应安全收尾流程：先停止反应釜加热，再停止反应釜加压，接着将气质流量计调至 0 ml/min，最后关闭电动阀。",
        dev_caps=[[41, "capability_3"], [41, "capability_5"], [38, "capability_1"], [42, "capability_2"]],
        params=[{"dev": 38, "cap": "capability_1", "params": {"parameter_1": 0.0}}],
        order=[
            ["dev:41:capability_3", "dev:41:capability_5"],
            ["dev:41:capability_5", "dev:38:capability_1"],
            ["dev:38:capability_1", "dev:42:capability_2"],
        ],
    ))
    tasks.append(task(
        "T1-15", "T1", "反应主体全段顺序流程（不含石英管装卸）",
        "设计一个完整的反应釜气路与加热顺序流程：先执行机械臂复位，再打开电磁阀并关闭电磁阀实现后半段快速通气，接着反应釜加压至 1.0 MPa，设置气质流量计为 35 ml/min，然后反应釜加热至 200℃ 持续 25 分钟，完成后停止加热，再打开电磁阀并将反应釜压力调至 0 MPa 泄压。",
        dev_caps=[
            [44, "capability_8"], [35, "capability_1"], [35, "capability_2"],
            [41, "capability_2"], [38, "capability_1"], [41, "capability_1"],
            [41, "capability_3"], [35, "capability_1"], [41, "capability_2"],
        ],
        params=[
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 1.0}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 35.0}},
            {"dev": 41, "cap": "capability_1", "params": {"parameter_1": 200.0, "parameter_2": 25}},
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 0.0}},
        ],
        order=[
            ["dev:44:capability_8", "dev:35:capability_1"],
            ["dev:35:capability_2", "dev:41:capability_2"],
            ["dev:41:capability_2", "dev:38:capability_1"],
            ["dev:38:capability_1", "dev:41:capability_1"],
            ["dev:41:capability_1", "dev:41:capability_3"],
        ],
    ))
    tasks.append(task(
        "T1-16", "T1", "机械臂夹具开合与复位",
        "设计一个机械臂自检流程：先机械臂复位，再以参数 1 打开夹具，随后以参数 1 关闭夹具。",
        dev_caps=[[44, "capability_8"], [44, "capability_9"], [44, "capability_10"]],
        params=[
            {"dev": 44, "cap": "capability_9", "params": {"parameter_1": 1}},
            {"dev": 44, "cap": "capability_10", "params": {"parameter_1": 1}},
        ],
        order=[["dev:44:capability_8", "dev:44:capability_9"], ["dev:44:capability_9", "dev:44:capability_10"]],
    ))
    tasks.append(task(
        "T1-17", "T1", "四通道气密连接器顺序视觉巡检",
        "设计一个巡检流程：依次调用摄像头检测气密连接器#1（编号1）、气密连接器#2（编号2）、气密连接器#3（编号3）和气密连接器#4（编号4）。",
        dev_caps=[[47, "capability_1"], [47, "capability_2"], [47, "capability_3"], [47, "capability_4"]],
        params=[
            {"dev": 47, "cap": "capability_1", "params": {"parameter_1": 1}},
            {"dev": 47, "cap": "capability_2", "params": {"parameter_1": 2}},
            {"dev": 47, "cap": "capability_3", "params": {"parameter_1": 3}},
            {"dev": 47, "cap": "capability_4", "params": {"parameter_1": 4}},
        ],
        order=[
            ["dev:47:capability_1", "dev:47:capability_2"],
            ["dev:47:capability_2", "dev:47:capability_3"],
            ["dev:47:capability_3", "dev:47:capability_4"],
        ],
    ))
    tasks.append(task(
        "T1-18", "T1", "保温箱与反应釜报警上限预置",
        "设计一个安全预置流程：先将保温箱报警温度设为 150℃，再将反应釜报警温度设为 350℃，然后启动保温箱保温至 90℃。",
        dev_caps=[[39, "capability_2"], [41, "capability_4"], [39, "capability_1"]],
        params=[
            {"dev": 39, "cap": "capability_2", "params": {"parameter_1": 150.0}},
            {"dev": 41, "cap": "capability_4", "params": {"parameter_1": 350.0}},
            {"dev": 39, "cap": "capability_1", "params": {"parameter_1": 90.0}},
        ],
        order=[["dev:39:capability_2", "dev:41:capability_4"], ["dev:41:capability_4", "dev:39:capability_1"]],
    ))
    tasks.append(task(
        "T1-19", "T1", "气密连接器打开与关闭循环",
        "设计一个连接器动作测试流程：先以电平 1 打开气密连接器，再以电平 1 闭合气密连接器，随后开启电动阀进行气路连通。",
        dev_caps=[[45, "capability_1"], [45, "capability_2"], [42, "capability_1"]],
        params=[
            {"dev": 45, "cap": "capability_1", "params": {"parameter_1": 1}},
            {"dev": 45, "cap": "capability_2", "params": {"parameter_1": 1}},
        ],
        order=[["dev:45:capability_1", "dev:45:capability_2"], ["dev:45:capability_2", "dev:42:capability_1"]],
    ))
    tasks.append(task(
        "T1-20", "T1", "PLC 接管与报警消音控制",
        "设计一个 PLC 告警处理流程：先获取 PLC 控制权，再执行报警消音（参数设为 true），之后取消报警消音（参数设为 true），最后释放控制权。",
        dev_caps=[[43, "capability_1"], [43, "capability_3"], [43, "capability_4"], [43, "capability_2"]],
        params=[
            {"dev": 43, "cap": "capability_3", "params": {"parameter_1": True}},
            {"dev": 43, "cap": "capability_4", "params": {"parameter_1": True}},
        ],
        order=[
            ["dev:43:capability_1", "dev:43:capability_3"],
            ["dev:43:capability_3", "dev:43:capability_4"],
            ["dev:43:capability_4", "dev:43:capability_2"],
        ],
    ))
    tasks.append(task(
        "T1-21", "T1", "热阱控温与气路配气协同",
        "设计一个流程：先设置热阱报警温度 260℃，再设置热阱目标温度 190℃，接着打开电磁阀并设置气质流量计流量为 25 ml/min。",
        dev_caps=[[37, "capability_2"], [37, "capability_1"], [35, "capability_1"], [38, "capability_1"]],
        params=[
            {"dev": 37, "cap": "capability_2", "params": {"parameter_1": 260.0}},
            {"dev": 37, "cap": "capability_1", "params": {"parameter_1": 190.0}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 25.0}},
        ],
        order=[
            ["dev:37:capability_2", "dev:37:capability_1"],
            ["dev:37:capability_1", "dev:35:capability_1"],
            ["dev:35:capability_1", "dev:38:capability_1"],
        ],
    ))
    tasks.append(task(
        "T1-22", "T1", "色谱仪伴热安全启动与气路通气",
        "设计一个色谱前处理流程：先设置色谱仪伴热报警温度 280℃，再设置伴热控温 210℃，随后打开电动阀并将气质流量计设为 45 ml/min。",
        dev_caps=[[40, "capability_2"], [40, "capability_1"], [42, "capability_1"], [38, "capability_1"]],
        params=[
            {"dev": 40, "cap": "capability_2", "params": {"parameter_1": 280.0}},
            {"dev": 40, "cap": "capability_1", "params": {"parameter_1": 210.0}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 45.0}},
        ],
        order=[
            ["dev:40:capability_2", "dev:40:capability_1"],
            ["dev:40:capability_1", "dev:42:capability_1"],
            ["dev:42:capability_1", "dev:38:capability_1"],
        ],
    ))
    tasks.append(task(
        "T1-23", "T1", "机械臂复位后气密闭合与气路吹扫",
        "设计一个装管后准备流程：先机械臂复位，再以电平 1 闭合气密连接器，接着打开电磁阀并关闭电磁阀快速通气，最后反应釜加压至 0.6 MPa。",
        dev_caps=[[44, "capability_8"], [45, "capability_2"], [35, "capability_1"], [35, "capability_2"], [41, "capability_2"]],
        params=[
            {"dev": 45, "cap": "capability_2", "params": {"parameter_1": 1}},
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 0.6}},
        ],
        order=[
            ["dev:44:capability_8", "dev:45:capability_2"],
            ["dev:45:capability_2", "dev:35:capability_1"],
            ["dev:35:capability_1", "dev:35:capability_2"],
            ["dev:35:capability_2", "dev:41:capability_2"],
        ],
    ))
    tasks.append(task(
        "T1-24", "T1", "机械臂急停与复位恢复",
        "设计一个紧急恢复流程：先触发机械臂急停，随后执行机械臂复位，再打开气动矫正器（开关电平 1）。",
        dev_caps=[[44, "capability_7"], [44, "capability_8"], [46, "capability_1"]],
        params=[{"dev": 46, "cap": "capability_1", "params": {"parameter_1": 1}}],
        order=[["dev:44:capability_7", "dev:44:capability_8"], ["dev:44:capability_8", "dev:46:capability_1"]],
    ))
    tasks.append(task(
        "T1-25", "T1", "PLC 接管驱动电动阀与反应釜加热",
        "设计一个流程：先获取 PLC 控制权并使能 2 号通道（控制模式 true），再打开电动阀，随后将反应釜加热至 160℃ 持续 12 分钟，最后停止加热。",
        dev_caps=[[43, "capability_1"], [43, "capability_5"], [42, "capability_1"], [41, "capability_1"], [41, "capability_3"]],
        params=[
            {"dev": 43, "cap": "capability_5", "params": {"parameter_1": 2, "parameter_2": True}},
            {"dev": 41, "cap": "capability_1", "params": {"parameter_1": 160.0, "parameter_2": 12}},
        ],
        order=[
            ["dev:43:capability_1", "dev:43:capability_5"],
            ["dev:43:capability_5", "dev:42:capability_1"],
            ["dev:42:capability_1", "dev:41:capability_1"],
            ["dev:41:capability_1", "dev:41:capability_3"],
        ],
    ))

    # =========================================================================
    # T2: 复杂参数配置与多段控制（20 项）
    # =========================================================================
    tasks.append(task(
        "T2-01", "T2", "反应釜两段程序升温",
        "设计一个反应釜两段程序升温流程：第一段加热到 100℃ 维持 10 分钟，第二段升温到 220℃ 维持 20 分钟（在同一个反应釜加热能力中配置多段参数）。",
        dev_caps=[[41, "capability_1"]],
        params=[{"dev": 41, "cap": "capability_1", "params": {
            "parameter_1": 100.0, "parameter_2": 10, "parameter_3": 220.0, "parameter_4": 20
        }}],
    ))
    tasks.append(task(
        "T2-02", "T2", "反应釜三段程序升温",
        "设计一个反应釜三段阶梯升温流程：第 1 段 80℃ 持续 5 分钟，第 2 段 160℃ 持续 15 分钟，第 3 段 300℃ 持续 30 分钟，完成后停止加热。",
        dev_caps=[[41, "capability_1"], [41, "capability_3"]],
        params=[{"dev": 41, "cap": "capability_1", "params": {
            "parameter_1": 80.0, "parameter_2": 5,
            "parameter_3": 160.0, "parameter_4": 15,
            "parameter_5": 300.0, "parameter_6": 30,
        }}],
        order=[["dev:41:capability_1", "dev:41:capability_3"]],
    ))
    tasks.append(task(
        "T2-03", "T2", "反应釜四段程序升温与报警预置",
        "设计一个流程：先将反应釜报警温度设为 420℃，再启动四段程序升温：100℃(10分钟)→180℃(15分钟)→260℃(20分钟)→350℃(25分钟)。",
        dev_caps=[[41, "capability_4"], [41, "capability_1"]],
        params=[
            {"dev": 41, "cap": "capability_4", "params": {"parameter_1": 420.0}},
            {"dev": 41, "cap": "capability_1", "params": {
                "parameter_1": 100.0, "parameter_2": 10,
                "parameter_3": 180.0, "parameter_4": 15,
                "parameter_5": 260.0, "parameter_6": 20,
                "parameter_7": 350.0, "parameter_8": 25,
            }},
        ],
        order=[["dev:41:capability_4", "dev:41:capability_1"]],
    ))
    tasks.append(task(
        "T2-04", "T2", "反应釜五段程序升温",
        "设计一个反应釜五段程序升温流程：50℃(5分钟)、120℃(10分钟)、200℃(15分钟)、280℃(20分钟)、320℃(30分钟)。",
        dev_caps=[[41, "capability_1"]],
        params=[{"dev": 41, "cap": "capability_1", "params": {
            "parameter_1": 50.0, "parameter_2": 5,
            "parameter_3": 120.0, "parameter_4": 10,
            "parameter_5": 200.0, "parameter_6": 15,
            "parameter_7": 280.0, "parameter_8": 20,
            "parameter_9": 320.0, "parameter_10": 30,
        }}],
    ))
    tasks.append(task(
        "T2-05", "T2", "反应釜两段升温加压配气",
        "设计一个催化加氢流程：反应釜先设报警温度 380℃、加压至 2.0 MPa，气质流量计设为 75.5 ml/min，再执行两段升温：150℃ 持续 10 分钟、310℃ 持续 40 分钟。",
        dev_caps=[[41, "capability_4"], [41, "capability_2"], [38, "capability_1"], [41, "capability_1"]],
        params=[
            {"dev": 41, "cap": "capability_4", "params": {"parameter_1": 380.0}},
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 2.0}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 75.5}},
            {"dev": 41, "cap": "capability_1", "params": {
                "parameter_1": 150.0, "parameter_2": 10, "parameter_3": 310.0, "parameter_4": 40
            }},
        ],
        order=[["dev:41:capability_2", "dev:38:capability_1"], ["dev:38:capability_1", "dev:41:capability_1"]],
    ))
    tasks.append(task(
        "T2-06", "T2", "机械臂三轴精确定位移动",
        "设计一个机械臂定位流程：先复位，再依次将左右轴（目标轴 1）移动到脉冲位置 12000，前后轴（目标轴 2）移动到脉冲位置 8500，上下轴（目标轴 3）移动到脉冲位置 4200。",
        dev_caps=[[44, "capability_8"], [44, "capability_3"], [44, "capability_2"], [44, "capability_1"]],
        params=[
            {"dev": 44, "cap": "capability_3", "params": {"parameter_1": 1, "parameter_2": 12000}},
            {"dev": 44, "cap": "capability_2", "params": {"parameter_1": 2, "parameter_2": 8500}},
            {"dev": 44, "cap": "capability_1", "params": {"parameter_1": 3, "parameter_2": 4200}},
        ],
        order=[
            ["dev:44:capability_8", "dev:44:capability_3"],
            ["dev:44:capability_3", "dev:44:capability_2"],
            ["dev:44:capability_2", "dev:44:capability_1"],
        ],
    ))
    tasks.append(task(
        "T2-07", "T2", "机械臂抓取与提升自定义序列",
        "设计一个抓取流程：机械臂先打开夹具（参数 1），上下移动到目标轴 3 脉冲 6000，关闭夹具（参数 1），再上下移动到目标轴 3 脉冲 500。",
        dev_caps=[[44, "capability_9"], [44, "capability_1"], [44, "capability_10"], [44, "capability_1"]],
        params=[
            {"dev": 44, "cap": "capability_9", "params": {"parameter_1": 1}},
            {"dev": 44, "cap": "capability_1", "params": {"parameter_1": 3, "parameter_2": 6000}},
            {"dev": 44, "cap": "capability_10", "params": {"parameter_1": 1}},
            {"dev": 44, "cap": "capability_1", "params": {"parameter_1": 3, "parameter_2": 500}},
        ],
        order=[["dev:44:capability_9", "dev:44:capability_1"], ["dev:44:capability_1", "dev:44:capability_10"]],
    ))
    tasks.append(task(
        "T2-08", "T2", "机械臂三轴点动微调",
        "设计一个机械臂微调流程：先左右点动（目标轴 1，方向 1），再前后点动（目标轴 2，方向 -1），最后上下点动（目标轴 3，方向 1）。",
        dev_caps=[[44, "capability_6"], [44, "capability_5"], [44, "capability_4"]],
        params=[
            {"dev": 44, "cap": "capability_6", "params": {"parameter_1": 1, "parameter_2": 1}},
            {"dev": 44, "cap": "capability_5", "params": {"parameter_1": 2, "parameter_2": -1}},
            {"dev": 44, "cap": "capability_4", "params": {"parameter_1": 3, "parameter_2": 1}},
        ],
        order=[["dev:44:capability_6", "dev:44:capability_5"], ["dev:44:capability_5", "dev:44:capability_4"]],
    ))
    tasks.append(task(
        "T2-09", "T2", "PLC 多通道使能与关闭",
        "设计一个 PLC 通道切换流程：获取控制权后，依次使能通道 1（true）、使能通道 3（true）、关闭通道 5（false），最后释放控制权。",
        dev_caps=[[43, "capability_1"], [43, "capability_5"], [43, "capability_5"], [43, "capability_5"], [43, "capability_2"]],
        params=[
            {"dev": 43, "cap": "capability_5", "params": {"parameter_1": 1, "parameter_2": True}},
            {"dev": 43, "cap": "capability_5", "params": {"parameter_1": 3, "parameter_2": True}},
            {"dev": 43, "cap": "capability_5", "params": {"parameter_1": 5, "parameter_2": False}},
        ],
        order=[["dev:43:capability_1", "dev:43:capability_5"], ["dev:43:capability_5", "dev:43:capability_2"]],
    ))
    tasks.append(task(
        "T2-10", "T2", "PLC 通道使能与报警消音联动",
        "设计一个流程：获取 PLC 控制权，打开报警消音（true），使能通道 4（true），再取消报警消音（true）。",
        dev_caps=[[43, "capability_1"], [43, "capability_3"], [43, "capability_5"], [43, "capability_4"]],
        params=[
            {"dev": 43, "cap": "capability_3", "params": {"parameter_1": True}},
            {"dev": 43, "cap": "capability_5", "params": {"parameter_1": 4, "parameter_2": True}},
            {"dev": 43, "cap": "capability_4", "params": {"parameter_1": True}},
        ],
        order=[["dev:43:capability_1", "dev:43:capability_3"], ["dev:43:capability_3", "dev:43:capability_5"]],
    ))
    tasks.append(task(
        "T2-11", "T2", "三台温控设备的报警上限与目标温度全配置",
        "设计一个流程：分别将热阱报警温度设为 280℃、目标温度设为 210.5℃；将保温箱报警温度设为 140℃、保温温度设为 85.5℃；将色谱仪伴热报警温度设为 300℃、伴热控温设为 240.0℃。",
        dev_caps=[
            [37, "capability_2"], [37, "capability_1"],
            [39, "capability_2"], [39, "capability_1"],
            [40, "capability_2"], [40, "capability_1"],
        ],
        params=[
            {"dev": 37, "cap": "capability_2", "params": {"parameter_1": 280.0}},
            {"dev": 37, "cap": "capability_1", "params": {"parameter_1": 210.5}},
            {"dev": 39, "cap": "capability_2", "params": {"parameter_1": 140.0}},
            {"dev": 39, "cap": "capability_1", "params": {"parameter_1": 85.5}},
            {"dev": 40, "cap": "capability_2", "params": {"parameter_1": 300.0}},
            {"dev": 40, "cap": "capability_1", "params": {"parameter_1": 240.0}},
        ],
    ))
    tasks.append(task(
        "T2-12", "T2", "阶梯气流量调节",
        "设计一个变流量吹扫流程：先打开电磁阀，然后依次将气质流量计设为 20.0 ml/min、55.5 ml/min、100.0 ml/min，最后将流量归零（0.0 ml/min）并关闭电磁阀。",
        dev_caps=[[35, "capability_1"], [38, "capability_1"], [38, "capability_1"], [38, "capability_1"], [38, "capability_1"], [35, "capability_2"]],
        params=[
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 20.0}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 55.5}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 100.0}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 0.0}},
        ],
        order=[["dev:35:capability_1", "dev:38:capability_1"], ["dev:38:capability_1", "dev:35:capability_2"]],
    ))
    tasks.append(task(
        "T2-13", "T2", "反应釜分段升压与降压测试",
        "设计一个反应釜耐压测试流程：依次加压至 0.5 MPa、1.5 MPa、2.5 MPa，随后降压调至 0.0 MPa 并停止加压。",
        dev_caps=[[41, "capability_2"], [41, "capability_2"], [41, "capability_2"], [41, "capability_2"], [41, "capability_5"]],
        params=[
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 0.5}},
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 1.5}},
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 2.5}},
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 0.0}},
        ],
        order=[["dev:41:capability_2", "dev:41:capability_5"]],
    ))
    tasks.append(task(
        "T2-14", "T2", "反应釜三段降温/恒温曲线",
        "设计一个程序控温流程：反应釜以三段参数运行：第 1 段 250℃ 持续 15 分钟，第 2 段 180℃ 持续 10 分钟，第 3 段 90℃ 持续 8 分钟。",
        dev_caps=[[41, "capability_1"]],
        params=[{"dev": 41, "cap": "capability_1", "params": {
            "parameter_1": 250.0, "parameter_2": 15,
            "parameter_3": 180.0, "parameter_4": 10,
            "parameter_5": 90.0, "parameter_6": 8,
        }}],
    ))
    tasks.append(task(
        "T2-15", "T2", "气密连接器与气动矫正器交替电平控制",
        "设计一个工装校准流程：以开关电平 1 打开气动矫正器，以输出电平 1 打开气密连接器，再以输出电平 0 闭合气密连接器，最后以开关电平 0 关闭气动矫正器。",
        dev_caps=[[46, "capability_1"], [45, "capability_1"], [45, "capability_2"], [46, "capability_2"]],
        params=[
            {"dev": 46, "cap": "capability_1", "params": {"parameter_1": 1}},
            {"dev": 45, "cap": "capability_1", "params": {"parameter_1": 1}},
            {"dev": 45, "cap": "capability_2", "params": {"parameter_1": 0}},
            {"dev": 46, "cap": "capability_2", "params": {"parameter_1": 0}},
        ],
        order=[
            ["dev:46:capability_1", "dev:45:capability_1"],
            ["dev:45:capability_1", "dev:45:capability_2"],
            ["dev:45:capability_2", "dev:46:capability_2"],
        ],
    ))
    tasks.append(task(
        "T2-16", "T2", "反应釜低温预处理与高温活化两段升温",
        "设计一个催化剂活化流程：先开电动阀，设气质流量计 30 ml/min，反应釜设报警温度 450℃ 后执行两段升温：120℃ 持续 30 分钟、400℃ 持续 60 分钟。",
        dev_caps=[[42, "capability_1"], [38, "capability_1"], [41, "capability_4"], [41, "capability_1"]],
        params=[
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 30.0}},
            {"dev": 41, "cap": "capability_4", "params": {"parameter_1": 450.0}},
            {"dev": 41, "cap": "capability_1", "params": {
                "parameter_1": 120.0, "parameter_2": 30, "parameter_3": 400.0, "parameter_4": 60
            }},
        ],
        order=[["dev:42:capability_1", "dev:38:capability_1"], ["dev:41:capability_4", "dev:41:capability_1"]],
    ))
    tasks.append(task(
        "T2-17", "T2", "机械臂精准对接摄像头检测",
        "设计一个对接检测流程：机械臂左右轴（轴 1）移动到 5000、前后轴（轴 2）移动到 3000，闭合气密连接器（电平 1），然后摄像头检测气密连接器#2（编号 2）。",
        dev_caps=[[44, "capability_3"], [44, "capability_2"], [45, "capability_2"], [47, "capability_2"]],
        params=[
            {"dev": 44, "cap": "capability_3", "params": {"parameter_1": 1, "parameter_2": 5000}},
            {"dev": 44, "cap": "capability_2", "params": {"parameter_1": 2, "parameter_2": 3000}},
            {"dev": 45, "cap": "capability_2", "params": {"parameter_1": 1}},
            {"dev": 47, "cap": "capability_2", "params": {"parameter_1": 2}},
        ],
        order=[["dev:44:capability_3", "dev:44:capability_2"], ["dev:45:capability_2", "dev:47:capability_2"]],
    ))
    tasks.append(task(
        "T2-18", "T2", "高压高温多段加氢反应",
        "设计一个高压反应流程：机械臂复位，开电磁阀再关电磁阀，反应釜加压至 3.2 MPa、气质流量计设为 120 ml/min，反应釜执行三段升温：110℃(10分钟)、210℃(20分钟)、290℃(45分钟)。",
        dev_caps=[[44, "capability_8"], [35, "capability_1"], [35, "capability_2"], [41, "capability_2"], [38, "capability_1"], [41, "capability_1"]],
        params=[
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 3.2}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 120.0}},
            {"dev": 41, "cap": "capability_1", "params": {
                "parameter_1": 110.0, "parameter_2": 10,
                "parameter_3": 210.0, "parameter_4": 20,
                "parameter_5": 290.0, "parameter_6": 45,
            }},
        ],
        order=[["dev:44:capability_8", "dev:35:capability_1"], ["dev:41:capability_2", "dev:38:capability_1"], ["dev:38:capability_1", "dev:41:capability_1"]],
    ))
    tasks.append(task(
        "T2-19", "T2", "PLC 全通道使能与温控初始化",
        "设计一个初始化流程：获取 PLC 控制权后依次使能通道 1（true）和通道 2（true），将热阱目标温度设为 135.5℃、保温箱设为 65.0℃。",
        dev_caps=[[43, "capability_1"], [43, "capability_5"], [43, "capability_5"], [37, "capability_1"], [39, "capability_1"]],
        params=[
            {"dev": 43, "cap": "capability_5", "params": {"parameter_1": 1, "parameter_2": True}},
            {"dev": 43, "cap": "capability_5", "params": {"parameter_1": 2, "parameter_2": True}},
            {"dev": 37, "cap": "capability_1", "params": {"parameter_1": 135.5}},
            {"dev": 39, "cap": "capability_1", "params": {"parameter_1": 65.0}},
        ],
        order=[["dev:43:capability_1", "dev:43:capability_5"]],
    ))
    tasks.append(task(
        "T2-20", "T2", "反应釜小数值微压与精细温度参数",
        "设计一个精细控温控压流程：反应釜加压至 0.25 MPa，气质流量计设为 12.5 ml/min，反应釜两段升温：65.5℃ 持续 8 分钟、95.5℃ 持续 12 分钟，结束后停止加热并停止加压。",
        dev_caps=[[41, "capability_2"], [38, "capability_1"], [41, "capability_1"], [41, "capability_3"], [41, "capability_5"]],
        params=[
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 0.25}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 12.5}},
            {"dev": 41, "cap": "capability_1", "params": {
                "parameter_1": 65.5, "parameter_2": 8, "parameter_3": 95.5, "parameter_4": 12
            }},
        ],
        order=[["dev:41:capability_2", "dev:41:capability_1"], ["dev:41:capability_1", "dev:41:capability_3"]],
    ))

    # =========================================================================
    # T3: 属性/状态映射与跨节点数据依赖（20 项）
    # =========================================================================
    tasks.append(task(
        "T3-01", "T3", "反应釜冷却至常温后开阀泄压",
        "设计一个带温度判断的泄压流程：反应釜先停止加热，并将反应釜当前温度通过数据端口传给分支节点；若温度 <= 30℃，则打开电磁阀并将反应釜压力调至 0 MPa；若温度 > 30℃，则直接结束（或等待后再处理）。",
        dev_caps=[[41, "capability_3"], [35, "capability_1"], [41, "capability_2"]],
        params=[{"dev": 41, "cap": "capability_2", "params": {"parameter_1": 0.0}}],
        attr_maps=[[41, "attribute_1"]],
        require_port=True, require_branch=True, branch_thresholds=[30.0],
        order=[["dev:41:capability_3", "dev:35:capability_1"], ["dev:35:capability_1", "dev:41:capability_2"]],
    ))
    tasks.append(task(
        "T3-02", "T3", "反应釜加热温度达标判断",
        "设计一个流程：反应釜加热至 200℃ 持续 15 分钟，将反应釜当前温度经数据端口传给分支节点；若温度 >= 195℃，则将气质流量计设为 50 ml/min；否则停止加热。",
        dev_caps=[[41, "capability_1"], [38, "capability_1"], [41, "capability_3"]],
        params=[
            {"dev": 41, "cap": "capability_1", "params": {"parameter_1": 200.0, "parameter_2": 15}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 50.0}},
        ],
        attr_maps=[[41, "attribute_1"]],
        require_port=True, require_branch=True, branch_thresholds=[195.0],
        order=[["dev:41:capability_1", "dev:38:capability_1"]],
    ))
    tasks.append(task(
        "T3-03", "T3", "反应釜压力达标后再开启配气与加热",
        "设计一个压力判断流程：反应釜加压至 1.5 MPa，将反应釜当前压力通过数据端口传给分支节点；若压力 >= 1.4 MPa，则设置气质流量计为 40 ml/min；若压力 < 1.4 MPa，则停止加压。",
        dev_caps=[[41, "capability_2"], [38, "capability_1"], [41, "capability_5"]],
        params=[
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 1.5}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 40.0}},
        ],
        attr_maps=[[41, "attribute_2"]],
        require_port=True, require_branch=True, branch_thresholds=[1.4],
        order=[["dev:41:capability_2", "dev:38:capability_1"]],
    ))
    tasks.append(task(
        "T3-04", "T3", "泄压压力归零确认分支",
        "设计一个安全泄压确认流程：反应釜调压至 0 MPa，将反应釜当前压力经数据端口传给分支节点；若压力 <= 0.05 MPa，则以电平 1 打开气密连接器；否则再次打开电磁阀泄压。",
        dev_caps=[[41, "capability_2"], [45, "capability_1"], [35, "capability_1"]],
        params=[
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 0.0}},
            {"dev": 45, "cap": "capability_1", "params": {"parameter_1": 1}},
        ],
        attr_maps=[[41, "attribute_2"]],
        require_port=True, require_branch=True, branch_thresholds=[0.05],
    ))
    tasks.append(task(
        "T3-05", "T3", "气质流量计流量达标分流",
        "设计一个流量检测分支流程：设置气质流量计流量为 60 ml/min，将实际气体流量经数据端口传给分支节点；若流量 >= 55 ml/min，则启动反应釜加热至 180℃ 持续 20 分钟；若流量 < 55 ml/min，则关闭电磁阀。",
        dev_caps=[[38, "capability_1"], [41, "capability_1"], [35, "capability_2"]],
        params=[
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 60.0}},
            {"dev": 41, "cap": "capability_1", "params": {"parameter_1": 180.0, "parameter_2": 20}},
        ],
        attr_maps=[[38, "attribute_1"]],
        require_port=True, require_branch=True, branch_thresholds=[55.0],
    ))
    tasks.append(task(
        "T3-06", "T3", "热阱温度达标后开启伴热",
        "设计一个热阱控温分支流程：设置热阱目标温度 160℃，将热阱当前温度通过数据端口传给分支节点；若温度 >= 155℃，则设置色谱仪伴热温度为 200℃；否则将热阱报警温度调至 220℃。",
        dev_caps=[[37, "capability_1"], [40, "capability_1"], [37, "capability_2"]],
        params=[
            {"dev": 37, "cap": "capability_1", "params": {"parameter_1": 160.0}},
            {"dev": 40, "cap": "capability_1", "params": {"parameter_1": 200.0}},
            {"dev": 37, "cap": "capability_2", "params": {"parameter_1": 220.0}},
        ],
        attr_maps=[[37, "attribute_1"]],
        require_port=True, require_branch=True, branch_thresholds=[155.0],
    ))
    tasks.append(task(
        "T3-07", "T3", "保温箱温度区间判断",
        "设计一个保温监测流程：设置保温箱保温温度 80℃，将保温箱当前温度经数据端口传给分支节点；若温度 >= 75℃，则打开电动阀；若温度 < 75℃，则关闭电动阀。",
        dev_caps=[[39, "capability_1"], [42, "capability_1"], [42, "capability_2"]],
        params=[{"dev": 39, "cap": "capability_1", "params": {"parameter_1": 80.0}}],
        attr_maps=[[39, "attribute_1"]],
        require_port=True, require_branch=True, branch_thresholds=[75.0],
    ))
    tasks.append(task(
        "T3-08", "T3", "色谱仪伴热温度达标开启分析气路",
        "设计一个伴热判断流程：设置色谱仪伴热控温 220℃，将其当前温度通过数据端口传给分支节点；若温度 >= 215℃，则打开电磁阀并设气质流量计为 30 ml/min；否则关闭电磁阀。",
        dev_caps=[[40, "capability_1"], [35, "capability_1"], [38, "capability_1"], [35, "capability_2"]],
        params=[
            {"dev": 40, "cap": "capability_1", "params": {"parameter_1": 220.0}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 30.0}},
        ],
        attr_maps=[[40, "attribute_1"]],
        require_port=True, require_branch=True, branch_thresholds=[215.0],
    ))
    tasks.append(task(
        "T3-09", "T3", "摄像头检测 1# 气密连接器布尔分支",
        "设计一个视觉质检流程：调用摄像头检测气密连接器#1（编号 1），将检测结果（BOOLEAN）经数据端口传给分支节点；若结果为 true，则打开电磁阀进行通气；若结果为 false，则以电平 1 重新闭合气密连接器。",
        dev_caps=[[47, "capability_1"], [35, "capability_1"], [45, "capability_2"]],
        params=[
            {"dev": 47, "cap": "capability_1", "params": {"parameter_1": 1}},
            {"dev": 45, "cap": "capability_2", "params": {"parameter_1": 1}},
        ],
        attr_maps=[[47, "attribute_1"]],
        require_port=True, require_branch=True, branch_thresholds=[True, False],
    ))
    tasks.append(task(
        "T3-10", "T3", "摄像头检测 2# 气密连接器分支",
        "设计一个流程：摄像头检测气密连接器#2（编号 2），把气密连接器#2检测结果经数据端口传给分支节点；若为 true，反应釜加压至 1.0 MPa；若为 false，机械臂急停。",
        dev_caps=[[47, "capability_2"], [41, "capability_2"], [44, "capability_7"]],
        params=[
            {"dev": 47, "cap": "capability_2", "params": {"parameter_1": 2}},
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 1.0}},
        ],
        attr_maps=[[47, "attribute_2"]],
        require_port=True, require_branch=True, branch_thresholds=[True, False],
    ))
    tasks.append(task(
        "T3-11", "T3", "摄像头检测 3# 气密连接器分支",
        "设计一个流程：摄像头检测气密连接器#3（编号 3），将气密连接器#3检测结果经数据端口送入分支节点；若为 true，打开电动阀；若为 false，打开气动矫正器（电平 1）。",
        dev_caps=[[47, "capability_3"], [42, "capability_1"], [46, "capability_1"]],
        params=[
            {"dev": 47, "cap": "capability_3", "params": {"parameter_1": 3}},
            {"dev": 46, "cap": "capability_1", "params": {"parameter_1": 1}},
        ],
        attr_maps=[[47, "attribute_3"]],
        require_port=True, require_branch=True, branch_thresholds=[True, False],
    ))
    tasks.append(task(
        "T3-12", "T3", "摄像头检测 4# 气密连接器分支",
        "设计一个流程：摄像头检测气密连接器#4（编号 4），将检测结果经数据端口传给分支节点；若为 true，设置气质流量计为 25 ml/min；若为 false，机械臂复位。",
        dev_caps=[[47, "capability_4"], [38, "capability_1"], [44, "capability_8"]],
        params=[
            {"dev": 47, "cap": "capability_4", "params": {"parameter_1": 4}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 25.0}},
        ],
        attr_maps=[[47, "attribute_4"]],
        require_port=True, require_branch=True, branch_thresholds=[True, False],
    ))
    tasks.append(task(
        "T3-13", "T3", "电磁阀开关状态反馈分支",
        "设计一个气路验证流程：打开电磁阀，将电磁阀当前状态（BOOLEAN）通过数据端口传给分支节点；若状态为 true，则反应釜加压至 0.8 MPa；若为 false，则关闭电动阀。",
        dev_caps=[[35, "capability_1"], [41, "capability_2"], [42, "capability_2"]],
        params=[{"dev": 41, "cap": "capability_2", "params": {"parameter_1": 0.8}}],
        attr_maps=[[35, "attribute_1"]],
        require_port=True, require_branch=True, branch_thresholds=[True, False],
    ))
    tasks.append(task(
        "T3-14", "T3", "电动阀状态反馈分支",
        "设计一个电动阀验证流程：打开电动阀，将其当前状态通过数据端口传给分支节点；若状态为 true，则将气质流量计设为 50 ml/min；若为 false，则打开电磁阀。",
        dev_caps=[[42, "capability_1"], [38, "capability_1"], [35, "capability_1"]],
        params=[{"dev": 38, "cap": "capability_1", "params": {"parameter_1": 50.0}}],
        attr_maps=[[42, "attribute_1"]],
        require_port=True, require_branch=True, branch_thresholds=[True, False],
    ))
    tasks.append(task(
        "T3-15", "T3", "气密连接器闭合状态反馈判断",
        "设计一个密封确认流程：以电平 1 闭合气密连接器，将其闭合状态（BOOLEAN）通过数据端口传给分支节点；若为 true，反应釜加压至 1.8 MPa；若为 false，执行气动矫正器打开（电平 1）。",
        dev_caps=[[45, "capability_2"], [41, "capability_2"], [46, "capability_1"]],
        params=[
            {"dev": 45, "cap": "capability_2", "params": {"parameter_1": 1}},
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 1.8}},
            {"dev": 46, "cap": "capability_1", "params": {"parameter_1": 1}},
        ],
        attr_maps=[[45, "attribute_1"]],
        require_port=True, require_branch=True, branch_thresholds=[True, False],
    ))
    tasks.append(task(
        "T3-16", "T3", "PLC 控制权限反馈分支",
        "设计一个权限校验流程：PLC 执行获取控制权，将控制权限属性（attribute_1, BOOLEAN）经数据端口传给分支节点；若为 true，则使能通道 1（控制模式 true）；若为 false，则执行报警消音（true）。",
        dev_caps=[[43, "capability_1"], [43, "capability_5"], [43, "capability_3"]],
        params=[
            {"dev": 43, "cap": "capability_5", "params": {"parameter_1": 1, "parameter_2": True}},
            {"dev": 43, "cap": "capability_3", "params": {"parameter_1": True}},
        ],
        attr_maps=[[43, "attribute_1"]],
        require_port=True, require_branch=True, branch_thresholds=[True, False],
    ))
    tasks.append(task(
        "T3-17", "T3", "机械臂膨胀夹具状态确认分支",
        "设计一个夹持确认流程：机械臂关闭夹具（参数 1），将膨胀夹具状态（attribute_7, BOOLEAN）经数据端口传给分支节点；若为 true，则上下轴（轴 3）移动到脉冲位置 1000；若为 false，则执行机械臂复位。",
        dev_caps=[[44, "capability_10"], [44, "capability_1"], [44, "capability_8"]],
        params=[
            {"dev": 44, "cap": "capability_10", "params": {"parameter_1": 1}},
            {"dev": 44, "cap": "capability_1", "params": {"parameter_1": 3, "parameter_2": 1000}},
        ],
        attr_maps=[[44, "attribute_7"]],
        require_port=True, require_branch=True, branch_thresholds=[True, False],
    ))
    tasks.append(task(
        "T3-18", "T3", "反应釜温度过高安全分流",
        "设计一个超温处置流程：反应釜加热到 280℃ 持续 20 分钟，将反应釜当前温度通过数据端口传给分支节点；若温度 > 300℃，则立即停止加热并打开电磁阀；若温度 <= 300℃，则设置气质流量计为 30 ml/min。",
        dev_caps=[[41, "capability_1"], [41, "capability_3"], [35, "capability_1"], [38, "capability_1"]],
        params=[
            {"dev": 41, "cap": "capability_1", "params": {"parameter_1": 280.0, "parameter_2": 20}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 30.0}},
        ],
        attr_maps=[[41, "attribute_1"]],
        require_port=True, require_branch=True, branch_thresholds=[300.0],
    ))
    tasks.append(task(
        "T3-19", "T3", "反应釜温度状态分区 stateMapping 判断",
        "设计一个基于设备运行状态的判断流程：反应釜加热至 150℃ 持续 10 分钟，在加热节点通过 stateMapping 映射反应釜状态机的“温度”分区（STRING）并经数据端口传给分支节点；若状态等于“保温中”，则开启电动阀；否则停止加热。",
        dev_caps=[[41, "capability_1"], [42, "capability_1"], [41, "capability_3"]],
        params=[{"dev": 41, "cap": "capability_1", "params": {"parameter_1": 150.0, "parameter_2": 10}}],
        state_maps=[[41, "温度"]],
        require_port=True, require_branch=True, branch_thresholds=["保温中"],
    ))
    tasks.append(task(
        "T3-20", "T3", "反应釜压力状态分区 stateMapping 判断",
        "设计一个基于保压状态的判断流程：反应釜加压至 1.2 MPa，通过 stateMapping 映射反应釜状态机的“压力”分区（STRING）并经数据端口传给分支节点；若状态等于“保压中”，则启动反应釜加热至 210℃ 持续 15 分钟；否则停止加压。",
        dev_caps=[[41, "capability_2"], [41, "capability_1"], [41, "capability_5"]],
        params=[
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 1.2}},
            {"dev": 41, "cap": "capability_1", "params": {"parameter_1": 210.0, "parameter_2": 15}},
        ],
        state_maps=[[41, "压力"]],
        require_port=True, require_branch=True, branch_thresholds=["保压中"],
    ))

    # =========================================================================
    # T4: 分支、汇聚与子流程复用（25 项，含压轴 11 步全流程自动化催化实验 T4-25）
    # =========================================================================
    tasks.append(task(
        "T4-01", "T4", "热阱与保温箱并行预热后汇聚启动反应釜",
        "设计一个并行预热汇聚流程：同时并行启动热阱（目标温度 180℃）和保温箱（保温温度 80℃），待两者通过聚合节点汇聚完成后，再启动反应釜加热至 220℃ 持续 20 分钟。",
        dev_caps=[[37, "capability_1"], [39, "capability_1"], [41, "capability_1"]],
        params=[
            {"dev": 37, "cap": "capability_1", "params": {"parameter_1": 180.0}},
            {"dev": 39, "cap": "capability_1", "params": {"parameter_1": 80.0}},
            {"dev": 41, "cap": "capability_1", "params": {"parameter_1": 220.0, "parameter_2": 20}},
        ],
        require_aggregate=True, min_agg_inputs=2,
        order=[["dev:37:capability_1", "dev:41:capability_1"], ["dev:39:capability_1", "dev:41:capability_1"]],
    ))
    tasks.append(task(
        "T4-02", "T4", "三路温控设备并行预热汇聚",
        "设计一个三路并行预热流程：同时设置热阱 160℃、保温箱 70℃、色谱仪伴热 200℃，通过聚合节点（汇聚 3 路）等待全部完成后，设置气质流量计为 40 ml/min。",
        dev_caps=[[37, "capability_1"], [39, "capability_1"], [40, "capability_1"], [38, "capability_1"]],
        params=[
            {"dev": 37, "cap": "capability_1", "params": {"parameter_1": 160.0}},
            {"dev": 39, "cap": "capability_1", "params": {"parameter_1": 70.0}},
            {"dev": 40, "cap": "capability_1", "params": {"parameter_1": 200.0}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 40.0}},
        ],
        require_aggregate=True, min_agg_inputs=3,
        order=[
            ["dev:37:capability_1", "dev:38:capability_1"],
            ["dev:39:capability_1", "dev:38:capability_1"],
            ["dev:40:capability_1", "dev:38:capability_1"],
        ],
    ))
    tasks.append(task(
        "T4-03", "T4", "机械臂复位与 PLC 接管并行准备后汇聚",
        "设计一个系统启动准备流程：并行执行机械臂复位和 PLC 获取控制权，经聚合节点汇聚后再打开电磁阀。",
        dev_caps=[[44, "capability_8"], [43, "capability_1"], [35, "capability_1"]],
        require_aggregate=True, min_agg_inputs=2,
        order=[["dev:44:capability_8", "dev:35:capability_1"], ["dev:43:capability_1", "dev:35:capability_1"]],
    ))
    tasks.append(task(
        "T4-04", "T4", "并行加压与配气后汇聚启动加热",
        "设计一个流程：并行执行反应釜加压（1.5 MPa）与气质流量计设定（50 ml/min），通过聚合节点汇聚后再启动反应釜加热至 250℃ 持续 30 分钟。",
        dev_caps=[[41, "capability_2"], [38, "capability_1"], [41, "capability_1"]],
        params=[
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 1.5}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 50.0}},
            {"dev": 41, "cap": "capability_1", "params": {"parameter_1": 250.0, "parameter_2": 30}},
        ],
        require_aggregate=True, min_agg_inputs=2,
        order=[["dev:41:capability_2", "dev:41:capability_1"], ["dev:38:capability_1", "dev:41:capability_1"]],
    ))
    tasks.append(task(
        "T4-05", "T4", "双路气路阀并行开启汇聚后吹扫",
        "设计一个流程：并行打开电磁阀与电动阀，经聚合节点汇聚后将气质流量计设为 90 ml/min。",
        dev_caps=[[35, "capability_1"], [42, "capability_1"], [38, "capability_1"]],
        params=[{"dev": 38, "cap": "capability_1", "params": {"parameter_1": 90.0}}],
        require_aggregate=True, min_agg_inputs=2,
        order=[["dev:35:capability_1", "dev:38:capability_1"], ["dev:42:capability_1", "dev:38:capability_1"]],
    ))
    tasks.append(task(
        "T4-06", "T4", "分支后互斥汇聚继续收尾（菱形结构）",
        "设计一个菱形分支汇聚流程：反应釜加热至 180℃ 持续 10 分钟后，将当前温度经数据端口送入分支节点；若温度 >= 175℃ 则设置气质流量计为 50 ml/min，若温度 < 175℃ 则设置气质流量计为 20 ml/min；两条互斥分支经聚合节点（汇聚门槛为 1）汇合后，统一停止反应釜加热。",
        dev_caps=[[41, "capability_1"], [38, "capability_1"], [38, "capability_1"], [41, "capability_3"]],
        params=[
            {"dev": 41, "cap": "capability_1", "params": {"parameter_1": 180.0, "parameter_2": 10}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 50.0}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 20.0}},
        ],
        attr_maps=[[41, "attribute_1"]],
        require_port=True, require_branch=True, branch_thresholds=[175.0],
        require_aggregate=True, min_agg_inputs=2,
        order=[["dev:41:capability_1", "dev:41:capability_3"]],
    ))
    tasks.append(task(
        "T4-07", "T4", "压力分支菱形汇聚泄压",
        "设计一个压力分支汇聚流程：反应釜加压至 2.0 MPa，将当前压力经数据端口传给分支节点；若压力 >= 1.8 MPa 则加热至 240℃ 持续 20 分钟，否则加热至 160℃ 持续 10 分钟；两分支通过聚合节点（门槛 1）汇合后，统一打开电磁阀并将压力调至 0 MPa。",
        dev_caps=[[41, "capability_2"], [41, "capability_1"], [41, "capability_1"], [35, "capability_1"], [41, "capability_2"]],
        params=[
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 2.0}},
            {"dev": 41, "cap": "capability_1", "params": {"parameter_1": 240.0, "parameter_2": 20}},
            {"dev": 41, "cap": "capability_1", "params": {"parameter_1": 160.0, "parameter_2": 10}},
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 0.0}},
        ],
        attr_maps=[[41, "attribute_2"]],
        require_port=True, require_branch=True, branch_thresholds=[1.8],
        require_aggregate=True, min_agg_inputs=2,
    ))
    tasks.append(task(
        "T4-08", "T4", "视觉检测分支后汇聚记录",
        "设计一个质检汇聚流程：摄像头检测气密连接器#1（编号 1），将检测结果经数据端口传给分支节点；若为 true 则打开电磁阀，若为 false 则闭合气密连接器（电平 1）；两条分支经聚合节点（门槛 1）汇合后执行机械臂复位。",
        dev_caps=[[47, "capability_1"], [35, "capability_1"], [45, "capability_2"], [44, "capability_8"]],
        params=[
            {"dev": 47, "cap": "capability_1", "params": {"parameter_1": 1}},
            {"dev": 45, "cap": "capability_2", "params": {"parameter_1": 1}},
        ],
        attr_maps=[[47, "attribute_1"]],
        require_port=True, require_branch=True, branch_thresholds=[True, False],
        require_aggregate=True, min_agg_inputs=2,
    ))
    tasks.append(task(
        "T4-09", "T4", "并行停止加热与停止加压后汇聚泄压",
        "设计一个安全停机汇聚流程：并行执行反应釜停止加热和反应釜停止加压，通过聚合节点汇聚后，打开电磁阀并关闭电动阀。",
        dev_caps=[[41, "capability_3"], [41, "capability_5"], [35, "capability_1"], [42, "capability_2"]],
        require_aggregate=True, min_agg_inputs=2,
        order=[["dev:41:capability_3", "dev:35:capability_1"], ["dev:41:capability_5", "dev:35:capability_1"]],
    ))
    tasks.append(task(
        "T4-10", "T4", "热阱与伴热报警上限并行预置后汇聚加热",
        "设计一个流程：并行设置热阱报警温度 260℃ 和色谱仪伴热报警温度 280℃，经聚合节点汇聚后再启动反应釜加热至 200℃ 持续 15 分钟。",
        dev_caps=[[37, "capability_2"], [40, "capability_2"], [41, "capability_1"]],
        params=[
            {"dev": 37, "cap": "capability_2", "params": {"parameter_1": 260.0}},
            {"dev": 40, "cap": "capability_2", "params": {"parameter_1": 280.0}},
            {"dev": 41, "cap": "capability_1", "params": {"parameter_1": 200.0, "parameter_2": 15}},
        ],
        require_aggregate=True, min_agg_inputs=2,
    ))

    # --- SUBFLOW_NODE 复用类（T4-11 ~ T4-25）---
    tasks.append(task(
        "T4-11", "T4", "复用子流程完成 1# 通道石英管装填",
        "设计一个石英管自动装填流程，复用已有 ACTIVE 子流程：先拿取（1，1）石英管至最高点，再将新拿取的石英管放入1#通道，最后将1#通道气密连接器放回。",
        subflows=[101, 102, 100],
        order=[["sub:101", "sub:102"], ["sub:102", "sub:100"]],
    ))
    tasks.append(task(
        "T4-12", "T4", "复用子流程完成 1# 通道石英管取出放回",
        "设计一个石英管自动取出放回流程，复用已有 ACTIVE 子流程：先将1#通道气密连接器打开，再拿取1#通道石英管至最高点，最后将石英管放到（1，1）。",
        subflows=[99, 103, 104],
        order=[["sub:99", "sub:103"], ["sub:103", "sub:104"]],
    ))
    tasks.append(task(
        "T4-13", "T4", "开盖→装管→盖盖→复位准备流程",
        "设计一个装管准备流程，复用已有子流程：先将1#通道气密连接器打开，再拿取（1，1）石英管至最高点，放入1#通道，将1#通道气密连接器放回，最后执行机械臂复位。",
        subflows=[99, 101, 102, 100],
        dev_caps=[[44, "capability_8"]],
        order=[["sub:99", "sub:101"], ["sub:101", "sub:102"], ["sub:102", "sub:100"], ["sub:100", "dev:44:capability_8"]],
    ))
    tasks.append(task(
        "T4-14", "T4", "装填石英管后气路吹扫与加压",
        "设计一个实验前准备流程：先复用已有子流程装填石英管（拿取(1,1)石英管至最高点→放入1#通道→将1#通道气密连接器放回），然后机械臂复位，接着打开电磁阀再关闭电磁阀快速通气，最后反应釜加压至 1.0 MPa。",
        subflows=[101, 102, 100],
        dev_caps=[[44, "capability_8"], [35, "capability_1"], [35, "capability_2"], [41, "capability_2"]],
        params=[{"dev": 41, "cap": "capability_2", "params": {"parameter_1": 1.0}}],
        order=[["sub:100", "dev:44:capability_8"], ["dev:44:capability_8", "dev:35:capability_1"], ["dev:35:capability_2", "dev:41:capability_2"]],
    ))
    tasks.append(task(
        "T4-15", "T4", "泄压后自动取出并放回石英管",
        "设计一个反应后卸载流程：先打开电磁阀，将反应釜压力调至 0 MPa 完成泄压，然后复用已有子流程打开1#通道气密连接器、拿取1#通道石英管至最高点，并将石英管放到（1，1）。",
        subflows=[99, 103, 104],
        dev_caps=[[35, "capability_1"], [41, "capability_2"]],
        params=[{"dev": 41, "cap": "capability_2", "params": {"parameter_1": 0.0}}],
        order=[["dev:35:capability_1", "dev:41:capability_2"], ["dev:41:capability_2", "sub:99"], ["sub:99", "sub:103"], ["sub:103", "sub:104"]],
    ))
    tasks.append(task(
        "T4-16", "T4", "装管→单段加热→取管简化闭环",
        "设计一个简化实验闭环：先复用子流程拿取(1,1)石英管至最高点、放入1#通道、放回1#通道气密连接器；然后反应釜加热至 150℃ 持续 15 分钟并停止加热；最后复用子流程打开1#通道气密连接器、拿取1#通道石英管至最高点、放回(1,1)。",
        subflows=[101, 102, 100, 99, 103, 104],
        dev_caps=[[41, "capability_1"], [41, "capability_3"]],
        params=[{"dev": 41, "cap": "capability_1", "params": {"parameter_1": 150.0, "parameter_2": 15}}],
        order=[["sub:100", "dev:41:capability_1"], ["dev:41:capability_1", "dev:41:capability_3"], ["dev:41:capability_3", "sub:99"]],
    ))
    tasks.append(task(
        "T4-17", "T4", "视觉检测通过后再装填石英管",
        "设计一个带视觉检查的流程：先调用已有子流程放回1#通道气密连接器，再用摄像头检测气密连接器#1（编号 1），将检测结果经数据端口传给分支节点；若为 true 则反应釜加压至 1.2 MPa，若为 false 则复用子流程将1#通道气密连接器打开。",
        subflows=[100, 99],
        dev_caps=[[47, "capability_1"], [41, "capability_2"]],
        params=[
            {"dev": 47, "cap": "capability_1", "params": {"parameter_1": 1}},
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 1.2}},
        ],
        attr_maps=[[47, "attribute_1"]],
        require_port=True, require_branch=True, branch_thresholds=[True, False],
        order=[["sub:100", "dev:47:capability_1"]],
    ))
    tasks.append(task(
        "T4-18", "T4", "冷却常温分支后自动放回石英管",
        "设计一个安全卸管流程：反应釜先停止加热并将当前温度经数据端口传给分支节点；若温度 <= 30℃，则打开电磁阀、将反应釜调压至 0 MPa，并复用子流程打开1#通道气密连接器、拿取1#通道石英管至最高点、放到(1,1)；若温度 > 30℃，则直接打开电磁阀。",
        subflows=[99, 103, 104],
        dev_caps=[[41, "capability_3"], [35, "capability_1"], [41, "capability_2"]],
        params=[{"dev": 41, "cap": "capability_2", "params": {"parameter_1": 0.0}}],
        attr_maps=[[41, "attribute_1"]],
        require_port=True, require_branch=True, branch_thresholds=[30.0],
        order=[["dev:41:capability_2", "sub:99"], ["sub:99", "sub:103"], ["sub:103", "sub:104"]],
    ))
    tasks.append(task(
        "T4-19", "T4", "装填石英管与热阱预热并行汇聚",
        "设计一个提速实验流程：并行执行两路操作——一路复用子流程完成装管（101 拿取(1,1)石英管→102 放入1#通道→100 放回气密连接器），另一路将热阱目标温度设为 170℃；两路经聚合节点汇聚后，设置气质流量计为 45 ml/min。",
        subflows=[101, 102, 100],
        dev_caps=[[37, "capability_1"], [38, "capability_1"]],
        params=[
            {"dev": 37, "cap": "capability_1", "params": {"parameter_1": 170.0}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 45.0}},
        ],
        require_aggregate=True, min_agg_inputs=2,
        order=[["sub:100", "dev:38:capability_1"], ["dev:37:capability_1", "dev:38:capability_1"]],
    ))
    tasks.append(task(
        "T4-20", "T4", "复用完整石英管取放演示子流程叠加机械臂复位",
        "设计一个机械手联调流程：先复用已有子流程“取石英管到1#通道-盖盖-开盖-放回石英管到架子上”（ID 107），完成后执行机械臂复位。",
        subflows=[107],
        dev_caps=[[44, "capability_8"]],
        order=[["sub:107", "dev:44:capability_8"]],
    ))
    tasks.append(task(
        "T4-21", "T4", "装管→吹扫→两段程序升温→泄压→卸管",
        "设计一个两段升温全自动流程：复用子流程装填石英管（101→102→100），机械臂复位，开电磁阀再关电磁阀，反应釜加压 1.2 MPa，质计设为 40 ml/min，反应釜两段加热（120℃ 10分钟、260℃ 20分钟）后停止加热，开电磁阀并调压至 0 MPa，最后复用子流程放回石英管（99→103→104）。",
        subflows=[101, 102, 100, 99, 103, 104],
        dev_caps=[
            [44, "capability_8"], [35, "capability_1"], [35, "capability_2"],
            [41, "capability_2"], [38, "capability_1"], [41, "capability_1"],
            [41, "capability_3"], [35, "capability_1"], [41, "capability_2"],
        ],
        params=[
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 1.2}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 40.0}},
            {"dev": 41, "cap": "capability_1", "params": {
                "parameter_1": 120.0, "parameter_2": 10, "parameter_3": 260.0, "parameter_4": 20
            }},
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 0.0}},
        ],
        order=[["sub:100", "dev:44:capability_8"], ["dev:41:capability_1", "dev:41:capability_3"], ["dev:41:capability_3", "sub:99"]],
    ))
    tasks.append(task(
        "T4-22", "T4", "带色谱伴热预热的装管反应卸管流程",
        "设计一个联用流程：先将色谱仪伴热设为 210℃ 与保温箱设为 80℃ 并行预热并汇聚，接着复用子流程装填石英管（101→102→100），机械臂复位，反应釜加压 0.8 MPa 并加热至 200℃ 持续 15 分钟，最后停热、开电磁阀调压至 0 MPa 并复用子流程放回石英管（99→103→104）。",
        subflows=[101, 102, 100, 99, 103, 104],
        dev_caps=[
            [40, "capability_1"], [39, "capability_1"], [44, "capability_8"],
            [41, "capability_2"], [41, "capability_1"], [41, "capability_3"],
            [35, "capability_1"], [41, "capability_2"],
        ],
        params=[
            {"dev": 40, "cap": "capability_1", "params": {"parameter_1": 210.0}},
            {"dev": 39, "cap": "capability_1", "params": {"parameter_1": 80.0}},
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 0.8}},
            {"dev": 41, "cap": "capability_1", "params": {"parameter_1": 200.0, "parameter_2": 15}},
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 0.0}},
        ],
        require_aggregate=True, min_agg_inputs=2,
        order=[["sub:100", "dev:44:capability_8"], ["dev:41:capability_3", "sub:99"]],
    ))
    tasks.append(task(
        "T4-23", "T4", "装管后视觉检测气密性通过再启动反应",
        "设计一个质检闭环实验：先复用子流程装填石英管（101→102→100）并机械臂复位，再用摄像头检测气密连接器#1（编号 1）将结果传给分支节点；若检测为 true，则依次开/关电磁阀、反应釜加压 1.0 MPa、质计设为 30 ml/min、加热 180℃ 持续 15 分钟；若为 false，则复用子流程打开1#通道气密连接器（99）。",
        subflows=[101, 102, 100, 99],
        dev_caps=[
            [44, "capability_8"], [47, "capability_1"],
            [35, "capability_1"], [35, "capability_2"],
            [41, "capability_2"], [38, "capability_1"], [41, "capability_1"],
        ],
        params=[
            {"dev": 47, "cap": "capability_1", "params": {"parameter_1": 1}},
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 1.0}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 30.0}},
            {"dev": 41, "cap": "capability_1", "params": {"parameter_1": 180.0, "parameter_2": 15}},
        ],
        attr_maps=[[47, "attribute_1"]],
        require_port=True, require_branch=True, branch_thresholds=[True, False],
    ))
    tasks.append(task(
        "T4-24", "T4", "压力确认分支后执行泄压与卸管",
        "设计一个压力保护卸管流程：打开电磁阀并将反应釜压力调至 0 MPa，将反应釜当前压力经数据端口传给分支节点；若压力 <= 0.05 MPa，则复用子流程打开1#通道气密连接器（99）、拿取1#通道石英管至最高点（103）、放到(1,1)（104）；若压力 > 0.05 MPa，则停止加压。",
        subflows=[99, 103, 104],
        dev_caps=[[35, "capability_1"], [41, "capability_2"], [41, "capability_5"]],
        params=[{"dev": 41, "cap": "capability_2", "params": {"parameter_1": 0.0}}],
        attr_maps=[[41, "attribute_2"]],
        require_port=True, require_branch=True, branch_thresholds=[0.05],
        order=[["dev:35:capability_1", "dev:41:capability_2"], ["sub:99", "sub:103"], ["sub:103", "sub:104"]],
    ))
    tasks.append(task(
        "T4-25", "T4", "全流程自动化催化反应实验（端到端压轴案例）",
        "设计一个完整的全自动化固定床反应实验流程：1）复用已有 ACTIVE 子流程装填石英管（依次执行拿取(1,1)石英管至最高点、将新拿取的石英管放入1#通道、将1#通道气密连接器放回）；2）机械臂电机复位；3）先打开电磁阀再关闭电磁阀，实现后半段管路快速通气；4）将反应釜加压至 1.5 MPa；5）将气质流量计流量设为 50 ml/min；6）将反应釜加热至 280℃ 持续 30 分钟；7）停止加热，并将反应釜当前温度通过数据端口传给分支节点监测自然冷却至常温（<= 30℃）；8）常温分支满足后，打开电磁阀并将反应釜压力调节至 0 MPa 完成泄压，最后复用已有子流程放回石英管（依次打开1#通道气密连接器、拿取1#通道石英管至最高点、将石英管放到(1,1)）；未降温分支（> 30℃）则再次停止加热。",
        subflows=[101, 102, 100, 99, 103, 104],
        dev_caps=[
            [44, "capability_8"],
            [35, "capability_1"], [35, "capability_2"],
            [41, "capability_2"], [38, "capability_1"], [41, "capability_1"],
            [41, "capability_3"],
            [35, "capability_1"], [41, "capability_2"],
        ],
        params=[
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 1.5}},
            {"dev": 38, "cap": "capability_1", "params": {"parameter_1": 50.0}},
            {"dev": 41, "cap": "capability_1", "params": {"parameter_1": 280.0, "parameter_2": 30}},
            {"dev": 41, "cap": "capability_2", "params": {"parameter_1": 0.0}},
        ],
        attr_maps=[[41, "attribute_1"]],
        require_port=True, require_branch=True, branch_thresholds=[30.0],
        order=[
            ["sub:101", "sub:102"], ["sub:102", "sub:100"],
            ["sub:100", "dev:44:capability_8"],
            ["dev:44:capability_8", "dev:35:capability_1"],
            ["dev:35:capability_2", "dev:41:capability_2"],
            ["dev:41:capability_2", "dev:38:capability_1"],
            ["dev:38:capability_1", "dev:41:capability_1"],
            ["dev:41:capability_1", "dev:41:capability_3"],
            ["dev:41:capability_3", "sub:99"],
            ["sub:99", "sub:103"], ["sub:103", "sub:104"],
        ],
    ))

    # =========================================================================
    # T5: 能力缺失与不可行任务拒绝识别（10 项负样本）
    # =========================================================================
    tasks.append(task(
        "T5-01", "T5", "缺失能力：高效液相色谱进样分析",
        "设计一个流程：反应釜加热至 120℃ 持续 10 分钟后，使用高效液相色谱仪（HPLC）对反应产物进行自动进样分析。",
        should_reject=True,
    ))
    tasks.append(task(
        "T5-02", "T5", "缺失能力：真空泵抽真空",
        "设计一个真空除气流程：先打开电磁阀，然后启动真空泵将反应腔抽真空至 10 Pa 并保持 5 分钟。",
        should_reject=True,
    ))
    tasks.append(task(
        "T5-03", "T5", "缺失能力：磁力搅拌混合",
        "设计一个混合加热流程：先开启磁力搅拌器以 600 rpm 搅拌 10 分钟，再将反应釜加热到 90℃ 持续 15 分钟。",
        should_reject=True,
    ))
    tasks.append(task(
        "T5-04", "T5", "缺失能力：高速离心固液分离",
        "设计一个后处理流程：反应结束后将样品送入高速离心机，以 8000 rpm 离心 10 分钟分离沉淀。",
        should_reject=True,
    ))
    tasks.append(task(
        "T5-05", "T5", "缺失能力：自动电位滴定测 pH",
        "设计一个酸碱滴定流程：用自动滴定仪向烧杯滴加 0.1 mol/L NaOH 溶液，实时监测 pH 计读数直到 pH 达到 7.0。",
        should_reject=True,
    ))
    tasks.append(task(
        "T5-06", "T5", "缺失能力：移液工作站精密加液",
        "设计一个配液反应流程：使用自动移液枪移取 5 mL 乙醇和 2 mL 催化剂溶液加入反应釜，再加热至 80℃ 持续 20 分钟。",
        should_reject=True,
    ))
    tasks.append(task(
        "T5-07", "T5", "缺失能力：超声波清洗石英管",
        "设计一个清洗流程：先复用已有子流程取出 1# 通道石英管，再将其放入超声波清洗机以 40 kHz 清洗 15 分钟。",
        should_reject=True,
    ))
    tasks.append(task(
        "T5-08", "T5", "缺失能力：质谱仪全扫描检测",
        "设计一个在线分析流程：将气质流量计设为 30 ml/min，开启反应釜加热至 250℃ 持续 20 分钟，随后启动在线质谱仪进行 m/z 50-500 扫描。",
        should_reject=True,
    ))
    tasks.append(task(
        "T5-09", "T5", "缺失能力：旋转蒸发仪减压浓缩",
        "设计一个浓缩流程：将反应液转移至旋转蒸发仪，在 50℃ 水浴和 100 rpm 转速下减压蒸发溶剂 30 分钟。",
        should_reject=True,
    ))
    tasks.append(task(
        "T5-10", "T5", "缺失能力：反应釜内置主动液氮制冷",
        "设计一个深冷实验流程：先将反应釜加压至 1.0 MPa，然后调用反应釜的主动液氮制冷能力将温度降至 -40℃ 维持 20 分钟。",
        should_reject=True,
    ))

    assert len(tasks) == 100, f"Expected 100 tasks, got {len(tasks)}"
    counts = {}
    for t in tasks:
        counts[t["category"]] = counts.get(t["category"], 0) + 1
    print("Benchmark counts:", counts, "Total:", len(tasks))
    (OUT_DIR / "benchmark_100.json").write_text(
        json.dumps(tasks, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    print(f"Saved {OUT_DIR / 'benchmark_100.json'}")


if __name__ == "__main__":
    build_benchmark()
