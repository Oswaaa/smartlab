"""
分析 SmartLab 2.0 实验结果（runs.jsonl），生成完整统计表 summary_stats.json 与
4 张 300 DPI 出版级论文中文配图（fig4 ~ fig7）。
"""
import json
import os
from collections import Counter, defaultdict
from pathlib import Path

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import matplotlib.patches as mpatches
import numpy as np

# 配置中文字体与学术风格
plt.rcParams["font.sans-serif"] = ["Microsoft YaHei", "SimHei", "DejaVu Sans"]
plt.rcParams["axes.unicode_minus"] = False
plt.rcParams["figure.dpi"] = 300
plt.rcParams["savefig.dpi"] = 300

EXP_DIR = Path(__file__).resolve().parent
# 设置 SMARTLAB_RESULTS 可分析其他结果文件（如 runs_v2.jsonl），统计与图片输出到带同名后缀的位置，不覆盖旧结果
_override = os.environ.get("SMARTLAB_RESULTS")
RESULTS_PATH = Path(_override) if _override else EXP_DIR / "results" / "runs.jsonl"
STATS_PATH = (RESULTS_PATH.parent / f"summary_{RESULTS_PATH.stem}.json") if _override \
    else EXP_DIR / "results" / "summary_stats.json"
FIG_DIR = (EXP_DIR / f"figures_{RESULTS_PATH.stem}") if _override else EXP_DIR / "figures"
FIG_DIR.mkdir(parents=True, exist_ok=True)

MODELS = ["deepseek-flash", "deepseek-v4-pro", "qwen3.8-flash", "hy4-flash", "glm-5.2"]
MODEL_LABELS = {
    "deepseek-flash": "DeepSeek-Flash",
    "deepseek-v4-pro": "DeepSeek-V4-Pro",
    "qwen3.8-flash": "Qwen3.8-Flash",
    "hy4-flash": "HY4-Flash",
    "glm-5.2": "GLM-5.2",
}
_export_override = os.environ.get("SMARTLAB_EXPORT_DIR")
EXPORT_DATA_DIR = Path(_export_override) if _export_override else Path(r"d:\360MoveData\Users\22960\Desktop\论文修改\实验数据\五模型2000次_v2定稿")
CONDITIONS = ["P-D", "S-D", "S-T", "S-A"]
CATEGORIES = ["T1", "T2", "T3", "T4", "T5"]
CAT_LABELS = {
    "T1": "T1 顺序协同",
    "T2": "T2 复杂参数",
    "T3": "T3 映射依赖",
    "T4": "T4 分支汇聚复用",
    "T5": "T5 缺失拒绝",
}


def load_runs():
    records = {}
    errors = []
    for line in RESULTS_PATH.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line:
            continue
        r = json.loads(line)
        key = (r["model"], r["condition"], r["taskId"])
        if r.get("runtimeError"):
            errors.append(r)
            continue
        records[key] = r
    return records, errors


