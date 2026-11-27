r"""
五模型经典三图版（严格对齐用户上传的三张原版结构图 + 低饱和 Nature 配色，600 DPI PNG / PDF / SVG）
输出目录：d:\360MoveData\Users\22960\Desktop\论文修改\五模型经典版配图
  - classic_fig4_funnel.png    : 五模型三层漏斗通过率（P-D / S-D / S-T / S-A，上 3 下 2 布局）
  - classic_fig5_error_cat.png : (a) 智能体 S-A 初稿与终稿错误类型频次对比（500 次运行合计）；
                                 (b) 不同任务类别下四组条件的任务正确率（五模型均值）
  - classic_fig6_overhead.png  : (a) 五模型平均生成耗时与模型调用次数；
                                 (b) 五模型平均总 Token 消耗与对应任务正确率
"""
import json
from pathlib import Path

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np

plt.rcParams["font.sans-serif"] = ["Microsoft YaHei", "SimHei", "DejaVu Sans"]
plt.rcParams["axes.unicode_minus"] = False
plt.rcParams["figure.dpi"] = 300
plt.rcParams["savefig.dpi"] = 600
plt.rcParams["pdf.fonttype"] = 42
plt.rcParams["ps.fonttype"] = 42
plt.rcParams["axes.linewidth"] = 0.8
plt.rcParams["xtick.color"] = "#222222"
plt.rcParams["ytick.color"] = "#222222"
plt.rcParams["text.color"] = "#1A1A1A"

EXP_DIR = Path(__file__).resolve().parent
STATS_PATH = EXP_DIR / "results" / "summary_runs_v2.json"
OUT_DIR = Path(r"d:\360MoveData\Users\22960\Desktop\论文修改\五模型经典版配图")
OUT_DIR.mkdir(parents=True, exist_ok=True)

MODELS = ["deepseek-flash", "deepseek-v4-pro", "qwen3.8-flash", "hy4-flash", "glm-5.2"]
MODEL_LABELS = {
    "deepseek-flash": "DeepSeek-Flash",
    "deepseek-v4-pro": "DeepSeek-V4-Pro",
    "qwen3.8-flash": "Qwen3.8-Flash",
    "hy4-flash": "HY4-Flash",
    "glm-5.2": "GLM-5.2",
}
CONDITIONS = ["P-D", "S-D", "S-T", "S-A"]
CATEGORIES = ["T1", "T2", "T3", "T4", "T5"]
CAT_LABELS = {
    "T1": "T1 顺序协同",
    "T2": "T2 复杂参数",
    "T3": "T3 映射依赖",
    "T4": "T4 分支汇聚复用",
    "T5": "T5 缺失拒绝",
}

# 用户指定的 Nature 低饱和五色板
PAL = {
    "plum":  "#66587C",
    "teal":  "#63A0A3",
    "rose":  "#E0869B",
    "sage":  "#A5BCB0",
    "stone": "#C8C8BE",
}
MODEL_COLORS = [PAL["plum"], PAL["teal"], PAL["rose"], PAL["sage"], PAL["stone"]]
COND_COLORS = [PAL["stone"], PAL["rose"], PAL["teal"], PAL["plum"]]


def save_fig(fig, stem: str):
    fig.savefig(OUT_DIR / f"{stem}.png", dpi=600, bbox_inches="tight", facecolor="white")
    fig.savefig(OUT_DIR / f"{stem}.pdf", bbox_inches="tight", facecolor="white")
    fig.savefig(OUT_DIR / f"{stem}.svg", bbox_inches="tight", facecolor="white")
    plt.close(fig)
    print(f"Saved {stem} -> {OUT_DIR}")


def style_ax(ax, grid_axis="y"):
    ax.spines["top"].set_visible(False)
    ax.spines["right"].set_visible(False)
    ax.spines["left"].set_color("#333333")
    ax.spines["bottom"].set_color("#333333")
    ax.grid(axis=grid_axis, color="#E6E6E2", linestyle="--", linewidth=0.7, zorder=0)
    ax.set_axisbelow(True)


