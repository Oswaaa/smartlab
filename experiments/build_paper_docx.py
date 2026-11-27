"""
根据真实实验统计结果（summary_stats.json）、100 项实验需求（benchmark_100.json）与
4 张 300 DPI 配图（fig4 ~ fig7），生成排版规范的 Word 文档：
1. 第四节与第五节_完整定稿.docx（含完整第四节、表 1、端到端代码片段、算法 1、完整第五节、表 2-5、图 4-7）
2. 附录_100项实验需求清单.docx（完整 100 项分层实验需求与验收清单对照表）
"""
import json
import shutil
from pathlib import Path

from docx import Document
from docx.enum.table import WD_ALIGN_VERTICAL, WD_TABLE_ALIGNMENT
from docx.enum.text import WD_ALIGN_PARAGRAPH
from docx.oxml import OxmlElement, parse_xml
from docx.oxml.ns import nsdecls, qn
from docx.shared import Cm, Pt, RGBColor

EXP_DIR = Path(__file__).resolve().parent
STATS_PATH = EXP_DIR / "results" / "summary_runs_v2.json"
BENCHMARK_PATH = EXP_DIR / "benchmark_100.json"
FIG_DIR = Path(r"d:\360MoveData\Users\22960\Desktop\论文修改\顶刊风格配图")
V2_DATA_DIR = Path(r"d:\360MoveData\Users\22960\Desktop\论文修改\实验数据\五模型2000次_v2定稿")
OUT_MAIN = EXP_DIR / "第四节与第五节_完整定稿.docx"
OUT_APPX = EXP_DIR / "附录_100项实验需求清单.docx"
PAPER_WORKSPACE = Path(r"d:\360MoveData\Users\22960\Desktop\论文修改")


def setup_document() -> Document:
    doc = Document()
    for section in doc.sections:
        section.top_margin = Cm(2.54)
        section.bottom_margin = Cm(2.54)
        section.left_margin = Cm(2.8)
        section.right_margin = Cm(2.8)

    normal = doc.styles["Normal"]
    normal.font.name = "Times New Roman"
    normal._element.rPr.rFonts.set(qn("w:eastAsia"), "宋体")
    normal.font.size = Pt(10.5)
    normal.paragraph_format.line_spacing = 1.25
    normal.paragraph_format.space_after = Pt(4)
    return doc


def add_heading_cn(doc: Document, text: str, level: int = 1):
    p = doc.add_paragraph()
    p.paragraph_format.keep_with_next = True
    if level == 1:
        p.paragraph_format.space_before = Pt(14)
        p.paragraph_format.space_after = Pt(6)
        size = Pt(14)
    elif level == 2:
        p.paragraph_format.space_before = Pt(10)
        p.paragraph_format.space_after = Pt(4)
        size = Pt(12)
    else:
        p.paragraph_format.space_before = Pt(6)
        p.paragraph_format.space_after = Pt(3)
        size = Pt(10.5)
    run = p.add_run(text)
    run.bold = True
    run.font.name = "Times New Roman"
    run._element.rPr.rFonts.set(qn("w:eastAsia"), "黑体")
    run.font.size = size
    run.font.color.rgb = RGBColor(0x1B, 0x26, 0x31)
    return p


def add_body(doc: Document, text: str, indent: bool = True, bold_prefix: str = ""):
    p = doc.add_paragraph()
    if indent:
        p.paragraph_format.first_line_indent = Cm(0.74)
    p.paragraph_format.line_spacing = 1.25
    p.paragraph_format.space_after = Pt(4)
    if bold_prefix:
        r0 = p.add_run(bold_prefix)
        r0.bold = True
        r0.font.name = "Times New Roman"
        r0._element.rPr.rFonts.set(qn("w:eastAsia"), "宋体")
        r0.font.size = Pt(10.5)
    r = p.add_run(text)
    r.font.name = "Times New Roman"
    r._element.rPr.rFonts.set(qn("w:eastAsia"), "宋体")
    r.font.size = Pt(10.5)
    return p


def add_caption(doc: Document, text: str, above: bool = True):
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.space_before = Pt(8 if above else 3)
    p.paragraph_format.space_after = Pt(3 if above else 8)
    p.paragraph_format.keep_with_next = above
    r = p.add_run(text)
    r.bold = True
    r.font.name = "Times New Roman"
    r._element.rPr.rFonts.set(qn("w:eastAsia"), "黑体")
    r.font.size = Pt(9.5)
    return p


def set_cell_shading(cell, fill_hex: str):
    shading = parse_xml(f'<w:shd {nsdecls("w")} w:fill="{fill_hex}"/>')
    cell._tc.get_or_add_tcPr().append(shading)


def set_table_three_line(table):
    tblPr = table._tbl.tblPr
    borders = parse_xml(
        f'<w:tblBorders {nsdecls("w")}>'
        '<w:top w:val="single" w:sz="12" w:space="0" w:color="000000"/>'
        '<w:bottom w:val="single" w:sz="12" w:space="0" w:color="000000"/>'
        '<w:insideH w:val="single" w:sz="4" w:space="0" w:color="D0D3D4"/>'
        '<w:left w:val="none"/><w:right w:val="none"/><w:insideV w:val="none"/>'
        '</w:tblBorders>'
    )
    tblPr.append(borders)


def add_three_line_table(doc: Document, headers, rows, col_widths=None, font_size=8.5, align_center_cols=None):
    table = doc.add_table(rows=1 + len(rows), cols=len(headers))
    table.alignment = WD_TABLE_ALIGNMENT.CENTER
    set_table_three_line(table)
    align_center_cols = set(align_center_cols or [])

    # Header
    hdr_cells = table.rows[0].cells
    for j, h in enumerate(headers):
        cell = hdr_cells[j]
        set_cell_shading(cell, "EEF2F6")
        cell.vertical_alignment = WD_ALIGN_VERTICAL.CENTER
        p = cell.paragraphs[0]
        p.alignment = WD_ALIGN_PARAGRAPH.CENTER
        p.paragraph_format.space_before = Pt(3)
        p.paragraph_format.space_after = Pt(3)
        p.paragraph_format.line_spacing = 1.1
        r = p.add_run(str(h))
        r.bold = True
        r.font.name = "Times New Roman"
        r._element.rPr.rFonts.set(qn("w:eastAsia"), "黑体")
        r.font.size = Pt(font_size)
        # Bottom border of header row
        tcPr = cell._tc.get_or_add_tcPr()
        tcPr.append(parse_xml(
            f'<w:tcBorders {nsdecls("w")}><w:bottom w:val="single" w:sz="8" w:space="0" w:color="000000"/></w:tcBorders>'
        ))

    for i, row in enumerate(rows):
        cells = table.rows[i + 1].cells
        for j, val in enumerate(row):
            cell = cells[j]
            cell.vertical_alignment = WD_ALIGN_VERTICAL.CENTER
            p = cell.paragraphs[0]
            p.alignment = WD_ALIGN_PARAGRAPH.CENTER if j in align_center_cols else WD_ALIGN_PARAGRAPH.LEFT
            p.paragraph_format.space_before = Pt(2)
            p.paragraph_format.space_after = Pt(2)
            p.paragraph_format.line_spacing = 1.12
            r = p.add_run(str(val))
            r.font.name = "Times New Roman"
            r._element.rPr.rFonts.set(qn("w:eastAsia"), "宋体")
            r.font.size = Pt(font_size)

    if col_widths:
        for row in table.rows:
            for j, w in enumerate(col_widths):
                row.cells[j].width = Cm(w)

    doc.add_paragraph().paragraph_format.space_after = Pt(2)
    return table