def compute_stats(records):
    by_mc = defaultdict(list)
    for (m, c, tid), r in records.items():
        by_mc[(m, c)].append(r)

    summary = {"totalValidRecords": len(records), "byModelCondition": {}, "byCategory": {}, "agentRepair": {}, "caseT425": {}}

    for m in MODELS:
        summary["byModelCondition"][m] = {}
        summary["byCategory"][m] = {}
        for c in CONDITIONS:
            rs = by_mc[(m, c)]
            n = len(rs)
            if n == 0:
                continue
            normal = [r for r in rs if r["category"] != "T5"]
            neg = [r for r in rs if r["category"] == "T5"]

            def rate(arr, key):
                return round(100.0 * sum(1 for x in arr if x["finalEval"].get(key)) / max(1, len(arr)), 2)

            summary["byModelCondition"][m][c] = {
                "n": n,
                "schemaValidRate": rate(rs, "schemaValid"),
                "staticValidRate": rate(rs, "staticValid"),
                "modelExecutableRate": rate(rs, "modelExecutable"),
                "taskPassRate": rate(rs, "taskPass"),
                "normalN": len(normal),
                "normalSchemaValidRate": rate(normal, "schemaValid"),
                "normalModelExecutableRate": rate(normal, "modelExecutable"),
                "normalTaskPassRate": rate(normal, "taskPass"),
                "negN": len(neg),
                "negRejectionRate": rate(neg, "taskPass"),
                "avgLlmCalls": round(float(np.mean([r["llmCalls"] for r in rs])), 2),
                "avgToolCalls": round(float(np.mean([r.get("toolCalls", 0) for r in rs])), 2),
                "avgRevisions": round(float(np.mean([r.get("revisions", 0) for r in rs])), 2),
                "avgPatchCalls": round(float(np.mean([r.get("patchCalls", 0) for r in rs])), 2),
                "avgPromptTokens": round(float(np.mean([r.get("promptTokens", 0) for r in rs])), 1),
                "avgCompletionTokens": round(float(np.mean([r.get("completionTokens", 0) for r in rs])), 1),
                "avgTotalTokens": round(float(np.mean([r.get("totalTokens", 0) for r in rs])), 1),
                "avgCacheHitTokens": round(float(np.mean([r.get("cacheHitTokens", 0) for r in rs])), 1),
                "cacheHitRate": round(
                    100.0 * sum(r.get("cacheHitTokens", 0) for r in rs) / max(1, sum(r.get("promptTokens", 0) for r in rs)),
                    2,
                ),
                "avgEffectiveTokens": round(
                    float(np.mean([r.get("effectiveTokens", r.get("totalTokens", 0)) for r in rs])), 1
                ),
                "avgElapsedSec": round(float(np.mean([r.get("elapsedSec", 0) for r in rs])), 2),
                "errorCategoryCounts": dict(Counter(
                    ec for r in rs for ec in (r["finalEval"].get("errorCategories") or [])
                )),
            }

            summary["byCategory"][m][c] = {}
            for cat in CATEGORIES:
                crs = [r for r in rs if r["category"] == cat]
                summary["byCategory"][m][c][cat] = {
                    "n": len(crs),
                    "schemaValidRate": rate(crs, "schemaValid"),
                    "modelExecutableRate": rate(crs, "modelExecutable"),
                    "taskPassRate": rate(crs, "taskPass"),
                }

        # S-A repair dynamics
        sa_rs = by_mc[(m, "S-A")]
        if sa_rs:
            first_pass = sum(1 for r in sa_rs if r["firstEval"].get("taskPass"))
            final_pass = sum(1 for r in sa_rs if r["finalEval"].get("taskPass"))
            first_exec = sum(1 for r in sa_rs if r["firstEval"].get("modelExecutable"))
            final_exec = sum(1 for r in sa_rs if r["finalEval"].get("modelExecutable"))
            first_fail_runs = [r for r in sa_rs if not r["firstEval"].get("taskPass")]
            repaired_pass = sum(1 for r in first_fail_runs if r["finalEval"].get("taskPass"))
            still_fail = sum(1 for r in first_fail_runs if not r["finalEval"].get("taskPass"))
            # New error introduced: categories in final that were not in first
            new_err_runs = 0
            for r in sa_rs:
                f_set = set(r["firstEval"].get("errorCategories") or [])
                e_set = set(r["finalEval"].get("errorCategories") or [])
                if e_set - f_set:
                    new_err_runs += 1
            first_err_counts = Counter(ec for r in sa_rs for ec in (r["firstEval"].get("errorCategories") or []))
            final_err_counts = Counter(ec for r in sa_rs for ec in (r["finalEval"].get("errorCategories") or []))
            # Distinguish model check errors vs task understanding errors
            model_check_cats = {
                "能力与设备引用错误", "子流程引用错误", "参数配置错误", "变量与属性映射错误",
                "控制连接与接口错误", "数据端口连接错误", "结构与拓扑错误", "遍历与交互仿真错误",
            }
            task_sem_cats = {"任务要求遗漏或语义偏差", "缺失能力未拒绝(幻觉生成)", "错误拒绝或无有效输出"}
            summary["agentRepair"][m] = {
                "n": len(sa_rs),
                "firstExecRate": round(100.0 * first_exec / len(sa_rs), 2),
                "finalExecRate": round(100.0 * final_exec / len(sa_rs), 2),
                "firstPassRate": round(100.0 * first_pass / len(sa_rs), 2),
                "finalPassRate": round(100.0 * final_pass / len(sa_rs), 2),
                "firstFailCount": len(first_fail_runs),
                "repairedPassCount": repaired_pass,
                "stillFailCount": still_fail,
                "newErrorIntroducedRuns": new_err_runs,
                "firstErrorCounts": dict(first_err_counts),
                "finalErrorCounts": dict(final_err_counts),
                "firstModelCheckErrors": sum(v for k, v in first_err_counts.items() if k in model_check_cats),
                "finalModelCheckErrors": sum(v for k, v in final_err_counts.items() if k in model_check_cats),
                "firstSemanticErrors": sum(v for k, v in first_err_counts.items() if k in task_sem_cats),
                "finalSemanticErrors": sum(v for k, v in final_err_counts.items() if k in task_sem_cats),
            }

        # T4-25 case
        summary["caseT425"][m] = {}
        for c in CONDITIONS:
            r = records.get((m, c, "T4-25"))
            if r:
                doc = r.get("finalDoc") or {}
                summary["caseT425"][m][c] = {
                    "llmCalls": r.get("llmCalls"),
                    "toolCalls": r.get("toolCalls"),
                    "revisions": r.get("revisions"),
                    "totalTokens": r.get("totalTokens"),
                    "elapsedSec": r.get("elapsedSec"),
                    "firstEval": {k: r["firstEval"].get(k) for k in ("schemaValid", "modelExecutable", "taskPass", "errorCategories")},
                    "finalEval": {k: r["finalEval"].get(k) for k in ("schemaValid", "modelExecutable", "taskPass", "errorCategories", "semanticErrors")},
                    "nodeCount": len(doc.get("nodes", [])) if isinstance(doc, dict) else 0,
                    "ifcConnCount": len(doc.get("interfaceConnections", [])) if isinstance(doc, dict) else 0,
                    "portConnCount": len(doc.get("portConnections", [])) if isinstance(doc, dict) else 0,
                    "trace": r.get("trace", []),
                }

    return summary