# =============================================================================
# 图 1：五模型三层漏斗柱状图（严格对齐用户上传图一结构）
# =============================================================================
def plot_classic_fig4(summary):
    fig = plt.figure(figsize=(13.6, 6.8), facecolor="white")
    gs = fig.add_gridspec(2, 6, hspace=0.38, wspace=0.45, top=0.88, bottom=0.08, left=0.06, right=0.98)
    slots = [gs[0, 0:2], gs[0, 2:4], gs[0, 4:6], gs[1, 1:3], gs[1, 3:5]]

    funnel_specs = [
        ("schemaValidRate",     "格式合法率 (Schema Valid)",     PAL["stone"]),
        ("modelExecutableRate", "模型可执行率 (Model Executable)", PAL["teal"]),
        ("taskPassRate",        "任务正确率 (Task Pass)",        PAL["plum"]),
    ]
    x = np.arange(len(CONDITIONS))
    w = 0.255
    offsets = [-w, 0.0, w]

    leg_h = None
    for idx, (m, slot) in enumerate(zip(MODELS, slots)):
        ax = fig.add_subplot(slot)
        mc = summary["byModelCondition"][m]
        for k, (mkey, lbl, col) in enumerate(funnel_specs):
            vals = [mc[c][mkey] for c in CONDITIONS]
            bars = ax.bar(x + offsets[k], vals, width=w * 0.92, color=col,
                          edgecolor="white", linewidth=0.5, label=lbl, zorder=3)
            for b, v in zip(bars, vals):
                y_off = 5.0 if (k == 1 and v >= 95) else 1.5
                ax.text(
                    b.get_x() + b.get_width() / 2, v + y_off, f"{v:.0f}%",
                    ha="center", va="bottom",
                    fontsize=6.3 if k < 2 else 6.7,
                    fontweight="bold" if k == 2 else "normal",
                    color=PAL["plum"] if k == 2 else "#333333",
                )
        if leg_h is None:
            leg_h = ax.get_legend_handles_labels()
        ax.set_title(MODEL_LABELS[m], fontsize=10.8, fontweight="bold", pad=10)
        ax.set_xticks(x)
        ax.set_xticklabels(CONDITIONS, fontsize=8.8)
        ax.set_ylim(0, 114)
        ax.set_yticks([0, 20, 40, 60, 80, 100])
        if idx in (0, 3):
            ax.set_ylabel("通过率 (%)", fontsize=9.5)
        style_ax(ax, "y")

    fig.legend(leg_h[0], leg_h[1], loc="upper center", bbox_to_anchor=(0.52, 0.975),
               ncol=3, frameon=False, fontsize=9.2, columnspacing=2.0)
    save_fig(fig, "classic_fig4_funnel")