def add_code_box(doc: Document, title: str, code_text: str):
    tbl = doc.add_table(rows=2, cols=1)
    tbl.alignment = WD_TABLE_ALIGNMENT.CENTER
    tblPr = tbl._tbl.tblPr
    tblPr.append(parse_xml(
        f'<w:tblBorders {nsdecls("w")}>'
        '<w:top w:val="single" w:sz="6" w:space="0" w:color="ABB2B9"/>'
        '<w:bottom w:val="single" w:sz="6" w:space="0" w:color="ABB2B9"/>'
        '<w:left w:val="single" w:sz="6" w:space="0" w:color="ABB2B9"/>'
        '<w:right w:val="single" w:sz="6" w:space="0" w:color="ABB2B9"/>'
        '<w:insideH w:val="single" w:sz="4" w:space="0" w:color="D5D8DC"/>'
        '</w:tblBorders>'
    ))
    c0 = tbl.rows[0].cells[0]
    set_cell_shading(c0, "EBF5FB")
    p0 = c0.paragraphs[0]
    p0.paragraph_format.space_before = Pt(2)
    p0.paragraph_format.space_after = Pt(2)
    r0 = p0.add_run(title)
    r0.bold = True
    r0.font.name = "Times New Roman"
    r0._element.rPr.rFonts.set(qn("w:eastAsia"), "黑体")
    r0.font.size = Pt(8.5)

    c1 = tbl.rows[1].cells[0]
    set_cell_shading(c1, "F8F9F9")
    p1 = c1.paragraphs[0]
    p1.paragraph_format.space_before = Pt(3)
    p1.paragraph_format.space_after = Pt(3)
    p1.paragraph_format.line_spacing = 1.05
    r1 = p1.add_run(code_text)
    r1.font.name = "Consolas"
    r1._element.rPr.rFonts.set(qn("w:eastAsia"), "宋体")
    r1.font.size = Pt(7.8)
    for row in tbl.rows:
        row.cells[0].width = Cm(15.2)
    doc.add_paragraph().paragraph_format.space_after = Pt(2)


def add_algorithm_box(doc: Document, title: str, meta_lines, steps):
    tbl = doc.add_table(rows=3, cols=1)
    tbl.alignment = WD_TABLE_ALIGNMENT.CENTER
    tblPr = tbl._tbl.tblPr
    tblPr.append(parse_xml(
        f'<w:tblBorders {nsdecls("w")}>'
        '<w:top w:val="single" w:sz="12" w:space="0" w:color="000000"/>'
        '<w:bottom w:val="single" w:sz="12" w:space="0" w:color="000000"/>'
        '<w:insideH w:val="single" w:sz="6" w:space="0" w:color="000000"/>'
        '<w:left w:val="none"/><w:right w:val="none"/>'
        '</w:tblBorders>'
    ))
    c0 = tbl.rows[0].cells[0]
    p0 = c0.paragraphs[0]
    p0.paragraph_format.space_before = Pt(3)
    p0.paragraph_format.space_after = Pt(3)
    r0 = p0.add_run(title)
    r0.bold = True
    r0.font.name = "Times New Roman"
    r0._element.rPr.rFonts.set(qn("w:eastAsia"), "黑体")
    r0.font.size = Pt(9.5)

    c1 = tbl.rows[1].cells[0]
    for idx, line in enumerate(meta_lines):
        p = c1.paragraphs[0] if idx == 0 else c1.add_paragraph()
        p.paragraph_format.space_before = Pt(1)
        p.paragraph_format.space_after = Pt(1)
        p.paragraph_format.line_spacing = 1.15
        r = p.add_run(line)
        r.font.name = "Times New Roman"
        r._element.rPr.rFonts.set(qn("w:eastAsia"), "宋体")
        r.font.size = Pt(9.0)

    c2 = tbl.rows[2].cells[0]
    for idx, st in enumerate(steps):
        p = c2.paragraphs[0] if idx == 0 else c2.add_paragraph()
        p.paragraph_format.space_before = Pt(1)
        p.paragraph_format.space_after = Pt(1)
        p.paragraph_format.line_spacing = 1.15
        p.paragraph_format.left_indent = Cm(0.4)
        r = p.add_run(f"{idx + 1}. {st}")
        r.font.name = "Times New Roman"
        r._element.rPr.rFonts.set(qn("w:eastAsia"), "宋体")
        r.font.size = Pt(9.0)

    for row in tbl.rows:
        row.cells[0].width = Cm(15.2)
    doc.add_paragraph().paragraph_format.space_after = Pt(4)


def add_figure(doc: Document, img_path: Path, caption: str, width_cm: float = 14.8):
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.space_before = Pt(6)
    p.paragraph_format.space_after = Pt(2)
    p.paragraph_format.keep_with_next = True
    run = p.add_run()
    run.add_picture(str(img_path), width=Cm(width_cm))
    add_caption(doc, caption, above=False)