def plot_fig4_funnel(summary):
    pass


def plot_fig5_error_and_category(summary):
    pass


def plot_fig6_overhead(summary):
    pass
    fig, axes = plt.subplots(1, 2, figsize=(11.5, 4.4), sharey=True)
    x = np.arange(len(CONDITIONS))
    w = 0.25
    colors = ["#7FB3D5", "#2E86C1", "#1B4F72"]
    metrics = [
        ("schemaValidRate", "格式合法率 (Schema Valid)"),
        ("modelExecutableRate", "模型可执行率 (Model Executable)"),
        ("taskPassRate", "任务正确率 (Task Pass)"),
    ]

    for ax, m in zip(axes, MODELS):
        mc = summary["byModelCondition"].get(m, {})
        for idx, (k, label) in enumerate(metrics):
            vals = [mc.get(c, {}).get(k, 0.0) for c in CONDITIONS]
            bars = ax.bar(x + (idx - 1) * w, vals, width=w, label=label, color=colors[idx], edgecolor="white", linewidth=0.6)
            for b, v in zip(bars, vals):
                ax.text(b.get_x() + b.get_width() / 2, v + 1.2, f"{v:.0f}%", ha="center", va="bottom", fontsize=7.5)
        ax.set_title(f"{MODEL_LABELS[m]}", fontsize=11, fontweight="bold", pad=8)
        ax.set_xticks(x)
        xlabels = [f"{c}\n(n={mc.get(c,{}).get('n',0)})" if mc.get(c, {}).get("n", 100) < 100 else c for c in CONDITIONS]
        ax.set_xticklabels(xlabels, fontsize=9.5)
        ax.set_ylim(0, 112)
        ax.grid(axis="y", linestyle="--", alpha=0.35)
        ax.spines["top"].set_visible(False)
        ax.spines["right"].set_visible(False)

    axes[0].set_ylabel("通过率 (%)", fontsize=10.5)
    handles, labels = axes[0].get_legend_handles_labels()
    fig.legend(handles, labels, loc="upper center", ncol=3, frameon=False, fontsize=9.5, bbox_to_anchor=(0.5, 1.02))
    plt.tight_layout(rect=[0, 0, 1, 0.93])
    plt.savefig(FIG_DIR / "fig4_funnel_accuracy.png", bbox_inches="tight")
    plt.close(fig)


def plot_fig5_error_and_category(summary):
    """图 5：(a) S-A 初稿与终稿各类错误频次对比（合并双模型）；(b) 分任务类别正确率对比。"""
    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(12.2, 4.6))

    # (a) S-A first vs final error counts (pooled across both models)
    err_order = [
        "能力与设备引用错误",
        "参数配置错误",
        "变量与属性映射错误",
        "控制连接与接口错误",
        "数据端口连接错误",
        "结构与拓扑错误",
        "遍历与交互仿真错误",
        "任务要求遗漏或语义偏差",
    ]
    short_labels = ["能力引用", "参数配置", "属性/状态映射", "控制接口连接", "数据端口连接", "结构与拓扑", "路径仿真", "任务语义遗漏"]
    first_vals = []
    final_vals = []
    for k in err_order:
        fv = sum(summary["agentRepair"].get(m, {}).get("firstErrorCounts", {}).get(k, 0) for m in MODELS)
        ev = sum(summary["agentRepair"].get(m, {}).get("finalErrorCounts", {}).get(k, 0) for m in MODELS)
        first_vals.append(fv)
        final_vals.append(ev)

    y = np.arange(len(short_labels))
    h = 0.36
    b1 = ax1.barh(y - h / 2, first_vals, height=h, label="S-A 首稿", color="#E67E22", alpha=0.88)
    b2 = ax1.barh(y + h / 2, final_vals, height=h, label="S-A 终稿", color="#27AE60", alpha=0.90)
    for bar, v in zip(b1, first_vals):
        if v > 0:
            ax1.text(v + 0.5, bar.get_y() + bar.get_height() / 2, str(v), va="center", fontsize=8)
    for bar, v in zip(b2, final_vals):
        if v > 0:
            ax1.text(v + 0.5, bar.get_y() + bar.get_height() / 2, str(v), va="center", fontsize=8)
    ax1.set_yticks(y)
    ax1.set_yticklabels(short_labels, fontsize=9)
    ax1.invert_yaxis()
    total_sa_n = sum(summary["agentRepair"].get(m, {}).get("n", 0) for m in MODELS)
    ax1.set_xlabel(f"错误出现次数（S-A 共 {total_sa_n} 次运行合计）", fontsize=9.5)
    ax1.set_title("(a) 智能体初稿与最终候选错误类型对比", fontsize=10.5, fontweight="bold")
    ax1.legend(frameon=False, fontsize=9, loc="lower right")
    ax1.grid(axis="x", linestyle="--", alpha=0.35)
    ax1.spines["top"].set_visible(False)
    ax1.spines["right"].set_visible(False)

    # (b) Task pass rate by category (use complete 100-task DeepSeek-Flash for fair full-category comparison)
    x = np.arange(len(CATEGORIES))
    w = 0.19
    cond_colors = ["#95A5A6", "#5DADE2", "#F5B041", "#1E8449"]
    for idx, c in enumerate(CONDITIONS):
        vals = []
        for cat in CATEGORIES:
            vals.append(summary["byCategory"].get("deepseek-flash", {}).get(c, {}).get(cat, {}).get("taskPassRate", 0.0))
        bars = ax2.bar(x + (idx - 1.5) * w, vals, width=w, label=c, color=cond_colors[idx], edgecolor="white")
        for b, v in zip(bars, vals):
            ax2.text(b.get_x() + b.get_width() / 2, v + 1.2, f"{v:.0f}", ha="center", va="bottom", fontsize=7.2)

    ax2.set_xticks(x)
    ax2.set_xticklabels([CAT_LABELS[k] for k in CATEGORIES], fontsize=8.5, rotation=10)
    ax2.set_ylim(0, 114)
    ax2.set_ylabel("任务正确率 (%)", fontsize=9.5)
    ax2.set_title("(b) 不同任务类别下四组条件的任务正确率（DeepSeek-Flash）", fontsize=10.2, fontweight="bold")
    ax2.legend(frameon=False, ncol=4, fontsize=8.5, loc="upper center")
    ax2.grid(axis="y", linestyle="--", alpha=0.35)
    ax2.spines["top"].set_visible(False)
    ax2.spines["right"].set_visible(False)

    plt.tight_layout()
    plt.savefig(FIG_DIR / "fig5_error_repair.png", bbox_inches="tight")
    plt.close(fig)