# =============================================================================
# 图 2：(a) 智能体初稿与最终候选错误类型对比（5 模型 500 次运行合计）
#       (b) 不同任务类别下四组条件的任务正确率（五模型均值）
# =============================================================================
def plot_classic_fig5(summary):
    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.6, 5.2), facecolor="white")
    fig.subplots_adjust(wspace=0.25)

    # --- Panel (a): S-A First vs Final Error Counts (Pooled across 5 models = 500 runs) ---
    err_specs = [
        ("能力与设备引用错误",     "能力引用"),
        ("参数配置错误",           "参数配置"),
        ("变量与属性映射错误",     "属性/状态映射"),
        ("控制连接与接口错误",     "控制接口连接"),
        ("数据端口连接错误",       "数据端口连接"),
        ("结构与拓扑错误",         "结构与拓扑"),
        ("遍历与交互仿真错误",     "路径仿真"),
        ("任务要求遗漏或语义偏差", "任务语义遗漏"),
    ]
    y = np.arange(len(err_specs))
    bh = 0.36
    first_cnts = [sum(summary["agentRepair"][m]["firstErrorCounts"].get(k, 0) for m in MODELS) for k, _ in err_specs]
    final_cnts = [sum(summary["agentRepair"][m]["finalErrorCounts"].get(k, 0) for m in MODELS) for k, _ in err_specs]

    b1 = ax1.barh(y - bh / 2, first_cnts, height=bh, color=PAL["rose"], edgecolor="white", linewidth=0.5, label="S-A 首稿", zorder=3)
    b2 = ax1.barh(y + bh / 2, final_cnts, height=bh, color=PAL["plum"], edgecolor="white", linewidth=0.5, label="S-A 终稿", zorder=3)

    for b, v in zip(b1, first_cnts):
        if v > 0:
            ax1.text(v + 1.2, b.get_y() + b.get_height() / 2, str(v), va="center", ha="left", fontsize=8.3, color="#222222")
    for b, v in zip(b2, final_cnts):
        if v > 0:
            ax1.text(v + 1.2, b.get_y() + b.get_height() / 2, str(v), va="center", ha="left", fontsize=8.3, fontweight="bold", color=PAL["plum"])

    ax1.set_yticks(y)
    ax1.set_yticklabels([lbl for _, lbl in err_specs], fontsize=9.0)
    ax1.invert_yaxis()
    ax1.set_xlabel("错误出现次数（S-A 五模型共 500 次运行合计）", fontsize=9.2)
    ax1.set_title("(a) 智能体初稿与最终候选错误类型对比", fontsize=10.6, fontweight="bold", pad=10)
    ax1.set_xlim(0, max(first_cnts) * 1.18)
    style_ax(ax1, "x")
    ax1.legend(loc="upper right", frameon=False, fontsize=8.8)

    # --- Panel (b): Task Accuracy by Category across 4 Conditions (5-Model Average) ---
    x = np.arange(len(CATEGORIES))
    w = 0.19
    offsets = [-1.5 * w, -0.5 * w, 0.5 * w, 1.5 * w]
    for idx, c in enumerate(CONDITIONS):
        vals = [float(np.mean([summary["byCategory"][m][c][cat]["taskPassRate"] for m in MODELS])) for cat in CATEGORIES]
        bars = ax2.bar(x + offsets[idx], vals, width=w * 0.92, color=COND_COLORS[idx],
                       edgecolor="white", linewidth=0.5, label=c, zorder=3)
        for b, v in zip(bars, vals):
            # Subtle vertical stagger when adjacent bars are both near 100%
            y_off = 5.0 if (idx == 2 and v >= 92) else 1.5
            lbl_txt = f"{v:.0f}" if abs(v - round(v)) < 0.05 else f"{v:.1f}"
            ax2.text(
                b.get_x() + b.get_width() / 2, v + y_off, lbl_txt,
                ha="center", va="bottom",
                fontsize=6.8 if idx < 3 else 7.1,
                fontweight="bold" if idx == 3 else "normal",
                color=PAL["plum"] if idx == 3 else "#333333",
            )

    ax2.set_xticks(x)
    ax2.set_xticklabels([CAT_LABELS[k] for k in CATEGORIES], fontsize=8.5, rotation=18, ha="right")
    ax2.set_ylabel("任务正确率 (%)", fontsize=9.5)
    ax2.set_title("(b) 不同任务类别下四组条件的任务正确率（五模型均值）", fontsize=10.6, fontweight="bold", pad=10)
    ax2.set_ylim(0, 118)
    ax2.set_yticks([0, 20, 40, 60, 80, 100])
    style_ax(ax2, "y")
    ax2.legend(loc="upper center", bbox_to_anchor=(0.5, 1.00), ncol=4, frameon=False, fontsize=8.8)

    save_fig(fig, "classic_fig5_error_cat")