def build_main_doc(stats: dict):
    doc = setup_document()

    MODELS = ["deepseek-flash", "deepseek-v4-pro", "qwen3.8-flash", "hy4-flash", "glm-5.2"]
    MODEL_NAMES = {
        "deepseek-flash": "DeepSeek-Flash",
        "deepseek-v4-pro": "DeepSeek-V4-Pro",
        "qwen3.8-flash": "Qwen3.8-Flash",
        "hy4-flash": "HY4-Flash",
        "glm-5.2": "GLM-5.2",
    }
    MODEL_SHORT = {
        "deepseek-flash": "DS-Flash",
        "deepseek-v4-pro": "DS-V4-Pro",
        "qwen3.8-flash": "Qwen3.8-F",
        "hy4-flash": "HY4-Flash",
        "glm-5.2": "GLM-5.2",
    }
    bm = stats["byModelCondition"]
    bc = stats["byCategory"]
    ar = stats["agentRepair"]
    fl = bm["deepseek-flash"]
    pr = bm["deepseek-v4-pro"]
    qw = bm["qwen3.8-flash"]
    hy = bm["hy4-flash"]
    gl5 = bm["glm-5.2"]
    t425_fl = stats["caseT425"]["deepseek-flash"]["S-A"]

    tot_first_fail = sum(ar[m]["firstFailCount"] for m in MODELS)
    tot_repaired = sum(ar[m]["repairedPassCount"] for m in MODELS)
    tot_first_mc = sum(ar[m]["firstModelCheckErrors"] for m in MODELS)
    tot_final_mc = sum(ar[m]["finalModelCheckErrors"] for m in MODELS)
    avg_sa_exec = sum(bm[m]["S-A"]["modelExecutableRate"] for m in MODELS) / len(MODELS)
    avg_sa_pass = sum(bm[m]["S-A"]["taskPassRate"] for m in MODELS) / len(MODELS)

    # =========================================================================
    # 第四节：基于模型的工作流构建智能体
    # =========================================================================
    add_heading_cn(doc, "4 基于模型的工作流构建智能体", level=1)
    add_body(
        doc,
        "第 3 节明确了实验室资源层 R、动态工作流层 F 与约束层 C 的模型定义及其关联规则。在此基础上，本文设计并实现了基于模型的工作流构建智能体，将自然语言实验需求自动转化为结构完整、引用准确且可执行的候选工作流。本文框架在运行时涵盖资源、工作流与运行约束三层，而工作流构建智能体聚焦于构建期依据静态资源层 R 与既有活跃工作流目录构建并校验动态工作流层 F；任务级运行约束与物理设备实例绑定则在草稿经人工审查后的任务配置阶段完成。"
    )

    add_heading_cn(doc, "4.1 智能体架构与总体流程", level=2)
    add_body(
        doc,
        "智能体通过标准化工具服务访问建模框架，完成从需求理解、资源检索、流程构造到诊断修正和草稿提交的闭环。基础大语言模型负责理解自然语言实验需求、规划工具调用序列并构造或修改候选工作流；建模框架负责执行工具调用，将结构化的设备模型、已有工作流概览以及两阶段校验诊断返回给模型；系统提示与建模规范明确定义工作流对象的字段语义、拓扑约束与触发器构造约定，引导模型严格依托框架中的注册对象组织流程。"
    )
    add_body(
        doc,
        "工作流构建以自然语言实验需求 q 为输入。智能体首先调用目录查询工具（list_device_catalog 与 list_workflow_catalog）筛选候选设备模型与处于 ACTIVE 状态的可复用既有工作流，随后调用支持单次批量检索的模型详情工具（get_device_model 与 get_workflow_model，支持传入 deviceModelIds / flowModelIds 列表一次获取多个资源）读取选定设备的详细能力定义 Cap_D、参数模式、可观测属性 Attr_D、状态分区及状态机接口 Ifc_D，或确认既有子流程覆盖的操作范围。建模规范同时对能力缺口设定显式禁令：严禁为凑出可执行流程而省略、跳过或替换需求中的任意物理操作；只要存在任一必要实验步骤无对应注册设备能力，智能体必须立即中止流程构建并明确列出缺失设备能力，禁止调用校验或草稿提交工具生成残缺流程。"
    )
    add_body(
        doc,
        "在确定可用资源后，智能体按照工作流层 F 的构造规范编写候选草稿，并调用校验工具 validate_workflow。准备服务（规范化器 WorkflowDefinitionCanonicalizer）首先为候选文档补全系统默认生命周期（初始状态 s_{n,0}=PENDING）、缺省空数据端口数组（ports: []）、标准控制接口和固定动作集 Act_n={EMIT, UPDATE}，随后编译器与资源引用检查器依据统一模型定义对草稿执行静态一致性校验，同时在服务端会话中缓存当前工作流草稿。若诊断结果存在阻塞问题（blocking=true），诊断服务不仅返回违规路径、错误原因及设备合法接口清单，还像编译器一样随附触发该告警的当前草稿片段原文（offendingFragment）；智能体据此优先调用局部增量修改工具 patch_workflow（按节点名 upsertNodes/removeNodeNames 或按语义连接增删控制/数据连接），仅输出差异补丁即可自动合并、返回客观增删命中回执（patchReceipt）并触发重新校验，无需重复传输整份工作流 JSON。静检无阻塞后，智能体调用无参的 simulate_workflow({}) 直接对会话缓存草稿执行触发器路径遍历与设备状态机交互校验；若未走通则继续通过 patch_workflow 修正。两阶段校验均通过后，智能体对照原始需求 q 复核操作完整性、参数值、步骤顺序及条件阈值，确认无误后调用无参的 save_draft({}) 生成待审查工作流草稿。此外，智能体循环在后台自动折叠已被新版本覆盖的历史旧草稿参数，并保持系统提示、工具定义与前置资源查询前缀稳定以充分利用大模型 API 前缀缓存（Prefix Caching），从而兼顾高可执行率与低构建开销。"
    )
    add_body(
        doc,
        "图 2 展示智能体的总体构建与反馈修正流程（注：图 2 沿用原稿结构图）。资源查询、工作流构造与两阶段校验共享同一套模型定义，使智能体的每一次修正均具备明确的对象参照标准。"
    )

    add_heading_cn(doc, "4.2 基于设备能力的工作流构建与模型片段示例", level=2)
    add_body(
        doc,
        "工作流构建首先从自然语言实验需求中识别物理操作步骤、参数要求、执行先后顺序、跨步骤数据依赖和分支判断条件。在实际智能化学实验室中，自然语言描述中的操作习惯用语（如“反应釜加热”“读取当前温度”“打开电磁阀”）通常与设备底层模型注册的规范化内部标识（如 deviceModelId=41、capability_1、parameter_1、attribute_1）并非字面等价。因此，智能体必须依据目录检索与详情查询结果完成从口语操作到具体能力映射 Map_n=<D, op> 或子流程映射 Map_n=F_sub 的准确绑定。"
    )
    add_body(
        doc,
        "节点组织遵循“控制流与数据流分离”及“物理动作一一对应”两项核心约束。对于每次真实设备动作，智能体创建一个 DEV_NODE，绑定 deviceModelId 与 capability（含 capabilityName 及按能力参数定义填充的 capabilityParameters）；对于分支、汇聚等控制逻辑，采用 FUNC_NODE（START、END、BRANCH、AGGREGATE）表达；对于已验证的复合子步骤（如石英管自动装卸与气密连接器开合），直接通过 SUBFLOW_NODE 引用 ACTIVE 状态的子流程 flowModelId。严禁为读取传感器数值人为编造无物理意义的占位设备节点；当后续 BRANCH 节点需依据设备属性判断路径时，直接在前置真实 DEV_NODE 上声明内部变量并配置 attributesMapping（或 stateMapping），经 OUT 数据端口与 portConnections 传入下游节点的 IN 数据端口。"
    )
    add_body(
        doc,
        "控制连接 E_I 与数据连接 E_P 分别建立。控制连接包括表达任务激活顺序的 NODE_TO_NODE 连接，以及每个 DEV_NODE 必须成对配置的跨层连接：NODE_TO_DEVICE（节点 STATE+OUT 接口 Interface_state_out 指向设备状态机 IN+WORKFLOW 接口 Interface_workflow_in）与 DEVICE_TO_NODE（设备状态机 OUT+STATE 接口 Interface_state_out 指向节点 STATE+IN 接口 Interface_state_in）。数据连接 portConnections 仅用于传递节点内部变量值，要求源端为 OUT 端口、目标端为 IN 端口且两端绑定变量的 dataType 一致。"
    )
    add_body(
        doc,
        "为直观展示资源模型、工作流草稿及模型诊断三者之间的精确对应关系，代码片段 1 给出 SmartLab 2.0 平台中“反应釜停止加热后观测当前温度并判断自然冷却至常温（≤30℃）”这一典型环节的端到端结构化模型与诊断示例（直接取自平台真实反应釜模型 deviceModelId=41）。其中，候选初稿 (b) 的所有 JSON 字段与数据类型均完全符合工作流 Draft-07 Schema 语法，但 portConnections[0].target.portName 错写为未声明的 temp_in（实际声明端口为 port_temp_in）。此类错误无法被纯格式检查发现，却会被基于统一模型的静态校验服务精准拦截并输出片段 (c) 所示的定向诊断，智能体据此将目标端口修正为 port_temp_in 后即通过复查。"
    )

    code_snippet = """// (a) 资源层查询片段：get_device_model(41) 返回的反应釜模型定义（对应 Cap_D 与 SM_D）
{
  "metadata": { "deviceModelId": 41, "deviceModelName": "反应釜模型" },
  "attributes": [
    { "attributeName": "attribute_1", "displayName": "当前温度", "dataType": "DOUBLE", "unit": "℃" },
    { "attributeName": "attribute_2", "displayName": "当前压力", "dataType": "DOUBLE", "unit": "MPa" }
  ],
  "capabilities": [
    { "capabilityName": "capability_1", "displayName": "加热",
      "parameters": [
        { "name": "parameter_1", "displayName": "目标温度1", "dataType": "DOUBLE",  "required": true, "unit": "℃" },
        { "name": "parameter_2", "displayName": "加热时间1", "dataType": "INTEGER", "required": true, "unit": "min" }
      ] },
    { "capabilityName": "capability_3", "displayName": "停止加热", "parameters": [] }
  ],
  "interfaces": [
    { "name": "Interface_workflow_in", "direction": "IN",  "interfaceType": "WORKFLOW" },
    { "name": "Interface_state_out",   "direction": "OUT", "interfaceType": "STATE" }
  ]
}

// (b) 工作流候选初稿片段（通过 Draft-07 Schema 格式检查，但违反跨节点端口一致性规则 R7）
{
  "nodes": [
    { "name": "反应釜停止加热", "nodeType": "DEV_NODE", "deviceModelId": 41,
      "capability": { "capabilityName": "capability_3", "capabilityParameters": {} },
      "internalVariables": [
        { "name": "reactor_temp", "dataType": "DOUBLE", "attributesMapping": "attribute_1" }
      ],
      "ports": [ { "name": "port_temp_out", "direction": "OUT", "internalVariableName": "reactor_temp" } ] },
    { "name": "常温判断分支", "nodeType": "FUNC_NODE", "functionType": "BRANCH",
      "internalVariables": [ { "name": "cur_temp", "dataType": "DOUBLE" } ],
      "ports": [ { "name": "port_temp_in", "direction": "IN", "internalVariableName": "cur_temp" } ],
      "interfaces": [
        { "name": "Interface_workflow_out_1", "direction": "OUT", "interfaceType": "WORKFLOW",
          "allowedSignals": ["ACTIVE"],
          "bindingTriggers": [{
            "condition": { "logic": "AND", "conditions": [
              { "object": "nodeLifecycleState", "operator": "=",  "threshold": "RUNNING" },
              { "object": "cur_temp",           "operator": "<=", "threshold": 30.0 } ] },
            "actions": [
              { "actionName": "UPDATE", "payload": { "updateType": "NODE_LIFECYCLE", "targetName": "SUCCEEDED" } },
              { "actionName": "EMIT",   "payload": { "targetInterfaceName": "Interface_workflow_out_1", "signalName": "ACTIVE" } }
            ]
          }] } ] }
  ],
  "interfaceConnections": [
    { "connectionType": "NODE_TO_DEVICE",
      "source": { "nodeName": "反应釜停止加热", "interfaceName": "Interface_state_out" },
      "target": { "deviceModelId": 41, "interfaceName": "Interface_workflow_in" } },
    { "connectionType": "DEVICE_TO_NODE",
      "source": { "deviceModelId": 41, "interfaceName": "Interface_state_out" },
      "target": { "nodeName": "反应釜停止加热", "interfaceName": "Interface_state_in" } },
    { "connectionType": "NODE_TO_NODE",
      "source": { "nodeName": "反应釜停止加热", "interfaceName": "Interface_workflow_out" },
      "target": { "nodeName": "常温判断分支",   "interfaceName": "Interface_workflow_in" } }
  ],
  "portConnections": [
    { "source": { "nodeName": "反应釜停止加热", "portName": "port_temp_out" },
      "target": { "nodeName": "常温判断分支",   "portName": "temp_in" } } // <- 未声明端口(应为 port_temp_in)
  ]
}

// (c) 检查服务诊断返回片段：validate_workflow 触发规则 R7 并回显出错原文，指导智能体定向修正
{
  "executable": false, "blocking": true,
  "issues": [{
    "blocking": true, "code": "WORKFLOW_DEFINITION_INVALID",
    "path": "portConnections[0].target.portName",
    "message": "portConnections[0].target: 节点常温判断分支不存在IN端口: temp_in",
    "suggestion": "请修正为节点已声明的IN方向数据端口，并保持两端内部变量dataType一致",
    "offendingFragment": {
      "portConnectionsIndex": 0,
      "currentEdge": { "source": { "nodeName": "反应釜停止加热", "portName": "port_temp_out" },
                       "target": { "nodeName": "常温判断分支",   "portName": "temp_in" } }
    }
  }]
}"""
    add_code_box(doc, "代码片段 1  端到端设备资源查询、工作流候选初稿（含端口引用违规）与检查诊断示例", code_snippet)

    add_heading_cn(doc, "4.3 基于检查反馈的迭代修正", level=2)
    add_body(
        doc,
        "候选工作流提交后，框架依据第 3 节定义的静态资源层 R 与动态工作流层 F 关联规则执行两阶段模型一致性校验。表 1 汇总了完整的两阶段 9 类校验规则（R1–R9），覆盖阶段一的静态结构、拓扑、跨层资源引用、参数模式、属性/状态映射与接口/端口连接检查（validate_workflow），以及阶段二的内存触发器路径遍历与设备状态机交互检查（simulate_workflow）。"
    )

    add_caption(doc, "表 1  工作流两阶段模型一致性校验规则", above=True)
    t1_headers = ["校验阶段", "维度", "规则编号与名称", "形式化校验条件与模型依据", "典型诊断定位信息"]
    t1_rows = [
        ["阶段一：静态模型校验 (validate_workflow)", "结构骨架", "R1 节点骨架与动作合法性",
         "节点名在 V_F 内唯一，nodeType∈{DEV_NODE, FUNC_NODE, SUBFLOW_NODE}；系统补全的默认生命周期（s_{n,0}=PENDING、St_n、Trans_n）、默认接口及 Act_n={EMIT,UPDATE} 未篡改；触发器条件与动作变量均在 Var_n 或内置标识中声明且类型匹配",
         "节点/字段路径、未声明变量名、非法生命周期状态或信号枚举"],
        ["阶段一：静态模型校验", "拓扑控制", "R2 拓扑连通与汇聚/循环合规性",
         "V_F 含唯一 START（无 NODE_TO_NODE 入边）与唯一 END（无出边），其余节点入/出边均非空；无未声明有界 loop 的环路（循环体须支持 SUCCEEDED→RUNNING 重入）；AGGREGATE 门槛不超过实际控制入边数且额外入口含计数触发器",
         "拓扑断链、非法控制环路、缺失起止节点或汇聚阈值越界位置"],
        ["阶段一：静态模型校验", "跨层引用", "R3 能力与子流程引用存在性",
         "对 DEV_NODE（Map_n=<D,op>），须满足 D∈V_D ∧ op∈Ops_D；对 SUBFLOW_NODE（Map_n=F_sub），引用的 subFlowModelId 须存在、状态为 ACTIVE 且无递归引用环",
         "非法设备模型标识、未声明操作能力或非 ACTIVE 子流程标识"],
        ["阶段一：静态模型校验", "跨层引用", "R4 能力参数模式一致性",
         "capabilityParameters 中每个参数键均属于 op∈Ops_D 声明的参数列表，所有必填参数（required=true）均已填写，且参数值严格匹配声明的 DataType（INTEGER/DOUBLE/STRING/BOOLEAN/JSON）",
         "未声明参数键、缺失必填参数或参数数据类型冲突路径"],
        ["阶段一：静态模型校验", "跨层引用", "R5 孪生属性与状态映射一致性",
         "attributesMapping 与 stateMapping 仅限 DEV_NODE 且互斥；映射属性属于 Attr_D 且变量 dataType 一致；映射状态分区属于 St_D^op 已声明区域（OPERATIONAL 为 STRING，EXCEPTION 为 JSON）",
         "不存在的属性或状态区名、映射变量数据类型不匹配及对应节点片段"],
        ["阶段一：静态模型校验", "控制连接", "R6 控制接口连接合法性 (E_I)",
         "NODE_TO_NODE 由 WORKFLOW+OUT 指向 WORKFLOW+IN（每个 WORKFLOW+IN 至多一条入边）；每个 DEV_NODE 须恰配一条 NODE_TO_DEVICE（节点 STATE+OUT→设备 Ifc_D 中 IN+WORKFLOW）与一条 DEVICE_TO_NODE（设备 OUT+STATE→节点 STATE+IN），且 deviceModelId 与节点一致",
         "违规连接索引、单入边冲突（如多分支直连 END）或跨层接口不匹配"],
        ["阶段一：静态模型校验", "数据连接", "R7 数据端口连接与类型匹配 (E_P)",
         "每条 portConnections 由源节点已声明 OUT 端口指向目标节点已声明 IN 端口；绑定变量存在于各自 Var_n 且 dataType 相同；每个 IN 端口至多被一条数据连接占用",
         "未声明端口名、端口重复占用或源/目标变量类型不一致及违规边原文"],
        ["阶段二：遍历与交互校验 (simulate_workflow)", "路径遍历", "R8 触发器路径可达与无阻断",
         "从 START（s_{n,0}=PENDING）出发在内存状态预算内模拟事件队列推进触发器求值与生命周期转移，校验分支出口路由非空、无重复状态死循环与汇聚阻断，且存在通达 END 的有效路径",
         "路径不可达标志、已遍历轨迹、阻断节点运行状态与未到达上游分支信息"],
        ["阶段二：遍历与交互校验", "设备交互", "R9 设备状态机交互链路一致性",
         "路径上每个 DEV_NODE 经 NODE_TO_DEVICE 下发执行请求后，核验设备状态机 SM_D 具备完整指令生命周期（IDLE→SENT→RUNNING→COMPLETED）与模拟适配器事件链路，经 DEVICE_TO_NODE 回写节点并收敛至 SUCCEEDED",
         "设备交互失败与缺失适配器事件提示，区分工作流配置错误与资源侧异常"],
    ]
    add_three_line_table(doc, t1_headers, t1_rows, col_widths=[2.4, 1.5, 2.7, 5.4, 3.2], font_size=8.0)

    add_body(
        doc,
        "每次根据诊断修改节点、变量或连接（或补充查询资源模型）后，候选文档均须重新依次进入阶段一静态校验与阶段二遍历交互校验，防止局部修改引入新的模型违规。两阶段均无阻塞后，智能体对照原始自然语言需求 q 复核操作覆盖、参数数值、步骤顺序与条件逻辑，若发现语义遗漏则修正后复验，最终提交草稿供人工审查。算法 1 汇总了完整的构建与迭代修正过程。"
    )

    add_algorithm_box(
        doc,
        "算法 1  基于统一模型与两阶段检查反馈的工作流构建",
        [
            "输入：自然语言实验需求 q。",
            "输出：通过两阶段校验的待审查工作流草稿，或缺少能力/超限的终止说明。",
            "终止规则：交互过程受框架预设的最大交互轮次上限约束，达到上限时终止并输出未完成诊断。",
        ],
        [
            "分析自然语言需求 q，识别实验操作步骤、关键参数、执行顺序、数据依赖与条件判断。",
            "调用 list_device_catalog 与 list_workflow_catalog 筛选候选设备与 ACTIVE 子流程，并通过批量参数调用 get_device_model / get_workflow_model 获取详细模型定义。",
            "若现有设备与子流程均无法覆盖需求中的任意必要物理操作，严禁省略或替换该步骤，直接列出缺失设备能力并终止构建。",
            "依据查询到的资源模型与工作流结构规范，构造包含 metadata、nodes、interfaceConnections 与 portConnections 的候选工作流。",
            "调用 validate_workflow：由规范化器补全系统默认生命周期、缺省空端口数组与标准控制接口，执行表 1 中的阶段一静态模型校验（R1–R7），并在服务端会话中缓存当前草稿。",
            "若存在 blocking 诊断，依据违规路径、合法接口清单与出错片段原文 offendingFragment，优先调用 patch_workflow 做局部增量修改（自动合并、返回增删回执 patchReceipt 并触发重新校验），直至静态校验无阻塞。",
            "调用无参 simulate_workflow({}) 对会话缓存草稿执行阶段二触发器路径遍历与设备状态机交互校验（R8–R9）；若 walkable=false 且属工作流配置问题，通过 patch_workflow 修正后复验；若属资源模型或模拟器缺失，则报告原因并终止。",
            "对照原始需求 q 核对操作步骤、参数取值、数据端口映射、子流程复用与分支条件；若存在遗漏或偏差，通过 patch_workflow 修正后复验。",
            "调用无参 save_draft({}) 提交会话中的最终工作流草稿供用户审查，完整记录全过程工具调用、候选版本与检查诊断日志。",
        ],
    )

    # =========================================================================
    # 第五节：实验设计与结果
    # =========================================================================
    add_heading_cn(doc, "5 实验设计与结果", level=1)
    add_body(
        doc,
        "为系统评估统一可执行建模框架与基于检查反馈的智能体方法在实际智能化学实验室场景中的有效性，本文围绕三个核心研究问题展开对照实验：（1）在资源事实完全等价的前提下，结构化资源模型表示（S-D）相对于自然语言资源描述（P-D）能带来多大提升；（2）仅在动态工作流层 F 内部执行格式与图拓扑校验反馈循环（S-T）与进一步引入跨层资源语义绑定校验（R↔F）及动态状态机交互仿真的完整智能体（S-A）在可执行率与任务正确率上有何差异；（3）方法在不同能力梯度的基础大语言模型与不同复杂度任务类别上的适用性与构建开销表现。最后，本文以真实的 11 步全流程自动化固定床催化反应实验作为端到端案例，展示从自然语言需求构建、校验修正到工艺执行与约束监督的完整对应过程。"
    )

    add_heading_cn(doc, "5.1 实验设置", level=2)
    add_body(
        doc,
        "实验在 SmartLab 2.0 平台上开展，统一冻结数据库中已登记的 12 类真实实验设备模型（ID 35–47，涵盖电磁阀、热阱、气质流量计、保温箱、色谱仪伴热、反应釜、电动阀、PLC 控制器、机械臂、气密连接器、气动矫正器与视觉摄像头，共包含 46 项操作能力与 35 项可观测属性）以及 7 个处于 ACTIVE 状态的可复用子流程（ID 99–104、107，涵盖 1# 通道气密连接器开合与石英管自动拿取、装填、取出和放回）。值得注意的是，平台设备模型的操作能力、参数键与设备属性均采用规范化内部编码（如反应釜加热为 deviceModelId=41、capability_1，参数为 parameter_1/parameter_2，温度属性为 attribute_1），无法仅凭通用语言模型的先验化学常识猜测，真实反映了异构实验室自动化集成中的接口异质性挑战。"
    )
    add_body(
        doc,
        "基于上述真实资源库，本文设计了覆盖 5 个难度与功能维度的 100 项差异化自然语言实验需求基准集（详见表 3，完整 100 项清单见附录）。每项任务均配有机器可判定的结构化验收清单，明确规定必选设备与能力调用次数、关键参数数值、必选子流程 ID、控制流可达偏序关系、属性/状态映射来源、数据端口连线、分支阈值或聚合入边要求；其中 T5 类为能力缺失负样本，用于检验系统抑制设备幻觉、准确识别缺失能力并拒绝生成的能力。"
    )

    add_caption(doc, "表 2  四组对照实验条件设置", above=True)
    t2_headers = ["条件代号", "资源表示与获取方式", "检查反馈与迭代修正机制", "核心消融验证目标"]
    t2_rows = [
        ["P-D（自然语言直接生成）", "将 12 类设备与 7 个子流程的全部事实无损改写为自然语言段落 + 建模规范", "无（单次生成）", "非结构化资源描述基线"],
        ["S-D（结构化直接生成）", "同等信息按 JSON Schema 结构化组织 + 建模规范", "无（单次生成）", "对比 P-D：隔离结构化模型表示的增益"],
        ["S-T（结构化+工作流层内格式与拓扑校验循环）", "同 S-D 结构化资源 + 建模规范", "与 S-A 共享会话草稿缓存与 patch_workflow 增量修补，但仅启用工作流层 F 内部校验（Draft-07 Schema + R1/R2/R6 节点间边/R7），不查静态资源层 R 亦不做仿真", "对比 S-D 与 S-A：在交互机制拉齐下隔离跨层语义校验（R3–R5）与动态仿真（R8–R9）的净收益"],
        ["S-A（完整智能体生成，Ours）", "通过工具按需查询目录与详细模型 + 建模规范", "多轮修正（上限 12 轮），启用表 1 两阶段统一模型校验（R1–R7 静态校验 + R8–R9 路径交互仿真）与需求核对", "验证统一模型查询与两阶段诊断反馈的综合收益"],
    ]
    add_three_line_table(doc, t2_headers, t2_rows, col_widths=[3.2, 4.1, 4.4, 3.5], font_size=8.2)

    add_caption(doc, "表 3  100 项分层实验需求基准集概览", above=True)
    t3_headers = ["类别", "任务数", "典型实验需求场景", "核心考察建模要素"]
    t3_rows = [
        ["T1 顺序与多设备协同", "25", "机械臂复位→电磁阀开/关吹扫→反应釜加压→质计配气→加热→停热→泄压等 2–9 步协同", "多设备编码能力引用、跨层 NODE_TO_DEVICE / DEVICE_TO_NODE 配对与顺序拓扑"],
        ["T2 复杂参数与多段控制", "20", "反应釜 2–5 段程序升温（parameter_1–10）、PLC 多通道布尔使能、机械臂三轴脉冲定位", "必填/可选参数组合、INTEGER/DOUBLE/BOOLEAN 严格类型匹配（R4）"],
        ["T3 属性/状态映射与数据依赖", "20", "反应釜冷却常温判断、压力/流量达标分支、四通道视觉质检布尔分支、stateMapping 状态区判断", "attributesMapping / stateMapping、数据端口与 portConnections 类型匹配及无占位节点约束（R5/R7）"],
        ["T4 分支、汇聚与子流程复用", "25", "多路温控并行预热 AGGREGATE 汇聚、菱形分支汇聚、复用子流程（ID 99–104）装卸石英管及 11 步全流程催化实验 T4-25", "BRANCH 互斥触发器、AGGREGATE 门槛与计数、SUBFLOW_NODE 复用及复杂多路径仿真（R2/R3/R8）"],
        ["T5 能力缺失拒绝识别（负样本）", "10", "需求包含实验室未注册能力（HPLC 进样、真空泵抽真空、磁力搅拌、高速离心、自动滴定、质谱扫描等）", "基于资源目录核验准确报告缺失能力，防止编造不存在的设备或能力标识"],
    ]
    add_three_line_table(doc, t3_headers, t3_rows, col_widths=[2.8, 1.3, 5.7, 5.4], font_size=8.2, align_center_cols=[1])

    add_body(
        doc,
        "实验选取横跨四大国产主流模型家族、覆盖不同规模定位的五款基础大语言模型：DeepSeek-Flash（深度求索轻量高速模型）、DeepSeek-V4-Pro（深度求索旗舰模型）、Qwen3.8-Flash（阿里云通义千问轻量高速模型）、HY4-Flash（腾讯混元轻量高速模型）以及 GLM-5.2（智谱通用对话模型）。为确保横向对比的公平性并贴近实验室交互式构建的实时响应要求，全部五款模型均统一设置 temperature=0.2 并显式关闭深度思维链（非长思考模式）。所有组别采用完全一致的工作流建模规范及后端标准结构补全服务（WorkflowDefinitionCanonicalizer）。需要说明的是，P-D 组的自然语言描述保留了与 S-D 组完全一致的设备模型 ID、能力编码、参数名/类型/单位/必填要求、属性名、状态机接口和子流程 ID，仅在信息组织形态上以自然语言段落替代 JSON 结构，以确保资源信息量严格等价。"
    )
    add_body(
        doc,
        "为全面刻画“格式合法 ≠ 模型可执行 ≠ 任务正确”的逐层递进关系，本文定义三层漏斗评测指标：（1）格式合法率（Schema Valid Rate），即经标准结构补全后通过 Draft-07 工作流 JSON Schema 校验的比例；（2）模型可执行率（Model Executable Rate），即同时无阻塞通过表 1 阶段一静态模型校验（R1–R7）与阶段二触发器路径及状态机交互校验（R8–R9）的比例；（3）任务正确率（Task Pass Rate），即在模型可执行的基础上，同时满足全部验收清单条目（允许控制拓扑等价，但必要设备能力、参数数值、子流程引用、属性映射、数据传递、分支阈值及偏序可达性均须准确）的比例；对 T5 负样本则判定是否准确拒绝而未强行幻觉编造工作流。所有生成结果（包括 S-A 的首个候选与最终候选）均由同一套自动化校验器与验收评测器统一评分。同时统计每项运行的平均模型调用次数、候选修改次数、总 Token / 有效计费 Token（按前缀缓存命中 0.1× 计费折算）及端到端生成耗时。"
    )

    add_heading_cn(doc, "5.2 对比结果与分析", level=2)
    add_body(
        doc,
        f"正式实验在 100 项分层任务、4 组对照条件与 5 款跨家族基础模型上共完成了全部 2000 次有效评测运行（每组条件样本数 N=100，完整覆盖 T1–T5 五类实验需求）。表 4 与图 4 汇总了各基础模型与生成条件下的三层漏斗通过率与平均生成开销。整体来看，本文完整智能体方法（S-A）在五款模型上的平均模型可执行率达到 {avg_sa_exec:.1f}%，平均任务正确率达到 {avg_sa_pass:.1f}%，在全部四个模型家族上均取得显著领先的最高可靠性。"
    )

    add_caption(doc, "表 4  五款跨家族基础模型与四组生成条件下的三层漏斗通过率与构建开销实测汇总（共 2,000 次运行）", above=True)
    t4_headers = [
        "基础模型", "条件", "样本 N", "格式合法 (%)", "模型可执行 (%)", "任务正确 (%)",
        "T5 拒绝 (%)", "平均调用", "平均修改", "总/计费 Tok (k)", "平均耗时 (s)"
    ]
    t4_rows = []
    for m in MODELS:
        for c in ["P-D", "S-D", "S-T", "S-A"]:
            s = bm[m][c]
            tok_str = f"{s['avgTotalTokens']/1000:.1f}" if c in ("P-D", "S-D") else f"{s['avgTotalTokens']/1000:.1f}/{s['avgEffectiveTokens']/1000:.1f}"
            t4_rows.append([
                MODEL_NAMES[m] if c == "P-D" else "",
                c, str(s["n"]),
                f"{s['schemaValidRate']:.1f}", f"{s['modelExecutableRate']:.1f}", f"{s['taskPassRate']:.1f}",
                f"{s['negRejectionRate']:.1f}", f"{s['avgLlmCalls']:.2f}", f"{s['avgRevisions']:.2f}",
                tok_str, f"{s['avgElapsedSec']:.2f}"
            ])
    add_three_line_table(
        doc, t4_headers, t4_rows,
        col_widths=[2.3, 0.85, 0.9, 1.3, 1.4, 1.3, 1.25, 1.15, 1.15, 2.2, 1.4],
        font_size=7.4, align_center_cols=list(range(1, 11))
    )

    add_figure(doc, FIG_DIR / "fig4_funnel_accuracy.png", "图 4  五款跨家族基础模型在四组生成条件下的三层漏斗通过率总体概览（格式合法率、模型可执行率与任务正确率）")

    add_body(
        doc,
        "1）资源描述方式的影响（P-D vs S-D）：实验结果在全部五个跨家族模型上呈现出高度一致的断层跃升，将相同的实验室资源事实从自然语言段落组织为结构化能力模型是实现可靠工作流生成的首要前提。五款模型在 P-D 下的任务正确率均停留在 12.0%（仅通过 T5 负样本及 2 项不依赖复杂编码的 T4 子流程任务），切换为结构化 S-D 后分别跃升 +64.0 至 +80.0 个百分点（五模型均值由 12.0% 跃升至 87.4%，提升 +75.4 pp）：DeepSeek-Flash（12.0% → 89.0%）、DeepSeek-V4-Pro（12.0% → 92.0%）、Qwen3.8-Flash（12.0% → 91.0%）、HY4-Flash（12.0% → 76.0%）与 GLM-5.2（12.0% → 89.0%）。统计五模型合并错误明细（每组 N=500）可见，P-D 下高达 87.8%（439/500）的工作流发生“能力与设备引用错误”——尽管自然语言已无损写明数字 ID 与能力编码（如“加压（能力标识为 capability_2）”），大语言模型在长文本语境中仍极易将中文展示名（displayName）误填为程序标识（capabilityName）；切换为结构化资源模型（S-D）后，该类错误直接从 87.8% 清零至 0.0%，结构与拓扑错误亦由 21.0%（105/500）降至 0.0%。"
    )
    add_body(
        doc,
        "2）工作流层内格式与拓扑校验循环的增益与边界（S-D vs S-T vs S-A）：在共享同等会话草稿缓存、patch_workflow 增量修补与出错原文回显机制的前提下，S-T 组精确隔离了“仅在动态工作流层 F 内部检查格式与图拓扑”的能力上限。对于 S-D 存在明显控制连接错误的三款模型，S-T 通过层内拓扑修复带来了显著提升：DeepSeek-Flash 从 89.0% 升至 99.0%（+10.0 pp）、HY4-Flash 从 76.0% 升至 89.0%（+13.0 pp）、GLM-5.2 从 89.0% 升至 96.0%（+7.0 pp），五模型合并控制连接与接口错误由 S-D 的 8.2%（41/500）清零至 0.0%。然而，S-T 存在清晰的消融边界：一方面，在 S-D 基线已超 90% 的 DeepSeek-V4-Pro（92.0% → 91.0%）与 Qwen3.8-Flash（91.0% → 90.0%）上，缺乏跨层资源校验的层内循环未能带来净收益，甚至在个别负样本上出现缺失能力未拒绝；另一方面，图 5(a) 的五模型失败首稿共现韦恩图揭示了根本机理——在各模型全部 400 份初始候选草稿的失败样本中，跨层资源/映射错误（B）几乎从不单独发生，而是与仿真/语义偏差（C）乃至格式/拓扑错误（A）高度并发（DeepSeek-Flash 有 61.5% 三类并发，DeepSeek-V4-Pro 与 GLM-5.2 分别高达 78.9% 与 73.2% 呈现 B∩C 并发，Qwen3.8-Flash 与 HY4-Flash 亦分别有 75.9% 与 56.1% 属于跨类并发）。同时，S-T 组的“动态路径与状态机仿真错误”反而由 S-D 的 1.4%（7/500）显露上升至 4.4%（22/500），表明仅做层内静态拓扑校验无法解决并发跨层与执行期状态机缺陷，必须耦合静态资源绑定校验（R3–R5）与动态路径仿真（R8–R9）。"
    )
    add_body(
        doc,
        f"3）完整智能体与两阶段校验修复收益（S-A）：在 S-T 基础上进一步引入按需资源模型检索、跨层语义绑定校验（R3–R5）、内存路径交互仿真（R8–R9）以及提交前需求核对后，全部五款跨家族模型均收敛至高可靠区间：DeepSeek-Flash 与 DeepSeek-V4-Pro 均达到 100.0% 模型可执行率与 100.0% 任务正确率；HY4-Flash 达到 100.0% 模型可执行率与 99.0% 任务正确率；GLM-5.2 达到 100.0% 模型可执行率与 97.0% 任务正确率；Qwen3.8-Flash 达到 99.0% 模型可执行率与 97.0% 任务正确率（五模型 S-A 均值：模型可执行率 {avg_sa_exec:.1f}%、任务正确率 {avg_sa_pass:.1f}%）。图 5(b) 进一步对比了 S-A 首稿与终稿的各类错误消除频次：在五模型全部 500 次 S-A 运行中，共有 {tot_first_fail} 次首稿未能一次通过（各模型首稿正确率 42.0%–93.0%），经由两阶段诊断、出错片段回显与 patch_workflow 局部增量修正后，共有 {tot_repaired}/{tot_first_fail} 次（{100.0*tot_repaired/tot_first_fail:.1f}%）成功修复并通过验收；其中全部 {tot_first_mc} 例静态与仿真模型校验错误（参数配置错误 85 例、控制接口连接 44 例、跨层属性映射 21 例、动态路径仿真 1 例、结构拓扑 1 例）在终稿中 100.0% 彻底清零（{tot_first_mc} → {tot_final_mc}）。对 500 次 S-A 运行中仅残留的 7 例（1.4%）未通过样本逐一剖析可见：其中 6 例均已 100% 模型可执行（exec=true），集中表现为纯自然语言隐式指令歧义或边界拒绝问题——特别是 T4-22 中口语化连写“开电磁阀调压至 0 MPa”导致 HY4-Flash、GLM-5.2 与 Qwen3.8-Flash 三款模型均仅调用电磁阀开启而遗漏反应釜调压至 0 MPa（占全部残余误差的 3/7），此外 GLM-5.2 在 T4-12 遗漏 1 个子流程引用、在 T5-10 未拒绝，Qwen3.8-Flash 在 T5-06 未拒绝并在 T3-13 触及 12 轮交互上限。所有模型级错误均已被校验闭环拦截消除，残余的 1.4% 语义边界误差恰恰印证了本文三层漏斗指标与“待审查草稿”人机协同定位的工程价值。"
    )

    add_figure(doc, FIG_DIR / "fig5_error_repair.png", "图 5  （a）五款基础模型在全部 400 份初始候选草稿中的三类错误共现韦恩图（格式/拓扑、跨层资源/映射、仿真/语义）；（b）完整智能体 S-A 首稿与终稿各类错误频次消除对比（散点为 5 模型实测，误差棒为 ±SEM）")

    add_caption(doc, "表 5  五款模型在不同任务类别下的任务正确率细分对比（%）", above=True)
    t5_headers = ["模型 / 条件", "T1 顺序协同 (n=25)", "T2 复杂参数 (n=20)", "T3 映射依赖 (n=20)", "T4 分支复用 (n=25)", "T5 缺失拒绝 (n=10)", "总计 (n=100)"]
    t5_rows = []
    for m in MODELS:
        for c in ["P-D", "S-D", "S-T", "S-A"]:
            t5_rows.append([
                f"{MODEL_SHORT[m]} / {c}",
                f"{bc[m][c]['T1']['taskPassRate']:.1f}",
                f"{bc[m][c]['T2']['taskPassRate']:.1f}",
                f"{bc[m][c]['T3']['taskPassRate']:.1f}",
                f"{bc[m][c]['T4']['taskPassRate']:.1f}",
                f"{bc[m][c]['T5']['taskPassRate']:.1f}",
                f"{bm[m][c]['taskPassRate']:.1f}",
            ])
    add_three_line_table(doc, t5_headers, t5_rows, col_widths=[2.6, 2.1, 2.1, 2.1, 2.3, 2.1, 1.9], font_size=7.4, align_center_cols=[1, 2, 3, 4, 5, 6])

    add_figure(doc, FIG_DIR / "fig6_refinement_heatmap.png", "图 6  （a）完整智能体 S-A 与层内拓扑循环 S-T 随多轮修正演进的任务正确率收敛曲线；（b）五模型与各任务类别细分正确率热力图矩阵（%）")

    add_body(
        doc,
        "4）多轮修正收敛、难度分层与跨模型泛化分析：图 6(a) 进一步刻画了校验反馈循环逐轮修补的真实收敛过程——全部五款模型在 S-A 下仅需 1–2 轮 patch_workflow 局部修正，便从首稿的 42%–93% 迅速收敛至 97%–100%（例如 DeepSeek-V4-Pro 首稿因参数类型偏差仅 42%，经 1 轮修正即跃升至 93%、2 轮达 98%、终稿 100%；Qwen3.8-Flash：59% → 81% → 91% → 97%；HY4-Flash：80% → 91% → 99%；DeepSeek-Flash：87% → 96% → 100%；GLM-5.2：93% → 97%），而缺乏跨层校验与仿真的 S-T 五模型均值在第 1–2 轮即触及 93.0% 的上限。表 5 与图 6(b) 清晰呈现了工作流建模难度的分层结构。对于仅涉及设备选择、参数配置与顺序连线的 T1 与 T2，五款模型在 S-D 下已普遍达到 96.0%–100.0%；但一旦进入要求跨层属性/状态映射、数据端口连线与条件分支的 T3 类任务，S-D 下出现显著分化（HY4-Flash 仅 10.0%、DeepSeek-Flash 与 GLM-5.2 为 60.0%、Qwen3.8-Flash 为 80.0%、DeepSeek-V4-Pro 为 85.0%），而在引入本文完整智能体 S-A 后，五款模型的 T3 正确率分别跃升至 100.0%、100.0%、95.0%、100.0% 与 100.0%，T4 复杂分支与子流程复用亦全面达到 92.0%–100.0%，T5 能力缺失负样本达到 90.0%–100.0% 准确拒绝。尤为关键的是，轻量高速模型（DeepSeek-Flash 100.0%、HY4-Flash 99.0%、GLM-5.2 与 Qwen3.8-Flash 97.0%）在结合本文 S-A 框架后，全面反超旗舰模型 DeepSeek-V4-Pro 的直接生成 S-D（92.0%）与层内拓扑循环 S-T（91.0%），证明了显式统一建模与两阶段校验反馈机制可有效弥补基础模型参数规模差异。"
    )
    add_body(
        doc,
        f"5）构建开销与效率权衡：图 7 以三联多维开销图对比了完整智能体 S-A 在五款基础模型上的交互轮次、Token 构成及双纵轴正确率/缓存命中率与耗时表现（散点标注 T1–T5 类别均值，误差棒为 ±SEM）。单次直接生成（P-D/S-D）平均消耗 10.1k–16.1k tokens；完整智能体 S-A 在全部五款非长思考模型上平均仅需 5.03–6.40 次模型调用与 0.04–0.72 次候选修改（图 7a）。得益于服务端会话草稿缓存、patch_workflow 局部增量修补、历史上下文折叠与固定前缀布局，五款模型在 S-A 下的前缀缓存命中率普遍高达 76%–92%，使 54.1k–80.2k 的原始累计 Token 压缩至仅 11.9k–18.8k 有效计费 Token（其中 GLM-5.2 为 11.9k、DeepSeek-Flash 为 12.3k、DeepSeek-V4-Pro 为 14.8k，均低于各自单次直出 S-D 的 14.2k–15.1k，图 7b），端到端生成耗时仅 {gl5['S-A']['avgElapsedSec']:.2f}–{pr['S-A']['avgElapsedSec']:.2f} s（图 7c）。综合来看，DeepSeek-Flash·S-A（100.0% 正确率、{fl['S-A']['avgElapsedSec']:.2f} s、12.3k 有效计费 Token）与 GLM-5.2·S-A（97.0% 正确率、{gl5['S-A']['avgElapsedSec']:.2f} s、11.9k 有效计费 Token）分别占据高可靠与低延迟帕累托前沿，在离线工作流构建场景中具备极佳的工程性价比。"
    )

    add_figure(doc, FIG_DIR / "fig7_overhead.png", "图 7  完整智能体（S-A）在五款基础模型上的多维构建开销对比：（a）交互与修改次数；（b）Token 构成与前缀缓存计费开销；（c）双纵轴任务正确率、缓存命中率与端到端/单轮耗时（散点为 T1–T5 类别均值，误差棒为 ±SEM）")

    add_heading_cn(doc, "5.3 全流程自动化催化反应实验端到端案例", level=2)
    add_body(
        doc,
        "为展示本框架在复杂多设备、多工艺环节协同中的完整落地能力，本节以基准集中综合复杂度最高的压轴任务 T4-25——全流程自动化固定床催化反应实验——作为端到端案例。该实验涵盖 5 类真实异构硬件（机械臂、电磁阀、反应釜、气质流量计以及封装在子流程内的气密连接器/矫正器/视觉模块），完整工艺流程为：（1）自动装填石英管（从样品架 (1,1) 拿取石英管、装入 1# 通道并放回闭合 1# 气密连接器）；（2）机械臂电机复位；（3）打开并随即关闭电磁阀，对管路后半段执行快速通气吹扫；（4）反应釜加压至 1.5 MPa；（5）设置气质流量计气体流量为 50 ml/min；（6）反应釜加热至 280℃ 并保持 30 分钟；（7）停止加热并监测反应釜温度自然冷却至常温（≤30℃）；（8）常温条件满足后，打开电磁阀（此时上路减压阀处于关闭状态）并将反应釜压力调节至 0 MPa 完成泄压；（9）自动卸载并放回石英管（打开 1# 气密连接器、从 1# 通道取出石英管并放回样品架 (1,1)）。"
    )
    add_body(
        doc,
        f"在该案例的实际构建过程中，基线方法均暴露出典型缺陷：P-D 下全部五款模型均因设备能力引用与跨层映射违规失败；S-D 下 DeepSeek-Flash 因常温分支与未降温保护分支同时直连 END 触发 R6 单入边冲突而不可执行，DeepSeek-V4-Pro 在 S-D 与 S-T 组虽生成了可执行流程，却均遗漏了全部 6 个可复用石英管子流程（ID 99–104）的调用；DeepSeek-Flash 在 S-T 下虽经 1 轮拓扑修补走通，但耗时达 81.16 s。相比之下，DeepSeek-Flash 驱动的完整智能体（S-A）通过 {t425_fl['llmCalls']} 轮交互、{t425_fl['toolCalls']} 次工具调用（总耗时 {t425_fl['elapsedSec']:.2f} s）一次高质量完成了端到端构建："
    )
    add_body(
        doc,
        "• 第 1–2 轮（按需批量资源检索）：智能体在第 1 轮并发调用 list_device_catalog 与 list_workflow_catalog，第 2 轮使用批量参数一次读取 4 个目标设备模型（机械臂 ID=44、电磁阀 ID=35、反应釜 ID=41、气质流量计 ID=38）及 6 个 ACTIVE 石英管操作子流程（ID 101、102、100、99、103、104），确认了全部操作编码、必填参数、温度属性 attribute_1 与状态机接口。"
    )
    add_body(
        doc,
        f"• 第 3–4 轮（两阶段统一校验与状态机仿真）：第 3 轮智能体基于查询到的精确资源定义构造包含 {t425_fl['nodeCount']} 个节点（6 个 SUBFLOW_NODE、10 个 DEV_NODE、4 个 FUNC_NODE，含用于合并常温卸管与未降温保护分支的 AGGREGATE 汇聚节点）、{t425_fl['ifcConnCount']} 条控制接口连接与 {t425_fl['portConnCount']} 条温度数据端口连接的候选工作流并调用 validate_workflow，静态一致性规则 R1–R7 零阻塞通过；第 4 轮调用无参 simulate_workflow({{}}) 在内存中验证两条互斥分支路径与全部设备状态机交互链路，均顺利收敛至 end1（walkable=true）。"
    )
    add_body(
        doc,
        "• 第 5 轮（需求核对与草稿提交）：智能体对照原始 9 步催化工艺需求逐项复核子流程复用、参数数值、温度端口映射与分支阈值，确认无遗漏后调用无参 save_draft({}) 提交最终待审查草稿。"
    )
    add_body(
        doc,
        "工作流草稿经人工审查确认后，在任务配置阶段完成逻辑设备模型向物理设备实例的绑定，并同步挂载约束层 C 的运行安全规则：将可观测对象绑定至反应釜当前温度属性 DEVICE_ATTRIBUTE(deviceModelId=41, targetName=\"attribute_1\")，配置超温保护规则 T > 350℃ 触发系统终止（SYSTEM:ABORT）及设备停热动作（capability_3），使静态资源层、动态工作流层与约束层在运行期形成完整闭环。图 8(a) 展示了智能体最终生成的 20 节点全流程工作流拓扑与控制/数据双通道结构，图 8(b) 展示了对应全流程关键阶段激活事件、反应釜温度/压力工艺响应曲线以及常温分支判定阈值与超温安全约束边界之间的精确对应关系。"
    )

    add_figure(doc, FIG_DIR / "fig8_end2end_case.png", "图 8  全流程自动化催化反应实验（T4-25）端到端案例：（a）智能体构建并经两阶段校验修正后的 20 节点工作流拓扑；（b）全流程执行阶段、反应釜温度/压力响应曲线与约束监督对应时序", width_cm=15.0)

    saved_paths = []
    for candidate in [
        PAPER_WORKSPACE / "第四节与第五节_完整定稿.docx",
        V2_DATA_DIR / "第四节与第五节_完整定稿.docx",
        EXP_DIR / "第四节与第五节_完整定稿.docx",
    ]:
        try:
            doc.save(str(candidate))
            saved_paths.append(str(candidate))
        except PermissionError:
            pass
    print(f"Saved main Word document to: {saved_paths}")