def plot_fig6_overhead(summary):
    """图 6：不同生成条件下的构建开销与正确率权衡。"""
    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(11.5, 4.3))
    x = np.arange(len(CONDITIONS))
    w = 0.34
    m_colors = ["#3498DB", "#8E44AD"]

    # (a) Average elapsed time (s) with call count annotated
    for idx, m in enumerate(MODELS):
        mc = summary["byModelCondition"].get(m, {})
        times = [mc.get(c, {}).get("avgElapsedSec", 0.0) for c in CONDITIONS]
        calls = [mc.get(c, {}).get("avgLlmCalls", 0.0) for c in CONDITIONS]
        bars = ax1.bar(x + (idx - 0.5) * w, times, width=w, label=MODEL_LABELS[m], color=m_colors[idx], alpha=0.88)
        for b, t, ca in zip(bars, times, calls):
            ax1.text(b.get_x() + b.get_width() / 2, t + 0.5, f"{t:.1f}s\n({ca:.1f}次)", ha="center", va="bottom", fontsize=7.5)
    ax1.set_xticks(x)
    ax1.set_xticklabels(CONDITIONS, fontsize=10)
    ax1.set_ylabel("平均生成耗时 (s)", fontsize=10)
    ax1.set_title("(a) 平均生成耗时与模型调用次数", fontsize=10.5, fontweight="bold")
    ax1.legend(frameon=False, fontsize=9)
    ax1.grid(axis="y", linestyle="--", alpha=0.35)
    ax1.spines["top"].set_visible(False)
    ax1.spines["right"].set_visible(False)
    ax1.set_ylim(0, max(10, ax1.get_ylim()[1] * 1.18))

    # (b) Average total tokens (k) grouped bar chart with effective billed tokens for S-A
    for idx, m in enumerate(MODELS):
        mc = summary["byModelCondition"].get(m, {})
        toks = [mc.get(c, {}).get("avgTotalTokens", 0.0) / 1000.0 for c in CONDITIONS]
        effs = [mc.get(c, {}).get("avgEffectiveTokens", mc.get(c, {}).get("avgTotalTokens", 0.0)) / 1000.0 for c in CONDITIONS]
        accs = [mc.get(c, {}).get("taskPassRate", 0.0) for c in CONDITIONS]
        bars = ax2.bar(x + (idx - 0.5) * w, toks, width=w, label=MODEL_LABELS[m], color=m_colors[idx], alpha=0.88)
        for c_i, (b, tk, ef, ac) in enumerate(zip(bars, toks, effs, accs)):
            if CONDITIONS[c_i] == "S-A" and ef < tk * 0.9:
                # Draw darker inner bar showing effective billed tokens after prefix caching
                ax2.bar(b.get_x() + b.get_width() / 2, ef, width=w * 0.82, color="#1E8449" if idx == 0 else "#5B2C6F", alpha=0.92)
                lbl = f"{tk:.1f}k\n(计费{ef:.1f}k)"
            else:
                lbl = f"{tk:.1f}k\n({ac:.0f}%)"
            ax2.text(b.get_x() + b.get_width() / 2, tk + 1.0, lbl, ha="center", va="bottom", fontsize=7.0)

    ax2.set_xticks(x)
    ax2.set_xticklabels(CONDITIONS, fontsize=10)
    ax2.set_ylabel("平均总 Token 消耗 (k tokens / 任务)", fontsize=10)
    ax2.set_title("(b) 平均总 Token 消耗（S-A 含前缀缓存有效计费 Token）", fontsize=10.2, fontweight="bold")
    ax2.set_ylim(0, max(72, ax2.get_ylim()[1] * 1.22))
    ax2.legend(frameon=False, fontsize=9, loc="upper left")
    ax2.grid(axis="y", linestyle="--", alpha=0.35)
    ax2.spines["top"].set_visible(False)
    ax2.spines["right"].set_visible(False)

    plt.tight_layout()
    plt.savefig(FIG_DIR / "fig6_overhead.png", bbox_inches="tight")
    plt.close(fig)