# =============================================================================
# 图 3：(a) 五模型平均生成耗时与模型调用次数；
#       (b) 五模型平均总 Token 消耗及对应任务正确率（严格对齐用户上传图三结构）
# =============================================================================
def plot_classic_fig6(summary):
    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(14.6, 5.8), facecolor="white")
    fig.subplots_adjust(wspace=0.18, top=0.83)

    x = np.arange(len(CONDITIONS))
    w = 0.165
    offsets = np.linspace(-2 * w, 2 * w, len(MODELS))

    # --- Panel (a): Mean Latency (s) + LLM Calls ---
    for idx, m in enumerate(MODELS):
        col = MODEL_COLORS[idx]
        times = [summary["byModelCondition"][m][c]["avgElapsedSec"] for c in CONDITIONS]
        calls = [summary["byModelCondition"][m][c]["avgLlmCalls"] for c in CONDITIONS]
        bars = ax1.bar(x + offsets[idx], times, width=w * 0.88, color=col,
                       edgecolor="white", linewidth=0.5, label=MODEL_LABELS[m], zorder=3)
        for b, t_val, c_val in zip(bars, times, calls):
            ax1.text(
                b.get_x() + b.get_width() / 2, t_val + 2.2,
                f"{t_val:.1f}s ({c_val:.1f}次)",
                ha="center", va="bottom", fontsize=6.7, color="#222222",
                rotation=90,
            )

    ax1.set_xticks(x)
    ax1.set_xticklabels(CONDITIONS, fontsize=9.5, fontweight="bold")
    ax1.set_ylabel("平均生成耗时 (s)", fontsize=9.8)
    ax1.set_title("(a) 五款模型平均生成耗时与模型调用次数", fontsize=11.0, fontweight="bold", pad=12)
    ax1.set_ylim(0, 56)
    style_ax(ax1, "y")

    # --- Panel (b): Mean Total Tokens (k) + Task Pass Rate (%) ---
    for idx, m in enumerate(MODELS):
        col = MODEL_COLORS[idx]
        toks = [summary["byModelCondition"][m][c]["avgTotalTokens"] / 1000.0 for c in CONDITIONS]
        passes = [summary["byModelCondition"][m][c]["taskPassRate"] for c in CONDITIONS]
        bars = ax2.bar(x + offsets[idx], toks, width=w * 0.88, color=col,
                       edgecolor="white", linewidth=0.5, label=MODEL_LABELS[m], zorder=3)
        for ci, (b, tk_val, ps_val) in enumerate(zip(bars, toks, passes)):
            ax2.text(
                b.get_x() + b.get_width() / 2, tk_val + 1.2,
                f"{tk_val:.1f}k ({ps_val:.0f}%)",
                ha="center", va="bottom", fontsize=6.7,
                fontweight="bold" if ci == 3 else "normal",
                color=PAL["plum"] if (ci == 3 and ps_val >= 99) else "#222222",
                rotation=90,
            )

    ax2.set_xticks(x)
    ax2.set_xticklabels(CONDITIONS, fontsize=9.5, fontweight="bold")
    ax2.set_ylabel("平均总 Token 消耗 (k tokens / 任务)", fontsize=9.8)
    ax2.set_title("(b) 五款模型平均总 Token 消耗及对应任务正确率", fontsize=11.0, fontweight="bold", pad=12)
    ax2.set_ylim(0, 108)
    style_ax(ax2, "y")

    handles, labels = ax1.get_legend_handles_labels()
    fig.legend(handles, labels, loc="upper center", bbox_to_anchor=(0.51, 0.985),
               ncol=5, frameon=False, fontsize=9.0, columnspacing=1.5, handlelength=1.5)

    save_fig(fig, "classic_fig6_overhead")


def main():
    summary = json.loads(STATS_PATH.read_text(encoding="utf-8"))
    plot_classic_fig4(summary)
    plot_classic_fig5(summary)
    plot_classic_fig6(summary)
    print("All 3 classic 5-model figures generated successfully!")


if __name__ == "__main__":
    main()