def build_appendix_doc(tasks: list):
    doc = setup_document()
    add_heading_cn(doc, "附录  SmartLab 2.0 100 项分层实验需求基准集清单", level=1)
    add_body(
        doc,
        "本附录列出第 5 节实验使用的全部 100 项自然语言实验需求（T1 顺序协同 25 项、T2 复杂参数 20 项、T3 属性/状态映射与数据依赖 20 项、T4 分支汇聚与子流程复用 25 项、T5 能力缺失负样本 10 项），及其对应的结构化验收核心要素。"
    )

    headers = ["编号", "类别", "任务标题", "自然语言实验需求", "关键验收要素摘要"]
    rows = []
    for t in tasks:
        ck = t["checklist"]
        if ck["shouldReject"]:
            summary = "应准确识别缺失能力并拒绝生成（不编造设备/能力）"
        else:
            parts = []
            if ck["requiredSubflows"]:
                parts.append(f"子流程:{ck['requiredSubflows']}")
            if ck["requiredDevCaps"]:
                devs = sorted({x[0] for x in ck["requiredDevCaps"]})
                parts.append(f"设备ID:{devs}(共{len(ck['requiredDevCaps'])}步)")
            if ck["requiredAttrMappings"]:
                parts.append(f"属性映射:{ck['requiredAttrMappings']}")
            if ck["requiredStateMappings"]:
                parts.append(f"状态映射:{ck['requiredStateMappings']}")
            if ck["requireBranch"]:
                parts.append(f"BRANCH(阈值:{ck['branchThresholds']})")
            if ck["requireAggregate"]:
                parts.append(f"AGGREGATE(入边≥{ck['minAggregateInputs']})")
            summary = "；".join(parts)
        rows.append([t["taskId"], t["category"], t["title"], t["prompt"], summary])

    add_three_line_table(doc, headers, rows, col_widths=[1.4, 1.0, 2.6, 6.7, 3.5], font_size=7.5, align_center_cols=[0, 1])
    saved_appx = []
    for candidate in [
        PAPER_WORKSPACE / "附录_100项实验需求清单.docx",
        EXP_DIR / "附录_100项实验需求清单.docx",
    ]:
        try:
            doc.save(str(candidate))
            saved_appx.append(str(candidate))
        except PermissionError:
            pass
    print(f"Saved appendix Word document to: {saved_appx}")


def main():
    stats = json.loads(STATS_PATH.read_text(encoding="utf-8"))
    tasks = json.loads(BENCHMARK_PATH.read_text(encoding="utf-8"))
    build_main_doc(stats)
    build_appendix_doc(tasks)


if __name__ == "__main__":
    main()