def plot_fig7_end2end_case():
    """图 7：全流程自动化催化反应实验（T4-25）端到端案例示意图（工作流拓扑 + 工艺参数与约束监督时序）。"""
    fig = plt.figure(figsize=(12.0, 6.8))
    gs = fig.add_gridspec(2, 1, height_ratios=[1.15, 1.0], hspace=0.35)

    # Panel (a): Workflow Topology
    ax_top = fig.add_subplot(gs[0])
    ax_top.set_xlim(0, 100)
    ax_top.set_ylim(-5, 40)
    ax_top.axis("off")
    ax_top.set_title("(a) 智能体构建并通过两阶段校验的全流程自动化催化实验工作流（T4-25）", fontsize=11, fontweight="bold", pad=6)

    def draw_box(ax, x, y, w, h, title, sub, facecolor, edgecolor):
        rect = mpatches.FancyBboxPatch(
            (x, y), w, h, boxstyle="round,pad=0.3,rounding_size=1.2",
            facecolor=facecolor, edgecolor=edgecolor, linewidth=1.3
        )
        ax.add_patch(rect)
        ax.text(x + w / 2, y + h * 0.64, title, ha="center", va="center", fontsize=8.0, fontweight="bold", color="#1C2833")
        if sub:
            ax.text(x + w / 2, y + h * 0.28, sub, ha="center", va="center", fontsize=6.8, color="#34495E")

    def arrow(ax, x1, y1, x2, y2, color="#2C3E50", style="->", ls="-", lw=1.2, rad=0.0):
        ax.annotate(
            "", xy=(x2, y2), xytext=(x1, y1),
            arrowprops=dict(arrowstyle=style, color=color, linestyle=ls, lw=lw,
                            connectionstyle=f"arc3,rad={rad}")
        )

    # Row 1 (y=26..36): Start -> Subflow Load (101->102->100) -> Reset(44) -> Valve Open/Close(35) -> Pressurize(41) -> MFC(38) -> Heat(41)
    r1_nodes = [
        (1.0, 27, 6.5, 9, "START", "FUNC_NODE", "#EAECEE", "#566573"),
        (9.5, 27, 15.5, 9, "装填石英管 (×3)", "SUBFLOW: 101→102→100", "#D6EAF8", "#2E86C1"),
        (27.0, 27, 10.5, 9, "机械臂复位", "DEV44: cap_8", "#E8F8F5", "#16A085"),
        (39.5, 27, 13.0, 9, "电磁阀开→关", "DEV35: cap_1→cap_2", "#E8F8F5", "#16A085"),
        (54.5, 27, 12.0, 9, "反应釜加压", "DEV41: cap_2 (1.5MPa)", "#E8F8F5", "#16A085"),
        (68.5, 27, 12.5, 9, "质计配气", "DEV38: cap_1 (50ml/m)", "#E8F8F5", "#16A085"),
        (83.0, 27, 15.0, 9, "反应釜加热", "DEV41: cap_1 (280℃,30m)", "#E8F8F5", "#16A085"),
    ]
    for box in r1_nodes:
        draw_box(ax_top, *box)
    for i in range(len(r1_nodes) - 1):
        b1, b2 = r1_nodes[i], r1_nodes[i + 1]
        arrow(ax_top, b1[0] + b1[2], b1[1] + b1[3] / 2, b2[0], b2[1] + b2[3] / 2)

    # Row 2 (y=6..15): StopHeat(41, attr_1) -> BRANCH(T<=30) -> ValveOpen(35) -> Depressurize(41, 0MPa) -> Subflow Unload(99->103->104) -> AGGREGATE -> END
    r2_nodes = [
        (84.0, 10, 14.5, 8.5, "停止加热", "DEV41: cap_3", "#E8F8F5", "#16A085"),
        (68.5, 10, 13.5, 8.5, "常温冷却分支", "BRANCH (T≤30℃)", "#FEF5E7", "#D68910"),
        (54.5, 10, 12.0, 8.5, "打开电磁阀", "DEV35: cap_1", "#E8F8F5", "#16A085"),
        (40.5, 10, 12.0, 8.5, "反应釜泄压", "DEV41: cap_2 (0MPa)", "#E8F8F5", "#16A085"),
        (21.5, 10, 17.0, 8.5, "放回石英管 (×3)", "SUBFLOW: 99→103→104", "#D6EAF8", "#2E86C1"),
        (10.0, 10, 9.5, 8.5, "汇聚", "AGGREGATE(1)", "#F4ECF7", "#8E44AD"),
        (1.0, 10, 7.0, 8.5, "END", "FUNC_NODE", "#EAECEE", "#566573"),
    ]
    for box in r2_nodes:
        draw_box(ax_top, *box)
    # Else branch node (>30C -> stop heat again -> AGGREGATE)
    draw_box(ax_top, 45.0, 1.0, 18.0, 6.2, "未降温再停热 (>30℃)", "DEV41: cap_3", "#FDEDEC", "#C0392B")

    # Connect Row 1 end (Heat) -> Row 2 start (StopHeat)
    arrow(ax_top, 91.2, 27, 91.2, 18.5)
    # Row 2 control edges (right to left)
    for i in range(len(r2_nodes) - 1):
        b1, b2 = r2_nodes[i], r2_nodes[i + 1]
        arrow(ax_top, b1[0], b1[1] + b1[3] / 2, b2[0] + b2[2], b2[1] + b2[3] / 2)
    # Else branch arrows: BRANCH -> StopHeatAgain -> AGGREGATE
    arrow(ax_top, 75.0, 10.0, 63.0, 4.1, color="#C0392B", lw=1.1, rad=-0.12)
    arrow(ax_top, 45.0, 4.1, 14.8, 10.0, color="#C0392B", lw=1.1, rad=-0.08)
    # Data edge (portConnections): Heat(attr_1) -> BRANCH
    arrow(ax_top, 83.0, 29.0, 75.2, 18.5, color="#C0392B", ls="--", lw=1.5, rad=0.18)
    ax_top.text(77.5, 22.8, "数据端口连线\n(attr_1→cur_temp)", ha="center", va="center", fontsize=6.8, color="#C0392B")
    ax_top.text(67.4, 15.8, "≤30℃", ha="center", fontsize=6.8, color="#1E8449", fontweight="bold")

    # Legend for Panel (a)
    legend_patches = [
        mpatches.Patch(facecolor="#D6EAF8", edgecolor="#2E86C1", label="SUBFLOW_NODE (复用子流程×6)"),
        mpatches.Patch(facecolor="#E8F8F5", edgecolor="#16A085", label="DEV_NODE (设备能力节点×10)"),
        mpatches.Patch(facecolor="#FEF5E7", edgecolor="#D68910", label="BRANCH (分支)"),
        mpatches.Patch(facecolor="#F4ECF7", edgecolor="#8E44AD", label="AGGREGATE (汇聚)"),
    ]
    ax_top.legend(handles=legend_patches, loc="lower center", bbox_to_anchor=(0.5, -0.02), ncol=4, frameon=False, fontsize=7.8)

    # Panel (b): Execution Timeline & Temperature/Pressure Response with Constraint Threshold
    ax_bot = fig.add_subplot(gs[1])
    t = np.linspace(0, 75, 300)
    # Temperature profile (room 25C -> heat at t=12 to 280C by t=22 -> hold till t=52 -> natural cool to 29C by t=64)
    temp = np.piecewise(
        t,
        [t < 12, (t >= 12) & (t < 22), (t >= 22) & (t < 52), t >= 52],
        [
            lambda x: 25.0 + 0.0 * x,
            lambda x: 25.0 + (280.0 - 25.0) * (1 - np.exp(-0.35 * (x - 12))) / (1 - np.exp(-3.5)),
            lambda x: 280.0 + 0.8 * np.sin(0.5 * (x - 22)),
            lambda x: 25.0 + (280.0 - 25.0) * np.exp(-0.32 * (x - 52)),
        ],
    )
    # Pressure profile (0 MPa -> quick purge spike at t=7 -> pressurize to 1.5 MPa at t=9 -> hold -> vent to 0 MPa at t=64)
    pres = np.piecewise(
        t,
        [t < 7, (t >= 7) & (t < 9), (t >= 9) & (t < 11), (t >= 11) & (t < 64), (t >= 64) & (t < 66), t >= 66],
        [
            lambda x: 0.0 * x,
            lambda x: 0.15 * np.sin(np.pi * (x - 7) / 2.0),
            lambda x: 1.5 * (x - 9) / 2.0,
            lambda x: 1.5 + 0.01 * np.sin(x),
            lambda x: 1.5 * (1 - (x - 64) / 2.0),
            lambda x: 0.0 * x,
        ],
    )

    l1, = ax_bot.plot(t, temp, color="#C0392B", linewidth=2.0, label="反应釜当前温度 attribute_1 (℃)")
    l3 = ax_bot.axhline(350.0, color="#922B21", linestyle=":", linewidth=1.3, label="约束层超温保护阈值 (T > 350℃ → ABORT)")
    l4 = ax_bot.axhline(30.0, color="#27AE60", linestyle="--", linewidth=1.1, label="分支常温判定阈值 (cur_temp ≤ 30℃)")
    ax_bot.set_xlabel("实验执行时间 (min)", fontsize=9.5)
    ax_bot.set_ylabel("反应釜温度 (℃)", fontsize=9.5, color="#C0392B")
    ax_bot.tick_params(axis="y", labelcolor="#C0392B")
    ax_bot.set_ylim(0, 405)
    ax_bot.set_xlim(0, 75)

    ax_p = ax_bot.twinx()
    l2, = ax_p.plot(t, pres, color="#2980B9", linewidth=1.8, linestyle="-.", label="反应釜当前压力 attribute_2 (MPa)")
    ax_p.set_ylabel("反应釜压力 (MPa)", fontsize=9.5, color="#2980B9")
    ax_p.tick_params(axis="y", labelcolor="#2980B9")
    ax_p.set_ylim(-0.1, 2.2)

    # Event markers
    events = [
        (3.5, "①装管&复位", 68),
        (8.0, "②吹扫", 118),
        (10.5, "③加压&配气", 168),
        (15.0, "④启动加热", 228),
        (52.0, "⑤停热冷却", 308),
        (64.0, "⑥常温→开阀泄压", 132),
        (70.5, "⑦放回石英管", 68),
    ]
    for et, elabel, ey in events:
        ax_bot.axvline(et, color="#7F8C8D", linestyle=":", alpha=0.45, linewidth=0.9)
        ax_bot.text(et, ey, elabel, ha="center", va="bottom", fontsize=7.3,
                    bbox=dict(boxstyle="round,pad=0.18", facecolor="white", edgecolor="#BDC3C7", alpha=0.92))

    ax_bot.set_title("(b) 全流程执行事件、反应釜温度/压力响应与约束监督对应时序", fontsize=11, fontweight="bold", pad=28)
    lines = [l1, l2, l3, l4]
    labels = [ln.get_label() for ln in lines]
    ax_bot.legend(lines, labels, loc="upper center", bbox_to_anchor=(0.5, 1.15), ncol=2, frameon=False, fontsize=8.0)
    ax_bot.grid(axis="x", linestyle="--", alpha=0.25)

    plt.savefig(FIG_DIR / "fig7_end2end_case.png", bbox_inches="tight")
    plt.close(fig)


def export_clean_dataset(records, summary):
    import csv, shutil
    EXPORT_DATA_DIR.mkdir(parents=True, exist_ok=True)

    # 1. Exact 2,000 canonical runs (5 models × 4 conditions × 100 tasks)
    canonical = []
    for m in MODELS:
        for c in CONDITIONS:
            rs = [r for (mm, cc, tid), r in sorted(records.items()) if mm == m and cc == c]
            canonical.extend(rs)
    with open(EXPORT_DATA_DIR / "runs_5models_2000.jsonl", "w", encoding="utf-8") as f:
        for r in canonical:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")

    # 2. Structured summary JSON
    (EXPORT_DATA_DIR / "summary_5models_2000.json").write_text(
        json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8"
    )

    # 3. Copy benchmark_100.json
    shutil.copy2(EXP_DIR / "benchmark_100.json", EXPORT_DATA_DIR / "benchmark_100.json")

    # 4. Excel-ready CSV: overall table
    with open(EXPORT_DATA_DIR / "table_overall_5models.csv", "w", encoding="utf-8-sig", newline="") as f:
        w = csv.writer(f)
        w.writerow([
            "模型", "条件", "样本数N", "格式合法率(%)", "模型可执行率(%)", "任务正确率(%)",
            "T5拒绝率(%)", "平均调用次数", "平均修改次数", "平均总Token(k)", "平均有效计费Token(k)",
            "前缀缓存命中率(%)", "平均耗时(s)"
        ])
        for m in MODELS:
            for c in CONDITIONS:
                s = summary["byModelCondition"][m][c]
                w.writerow([
                    MODEL_LABELS[m], c, s["n"],
                    f"{s['schemaValidRate']:.1f}", f"{s['modelExecutableRate']:.1f}", f"{s['taskPassRate']:.1f}",
                    f"{s['negRejectionRate']:.1f}", f"{s['avgLlmCalls']:.2f}", f"{s['avgRevisions']:.2f}",
                    f"{s['avgTotalTokens']/1000:.1f}", f"{s['avgEffectiveTokens']/1000:.1f}",
                    f"{s['cacheHitRate']:.1f}", f"{s['avgElapsedSec']:.2f}"
                ])

    # 5. Excel-ready CSV: category breakdown table
    with open(EXPORT_DATA_DIR / "table_category_5models.csv", "w", encoding="utf-8-sig", newline="") as f:
        w = csv.writer(f)
        w.writerow(["模型", "条件", "T1顺序协同(%)", "T2复杂参数(%)", "T3映射依赖(%)", "T4分支复用(%)", "T5缺失拒绝(%)", "总计(%)"])
        for m in MODELS:
            for c in CONDITIONS:
                bc = summary["byCategory"][m][c]
                s = summary["byModelCondition"][m][c]
                w.writerow([
                    MODEL_LABELS[m], c,
                    f"{bc['T1']['taskPassRate']:.1f}", f"{bc['T2']['taskPassRate']:.1f}",
                    f"{bc['T3']['taskPassRate']:.1f}", f"{bc['T4']['taskPassRate']:.1f}",
                    f"{bc['T5']['taskPassRate']:.1f}", f"{s['taskPassRate']:.1f}"
                ])

    # 6. Excel-ready CSV: residual error categories (by condition, 5-model pooled N=500)
    err_keys = [
        ("能力与设备引用错误", "能力与设备引用"),
        ("结构与拓扑错误", "结构与拓扑"),
        ("控制连接与接口错误", "控制连接与接口"),
        ("变量与属性映射错误", "跨层属性与状态映射"),
        ("遍历与交互仿真错误", "动态路径与状态机仿真"),
        ("任务要求遗漏或语义偏差", "任务语义与参数偏差"),
        ("缺失能力未拒绝(幻觉生成)", "缺失能力幻觉"),
    ]
    with open(EXPORT_DATA_DIR / "table_errors_5models.csv", "w", encoding="utf-8-sig", newline="") as f:
        w = csv.writer(f)
        w.writerow(["错误类别", "P-D受影响比例(%)", "S-D受影响比例(%)", "S-T受影响比例(%)", "S-A受影响比例(%)"])
        for raw_k, label in err_keys:
            row = [label]
            for c in CONDITIONS:
                cnt = sum(summary["byModelCondition"][m][c]["errorCategoryCounts"].get(raw_k, 0) for m in MODELS)
                row.append(f"{100.0 * cnt / (len(MODELS) * 100):.2f}")
            w.writerow(row)

    # 7. Data dictionary README
    readme = (
        "# SmartLab 2.0 五模型（2,000 次运行）实验数据集说明\n\n"
        "本文件夹包含论文第 5 节使用的全部 5 个基础模型 × 4 组实验条件 × 100 项分层任务（共 2,000 次有效实测）原始数据与汇总表。\n\n"
        "- **覆盖模型**：`DeepSeek-Flash`、`DeepSeek-V4-Pro`、`Qwen3.8-Flash`、`HY4-Flash`、`GLM-5.2`（全部统一非长思考模式）\n"
        "- **实验条件**：`P-D`（自然语言直接生成）、`S-D`（结构化直接生成）、`S-T`（结构化+工作流层内拓扑校验循环）、`S-A`（完整智能体生成）\n\n"
        "## 文件清单\n"
        "1. `runs_5models_2000.jsonl`：2,000 次运行的完整原始记录（含每次调用次数、Token/缓存统计、耗时、首稿/终稿校验明细与最终工作流 JSON）。\n"
        "2. `summary_5models_2000.json`：按模型、条件、任务类别、修复演进与错误类型聚合的结构化统计 JSON。\n"
        "3. `table_overall_5models.csv`：对应论文表 4（三层漏斗通过率与构建开销总表，UTF-8-SIG 可用 Excel 直接打开）。\n"
        "4. `table_category_5models.csv`：对应论文表 5（T1–T5 分类任务正确率明细）。\n"
        "5. `table_errors_5models.csv`：对应论文图 5(a)（各条件下每类错误受影响工作流占比）。\n"
        "6. `benchmark_100.json`：100 项分层实验需求及机器可判定验收清单。\n"
    )
    (EXPORT_DATA_DIR / "README.md").write_text(readme, encoding="utf-8")
    print(f"Exported clean 5-model dataset ({len(canonical)} runs) -> {EXPORT_DATA_DIR}")


def main():
    records, errors = load_runs()
    print(f"Loaded valid records: {len(records)}, runtime error lines: {len(errors)}")
    summary = compute_stats(records)
    STATS_PATH.write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"Saved stats to {STATS_PATH}")
    if _override and not _export_override:
        # 导出目录是论文正在使用的数据集，未显式指定 SMARTLAB_EXPORT_DIR 时不覆盖
        print(f"SMARTLAB_RESULTS 已设置且未指定 SMARTLAB_EXPORT_DIR，跳过导出到 {EXPORT_DATA_DIR}")
    else:
        export_clean_dataset(records, summary)

    # Pretty print table
    print("\n=== SUMMARY TABLE (5 MODELS, ALL 100 TASKS) ===")
    print(f"{'Model':<16} {'Cond':<5} {'N':>4} {'Schema%':>8} {'Exec%':>8} {'Pass%':>8} {'T5Rej%':>8} {'Calls':>6} {'Rev':>5} {'Tok(k)':>7} {'Eff(k)':>7} {'Time(s)':>8}")
    for m in MODELS:
        for c in CONDITIONS:
            s = summary["byModelCondition"].get(m, {}).get(c)
            if not s:
                continue
            print(
                f"{m:<16} {c:<5} {s['n']:>4} {s['schemaValidRate']:>8.1f} {s['modelExecutableRate']:>8.1f} "
                f"{s['taskPassRate']:>8.1f} {s['negRejectionRate']:>8.1f} {s['avgLlmCalls']:>6.2f} "
                f"{s['avgRevisions']:>5.2f} {s['avgTotalTokens']/1000:>7.1f} {s['avgEffectiveTokens']/1000:>7.1f} {s['avgElapsedSec']:>8.2f}"
            )


if __name__ == "__main__":
    main()
