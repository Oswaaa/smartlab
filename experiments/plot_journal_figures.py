r"""
SmartLab 2.0 最终定稿 5 张顶刊配图生成器（fig4 ~ fig8，600 DPI PNG / PDF / SVG）
严格采用用户指定参考图（Nature 多面板科研图）同源低饱和配色体系：
  - 五色核心板：深梅紫 #66587C、灰青 #63A0A3、烟粉 #E0869B、灰绿 #A5BCB0、暖石 #C8C8BE
  - 韦恩三色板：梅红 #A85E80、桃粉 #F4AAA2、灰绿 #A5BCB0
  - 图 4：五模型总体实验概览（上 3 下 2 三层漏斗分组柱状图：格式合法 / 模型可执行 / 任务正确）
  - 图 5：(a) 五模型首稿错误共现韦恩图（格式拓扑 A / 跨层资源 B / 仿真语义 C）+ (b) S-A 首稿 vs 终稿错误频次消除横向柱图
  - 图 6：(a) 点+虚线多轮修正收敛曲线（S-A 五模型 vs S-T 均值天花板）+ (b) 五模型 × 四条件 × T1–T5 热力图矩阵
  - 图 7：严格复刻参考图 b 的三联多指标构建开销图（交互次数 / Token 构成 / 双纵轴比率与耗时 + T1–T5 散点误差棒）
  - 图 8：T4-25 端到端 20 节点全流程拓扑与温压/约束监督双纵轴时序图
"""
import json
from collections import Counter, defaultdict
from pathlib import Path

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import matplotlib.patches as mpatches
from matplotlib.colors import LinearSegmentedColormap
import numpy as np

# =============================================================================
# 1. 全局排版与参考图精确同源色板
# =============================================================================
plt.rcParams["font.sans-serif"] = ["Microsoft YaHei", "SimHei", "DejaVu Sans"]
plt.rcParams["axes.unicode_minus"] = False
plt.rcParams["figure.dpi"] = 300
plt.rcParams["savefig.dpi"] = 600
plt.rcParams["pdf.fonttype"] = 42
plt.rcParams["ps.fonttype"] = 42
plt.rcParams["axes.linewidth"] = 0.8
plt.rcParams["xtick.major.width"] = 0.75
plt.rcParams["ytick.major.width"] = 0.75
plt.rcParams["xtick.major.size"] = 3.0
plt.rcParams["ytick.major.size"] = 3.0
plt.rcParams["xtick.color"] = "#222222"
plt.rcParams["ytick.color"] = "#222222"
plt.rcParams["text.color"] = "#1A1A1A"

EXP_DIR = Path(__file__).resolve().parent
DATA_DIR = Path(r"d:\360MoveData\Users\22960\Desktop\论文修改\实验数据\五模型2000次_v2定稿")
RUNS_5M_PATH = DATA_DIR / "runs_5models_2000.jsonl"
STATS_PATH = EXP_DIR / "results" / "summary_runs_v2.json"
OUT_DIRS = [
    Path(r"d:\360MoveData\Users\22960\Desktop\论文修改\顶刊风格配图"),
    DATA_DIR / "顶刊风格配图",
    EXP_DIR / "figures_journal",
]
for d in OUT_DIRS:
    d.mkdir(parents=True, exist_ok=True)

MODELS = ["deepseek-flash", "deepseek-v4-pro", "qwen3.8-flash", "hy4-flash", "glm-5.2"]
MODEL_LABELS = {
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
CONDITIONS = ["P-D", "S-D", "S-T", "S-A"]
CATEGORIES = ["T1", "T2", "T3", "T4", "T5"]
CAT_SHORT = {
    "T1": "T1\n顺序协同\n(n=25)",
    "T2": "T2\n复杂参数\n(n=20)",
    "T3": "T3\n映射依赖\n(n=20)",
    "T4": "T4\n分支复用\n(n=25)",
    "T5": "T5\n缺失拒绝\n(n=10)",
}

# 严格采样自用户上传参考图
PAL = {
    "plum":  "#66587C",   # 深梅紫 (主色)
    "teal":  "#63A0A3",   # 灰青
    "rose":  "#E0869B",   # 烟粉
    "sage":  "#A5BCB0",   # 灰绿
    "stone": "#C8C8BE",   # 暖石灰
    # 韦恩三色 (参考图 a)
    "berry": "#A85E80",   # 梅红 (圆 A)
    "peach": "#F4AAA2",   # 桃粉 (圆 B)
    "mint":  "#A5BCB0",   # 灰绿 (圆 C)
}

MODEL_COLORS = {
    "deepseek-flash":  PAL["plum"],
    "deepseek-v4-pro": PAL["teal"],
    "qwen3.8-flash":   PAL["rose"],
    "hy4-flash":       PAL["sage"],
    "glm-5.2":         PAL["stone"],
}
MODEL_MARKERS = {
    "deepseek-flash":  "o",
    "deepseek-v4-pro": "s",
    "qwen3.8-flash":   "D",
    "hy4-flash":       "^",
    "glm-5.2":         "P",
}

# 同源青灰→深梅紫热力图色阶（与参考图五色板高度和谐）
NATURE_HEATMAP_CMAP = LinearSegmentedColormap.from_list(
    "nature_teal_plum",
    ["#F7F7F5", "#DCE8E7", "#8ABBB9", "#63A0A3", "#66587C"],
)


def load_2000_runs():
    rows = []
    with open(RUNS_5M_PATH, "r", encoding="utf-8") as f:
        for line in f:
            if line.strip():
                rows.append(json.loads(line))
    return rows


def save_fig(fig, stem: str):
    for d in OUT_DIRS:
        fig.savefig(d / f"{stem}.png", dpi=600, bbox_inches="tight", facecolor="white")
        fig.savefig(d / f"{stem}.pdf", bbox_inches="tight", facecolor="white")
        fig.savefig(d / f"{stem}.svg", bbox_inches="tight", facecolor="white")
    plt.close(fig)
    print(f"Saved {stem} (.png/.pdf/.svg) -> {OUT_DIRS[0]}")


def style_l_axes(ax, right_spine=False, grid_y=False):
    ax.spines["top"].set_visible(False)
    ax.spines["right"].set_visible(right_spine)
    ax.spines["left"].set_color("#333333")
    ax.spines["bottom"].set_color("#333333")
    if right_spine:
        ax.spines["right"].set_color("#333333")
    if grid_y:
        ax.grid(axis="y", color="#EAEAE6", linestyle="--", linewidth=0.7, zorder=0)
        ax.set_axisbelow(True)
    else:
        ax.grid(False)


def style_box_axes(ax):
    for sp in ax.spines.values():
        sp.set_visible(True)
        sp.set_color("#444444")
        sp.set_linewidth(0.75)
    ax.grid(False)


def add_panel_letter(ax, letter, x=-0.16, y=1.03):
    ax.text(x, y, letter, transform=ax.transAxes, fontsize=15.5, fontweight="bold",
            color="#111111", va="bottom", ha="left")


# =============================================================================
# 图 4：五模型总体实验概览（用户图一形式：5 子图上 3 下 2，三层漏斗柱状图，Nature 配色）
# =============================================================================
def plot_fig4_overview(summary):
    fig = plt.figure(figsize=(13.6, 6.8), facecolor="white")
    # 6-column gridspec: Top row uses (0:2), (2:4), (4:6); Bottom row centered uses (1:3), (3:5)
    gs = fig.add_gridspec(2, 6, hspace=0.38, wspace=0.45, top=0.88, bottom=0.08, left=0.06, right=0.98)
    slots = [
        gs[0, 0:2], gs[0, 2:4], gs[0, 4:6],
        gs[1, 1:3], gs[1, 3:5],
    ]
    panel_tags = ["a", "b", "c", "d", "e"]

    funnel_specs = [
        ("schemaValidRate",     "格式合法率 (Schema Valid)",     PAL["stone"]),
        ("modelExecutableRate", "模型可执行率 (Model Executable)", PAL["teal"]),
        ("taskPassRate",        "任务正确率 (Task Pass)",        PAL["plum"]),
    ]

    x = np.arange(len(CONDITIONS))
    w = 0.255
    offsets = [-w, 0.0, w]

    legend_handles = None
    for idx, (m, slot) in enumerate(zip(MODELS, slots)):
        ax = fig.add_subplot(slot)
        mc = summary["byModelCondition"][m]
        for k, (metric_key, lbl, col) in enumerate(funnel_specs):
            vals = [mc[c][metric_key] for c in CONDITIONS]
            bars = ax.bar(
                x + offsets[k], vals, width=w * 0.92,
                color=col, edgecolor="white", linewidth=0.5, label=lbl, zorder=3,
            )
            for b, v in zip(bars, vals):
                is_pass = (k == 2)
                y_off = 5.0 if (k == 1 and v >= 95) else 1.5
                ax.text(
                    b.get_x() + b.get_width() / 2, v + y_off, f"{v:.0f}%",
                    ha="center", va="bottom",
                    fontsize=6.2 if not is_pass else 6.6,
                    fontweight="bold" if is_pass else "normal",
                    color=PAL["plum"] if is_pass else "#444444",
                )
        if legend_handles is None:
            legend_handles = ax.get_legend_handles_labels()

        ax.set_title(MODEL_LABELS[m], fontsize=10.5, fontweight="bold", pad=10, color="#1A1A1A")
        ax.text(-0.14, 1.05, panel_tags[idx], transform=ax.transAxes, fontsize=13.5,
                fontweight="bold", color="#111111", va="bottom", ha="left")
        ax.set_xticks(x)
        ax.set_xticklabels(CONDITIONS, fontsize=8.8, fontweight="bold")
        ax.set_ylim(0, 114)
        ax.set_yticks([0, 20, 40, 60, 80, 100])
        if idx in (0, 3):
            ax.set_ylabel("通过率 (%)", fontsize=9.5, color="#1A1A1A")
        style_l_axes(ax, grid_y=True)

    fig.legend(
        legend_handles[0], legend_handles[1],
        loc="upper center", bbox_to_anchor=(0.52, 0.975),
        ncol=3, frameon=False, fontsize=9.2, columnspacing=2.0, handlelength=1.6,
    )
    save_fig(fig, "fig4_funnel_accuracy")


# =============================================================================
# 图 5：(a) 五模型失败首稿三类错误共现韦恩图（严格复刻参考图 a 梅红/桃粉/灰绿配色与构图）；
#       (b) 智能体 S-A 首稿 vs 终稿错误类型频次对比横向柱图（复刻参考图 c/d 全框 + 45°标签 + 散点）
# =============================================================================
def _classify_3sets(ev):
    ecs = set(ev.get("errorCategories") or [])
    a = (not ev.get("schemaValid")) or bool(ecs & {"结构与拓扑错误", "控制连接与接口错误", "数据端口连接错误"})
    b = bool(ecs & {"能力与设备引用错误", "参数配置错误", "变量与属性映射错误"})
    c = bool(ecs & {"遍历与交互仿真错误", "任务要求遗漏或语义偏差", "缺失能力未拒绝(幻觉生成)", "错误拒绝或无有效输出"})
    return (int(a), int(b), int(c))


def plot_fig5_venn_and_repair(summary, runs):
    fig = plt.figure(figsize=(14.4, 6.4), facecolor="white")
    gs = fig.add_gridspec(1, 2, width_ratios=[1.38, 1.0], wspace=0.28)

    # --- Panel (a): 5-Model Co-occurrence Venn Diagrams (Top 3, Bottom 2 centered) ---
    gs_v = gs[0].subgridspec(2, 6, wspace=0.15, hspace=0.34)
    v_slots = [gs_v[0, 0:2], gs_v[0, 2:4], gs_v[0, 4:6], gs_v[1, 1:3], gs_v[1, 3:5]]

    # 3 classic balanced overlapping circles echoing Reference Image a
    # A (left-top, Berry): 格式与拓扑; B (right-top, Peach): 跨层资源与映射; C (bottom, Sage): 仿真与语义
    cA, rA = (-0.42, 0.22), 0.72
    cB, rB = (0.42,  0.22), 0.72
    cC, rC = (0.00, -0.44), 0.72

    # Exact text anchor inside each of the 7 Venn regions
    region_pos = {
        (1, 0, 0): (-0.70,  0.34),  # A only
        (0, 1, 0): ( 0.70,  0.34),  # B only
        (0, 0, 1): ( 0.00, -0.82),  # C only
        (1, 1, 0): ( 0.00,  0.48),  # A & B
        (1, 0, 1): (-0.36, -0.22),  # A & C
        (0, 1, 1): ( 0.36, -0.22),  # B & C
        (1, 1, 1): ( 0.00,  0.03),  # A & B & C
    }

    for idx, (m, slot) in enumerate(zip(MODELS, v_slots)):
        ax = fig.add_subplot(slot)
        ax.set_aspect("equal")
        ax.set_xlim(-1.42, 1.42)
        ax.set_ylim(-1.42, 1.24)
        ax.axis("off")

        if idx == 0:
            add_panel_letter(ax, "a", x=-0.16, y=1.08)

        cnt = Counter()
        for r in runs:
            if r["model"] != m:
                continue
            ev = r["firstEval"] if r["condition"] in ("S-T", "S-A") else r["finalEval"]
            if not ev["taskPass"]:
                cnt[_classify_3sets(ev)] += 1
        tot = max(1, sum(cnt.values()))

        ax.add_patch(mpatches.Circle(cA, rA, facecolor=PAL["berry"], alpha=0.80, edgecolor="none", zorder=1))
        ax.add_patch(mpatches.Circle(cB, rB, facecolor=PAL["peach"], alpha=0.72, edgecolor="none", zorder=2))
        ax.add_patch(mpatches.Circle(cC, rC, facecolor=PAL["mint"],  alpha=0.76, edgecolor="none", zorder=3))

        ax.set_title(f"{MODEL_LABELS[m]} (n={tot})", fontsize=9.2, fontweight="bold", pad=2, color="#1A1A1A")

        # Outer set labels matching Ref a's clean corner annotations
        ax.text(-1.32, 0.98, "格式/拓扑", fontsize=7.3, color="#1A1A1A", ha="left", va="center")
        ax.text( 1.32, 0.98, "资源/映射", fontsize=7.3, color="#1A1A1A", ha="right", va="center")
        ax.text( 0.00,-1.30, "仿真/语义", fontsize=7.3, color="#1A1A1A", ha="center", va="center")

        for reg_key, (rx, ry) in region_pos.items():
            pct = 100.0 * cnt[reg_key] / tot
            txt = "0%" if cnt[reg_key] == 0 else f"{pct:.1f}%"
            is_big = (pct >= 20.0)
            col_txt = "white" if (reg_key == (1, 0, 0) and pct > 0) else "#1A1A1A"
            ax.text(
                rx, ry, txt, ha="center", va="center",
                fontsize=7.3 if is_big else 6.6,
                fontweight="bold" if is_big else "normal",
                color=col_txt, zorder=5,
            )

    # --- Panel (b): S-A First Draft vs Final Draft Error Frequency (Horizontal Grouped Bars, Ref c/d style) ---
    ax_b = fig.add_subplot(gs[1])
    add_panel_letter(ax_b, "b", x=-0.22, y=1.02)

    err_specs = [
        ("能力与设备引用错误",     "能力设备引用"),
        ("数据端口连接错误",       "数据端口连接"),
        ("结构与拓扑错误",         "结构与拓扑"),
        ("遍历与交互仿真错误",     "动态路径仿真"),
        ("变量与属性映射错误",     "跨层属性映射"),
        ("控制连接与接口错误",     "控制接口连接"),
        ("参数配置错误",           "参数配置错误"),
        ("任务要求遗漏或语义偏差", "任务语义偏差"),
    ]
    y_pos = np.arange(len(err_specs))
    bh = 0.34

    # Compute real counts per model for S-A First Draft vs Final Draft
    first_means, first_sems, first_pts_all, first_sums = [], [], [], []
    final_means, final_sems, final_pts_all, final_sums = [], [], [], []
    for raw_k, _ in err_specs:
        f_pts = [float(summary["agentRepair"][m]["firstErrorCounts"].get(raw_k, 0)) for m in MODELS]
        e_pts = [float(summary["agentRepair"][m]["finalErrorCounts"].get(raw_k, 0)) for m in MODELS]
        first_means.append(float(np.mean(f_pts)))
        first_sems.append(float(np.std(f_pts, ddof=1) / np.sqrt(len(f_pts))))
        first_pts_all.append(f_pts)
        first_sums.append(int(sum(f_pts)))

        final_means.append(float(np.mean(e_pts)))
        final_sems.append(float(np.std(e_pts, ddof=1) / np.sqrt(len(e_pts))))
        final_pts_all.append(e_pts)
        final_sums.append(int(sum(e_pts)))

    # Top bar: First Draft (Dusty Rose #E0869B); Bottom bar: Final Draft (Deep Plum #66587C)
    ax_b.barh(y_pos + bh / 2, first_means, height=bh * 0.88, color=PAL["rose"], edgecolor="none",
              label="S-A 首稿 (校验前)", zorder=2)
    ax_b.barh(y_pos - bh / 2, final_means, height=bh * 0.88, color=PAL["plum"], edgecolor="none",
              label="S-A 终稿 (修正后)", zorder=2)

    for yi, fm, fse, fpts, fsum, em, ese, epts, esum in zip(
        y_pos, first_means, first_sems, first_pts_all, first_sums,
        final_means, final_sems, final_pts_all, final_sums
    ):
        if fse > 0.08:
            ax_b.errorbar(fm, yi + bh / 2, xerr=[[min(fse, fm)], [fse]], fmt="none",
                          ecolor="#222222", elinewidth=0.9, capsize=2.0, capthick=0.8, zorder=4)
        ax_b.scatter(fpts, [yi + bh / 2] * len(fpts), s=13, facecolor=PAL["rose"],
                     edgecolor="#222222", linewidth=0.65, zorder=5)

        if ese > 0.05:
            ax_b.errorbar(em, yi - bh / 2, xerr=[[min(ese, em)], [ese]], fmt="none",
                          ecolor="#222222", elinewidth=0.9, capsize=2.0, capthick=0.8, zorder=4)
        if esum > 0:
            ax_b.scatter(epts, [yi - bh / 2] * len(epts), s=13, facecolor=PAL["plum"],
                         edgecolor="#222222", linewidth=0.65, zorder=5)

        # Clean summary count annotation on right edge: "合计 85→0"
        right_x = max(max(fpts), fm + fse) + 1.4
        col_tag = PAL["teal"] if esum == 0 else PAL["plum"]
        ax_b.text(right_x, yi, f"合计 {fsum} → {esum}", va="center", ha="left",
                  fontsize=7.3, fontweight="bold", color=col_tag)

    ax_b.set_yticks(y_pos)
    ax_b.set_yticklabels([lbl for _, lbl in err_specs], fontsize=8.6, rotation=32, ha="right", va="center")
    ax_b.set_xlabel("单模型错误任务频次（均值 ±SEM，散点为 5 模型实测）", fontsize=8.8, color="#1A1A1A")
    max_data_x = max(max(pts) for pts in first_pts_all) if first_pts_all else 25.0
    ax_b.set_xlim(-1.5, max(28.5, max_data_x * 1.28))
    style_box_axes(ax_b)
    ax_b.legend(loc="lower right", frameon=True, facecolor="white", edgecolor="none",
                framealpha=0.95, fontsize=8.2)

    fig.text(0.28, 0.01, "左图：每模型全部 4 组条件 400 份初始候选草稿中的失败样本错误共现分布（n 为失败首稿数）",
             fontsize=7.8, color="#555555", ha="center")

    save_fig(fig, "fig5_error_repair")


# =============================================================================
# 图 6：(a) 点 + 虚线多轮修正收敛图（用户指定图二风格，S-A 五模型 + S-T 均值基线）；
#       (b) 五模型 × 四条件 × T1–T5 热力图矩阵（同源青灰→深梅紫配色）
# =============================================================================
def plot_fig6_refinement_and_heatmap(summary, runs):
    fig = plt.figure(figsize=(14.2, 6.2), facecolor="white")
    gs = fig.add_gridspec(1, 2, width_ratios=[1.05, 1.35], wspace=0.28)

    # --- Panel (a): Dot + Dashed-Line Refinement Curve (User Image 2 Style + Nature 5 Colors!) ---
    ax1 = fig.add_subplot(gs[0])
    add_panel_letter(ax1, "a", x=-0.13, y=1.03)

    x_rounds = np.array([0, 1, 2, 3])
    x_labels = ["首稿\n(Rev 0)", "第 1 轮修正\n(Rev 1)", "第 2 轮修正\n(Rev 2)", "终稿\n(Rev 3+)"]

    def get_curve(model, cond):
        rs = [r for r in runs if r["model"] == model and r["condition"] == cond]
        r0 = sum(1 for r in rs if r["firstEval"]["taskPass"])
        r1 = sum(1 for r in rs if r["firstEval"]["taskPass"] or (r["finalEval"]["taskPass"] and r.get("revisions", 0) <= 1))
        r2 = sum(1 for r in rs if r["firstEval"]["taskPass"] or (r["finalEval"]["taskPass"] and r.get("revisions", 0) <= 2))
        rf = sum(1 for r in rs if r["finalEval"]["taskPass"])
        return [r0, r1, r2, rf]

    # Plot S-T 5-model mean dashed ceiling curve for direct ablation reference
    st_curves = [get_curve(m, "S-T") for m in MODELS]
    st_mean = np.mean(st_curves, axis=0)
    ax1.plot(x_rounds, st_mean, linestyle=":", linewidth=1.6, color="#888888",
             marker="x", markersize=5.5, label="S-T 五模型均值 (层内拓扑上限)", zorder=2)
    for xi, yv in zip(x_rounds, st_mean):
        dy = -2.2 if xi in (0, 3) else -2.0
        ax1.text(xi, yv + dy, f"{yv:.1f}%", ha="center", va="top", fontsize=7.0, color="#666666")

    # Non-overlapping label nudges at x=0 and x=1
    nudge_x0 = {
        "deepseek-flash":  (-0.14,  1.8),
        "deepseek-v4-pro": ( 0.14,  0.0),
        "qwen3.8-flash":   ( 0.14, -0.8),
        "hy4-flash":       (-0.15, -2.5),
        "glm-5.2":         ( 0.06,  2.8),
    }
    nudge_x1 = {
        "deepseek-flash":  (-0.15,  1.8),
        "deepseek-v4-pro": ( 0.16,  0.8),
        "qwen3.8-flash":   ( 0.12, -2.5),
        "hy4-flash":       (-0.17, -1.6),
        "glm-5.2":         ( 0.08,  2.6),
    }

    for m in MODELS:
        yv = get_curve(m, "S-A")
        col = MODEL_COLORS[m]
        mk = MODEL_MARKERS[m]
        # Signature dot + dashed-line aesthetic (User Image 2!)
        ax1.plot(
            x_rounds, yv, linestyle="--", linewidth=1.65, color=col,
            marker=mk, markersize=7.0, markerfacecolor=col, markeredgecolor="white",
            markeredgewidth=0.9, label=f"{MODEL_LABELS[m]} · S-A", zorder=4,
        )
        dx0, dy0 = nudge_x0[m]
        ax1.text(0 + dx0, yv[0] + dy0, f"{yv[0]}%", ha="center", va="center",
                 fontsize=7.3, fontweight="bold", color=col if m != "glm-5.2" else "#6E6E66")
        dx1, dy1 = nudge_x1[m]
        ax1.text(1 + dx1, yv[1] + dy1, f"{yv[1]}%", ha="center", va="center",
                 fontsize=7.2, fontweight="bold", color=col if m != "glm-5.2" else "#6E6E66")

    # Clean endpoint callout at x=3 (placed cleanly in open space at y=72)
    ax1.annotate(
        "S-A 终稿：97%–100%\n(DS-F / V4-Pro: 100% | HY4-F: 99%\n GLM-5.2 / Qwen3.8-F: 97%)",
        xy=(3.0, 99.0), xytext=(1.78, 70.0),
        fontsize=7.1, color="#1A1A1A", fontweight="bold",
        bbox=dict(boxstyle="round,pad=0.32", facecolor="#F8F7FA", edgecolor=PAL["plum"], linewidth=0.9),
        arrowprops=dict(arrowstyle="->", color=PAL["plum"], lw=1.1, connectionstyle="arc3,rad=0.16"),
        zorder=5,
    )

    ax1.set_xticks(x_rounds)
    ax1.set_xticklabels(x_labels, fontsize=8.4, color="#1A1A1A")
    ax1.set_ylabel("任务正确率 Task Pass Rate (%)", fontsize=9.5, color="#1A1A1A")
    ax1.set_xlim(-0.35, 3.28)
    ax1.set_ylim(35, 106)
    ax1.set_yticks([40, 50, 60, 70, 80, 90, 100])
    style_l_axes(ax1, grid_y=True)
    ax1.legend(loc="lower center", bbox_to_anchor=(0.50, 0.015), frameon=True,
               facecolor="white", edgecolor="#DDDDD8", fontsize=6.9, ncol=2,
               columnspacing=0.9, handlelength=1.8)

    # --- Panel (b): 5-Model × 4-Condition × T1–T5 Heatmap Matrix (Nature Teal-Plum Colormap) ---
    ax2 = fig.add_subplot(gs[1])
    add_panel_letter(ax2, "b", x=-0.16, y=1.03)

    row_specs = [(f"{MODEL_SHORT[m]} · {c}", m, c) for m in MODELS for c in CONDITIONS]
    mat = np.zeros((len(row_specs), len(CATEGORIES) + 1))
    for i, (_, m, c) in enumerate(row_specs):
        for j, cat in enumerate(CATEGORIES):
            mat[i, j] = summary["byCategory"][m][c][cat]["taskPassRate"]
        mat[i, -1] = summary["byModelCondition"][m][c]["taskPassRate"]

    im = ax2.imshow(mat, cmap=NATURE_HEATMAP_CMAP, vmin=0, vmax=100, aspect="auto")
    ax2.set_xticks(np.arange(len(CATEGORIES) + 1))
    ax2.set_yticks(np.arange(len(row_specs)))
    ax2.set_xticklabels([CAT_SHORT[k] for k in CATEGORIES] + ["总计\nOverall\n(n=100)"], fontsize=7.8, color="#1A1A1A")
    ax2.set_yticklabels([r[0] for r in row_specs], fontsize=7.6, color="#1A1A1A")

    ax2.set_xticks(np.arange(-0.5, len(CATEGORIES) + 1, 1), minor=True)
    ax2.set_yticks(np.arange(-0.5, len(row_specs), 1), minor=True)
    ax2.grid(which="minor", color="white", linestyle="-", linewidth=1.8)
    ax2.tick_params(which="minor", bottom=False, left=False)
    ax2.tick_params(axis="both", length=0)

    for boundary in [3.5, 7.5, 11.5, 15.5]:
        ax2.axhline(boundary, color="#333333", linewidth=1.2)
    ax2.axvline(4.5, color="#333333", linewidth=1.2, linestyle="--")

    for i in range(mat.shape[0]):
        is_sa_row = (i % 4 == 3)
        for j in range(mat.shape[1]):
            val = mat[i, j]
            txt_color = "white" if val >= 74 else "#1A1A1A"
            fw = "bold" if (is_sa_row or j == mat.shape[1] - 1) else "normal"
            ax2.text(j, i, f"{val:.0f}", ha="center", va="center", color=txt_color, fontsize=7.6, fontweight=fw)

    for sp in ax2.spines.values():
        sp.set_visible(False)

    cbar = fig.colorbar(im, ax=ax2, fraction=0.032, pad=0.025, ticks=[0, 50, 100])
    cbar.set_label("任务正确率 (%)", fontsize=8.6, color="#1A1A1A")
    cbar.outline.set_visible(False)
    cbar.ax.tick_params(labelsize=7.6, length=0)

    save_fig(fig, "fig6_refinement_heatmap")


# =============================================================================
# 图 7：严格 1:1 复刻参考图 b 三联多指标构建开销图（S-A 五模型 + T1–T5 散点误差棒）
# =============================================================================
def plot_fig7_overhead(runs):
    sa_by_mc = defaultdict(list)
    sa_by_m = defaultdict(list)
    for r in runs:
        if r["condition"] == "S-A":
            sa_by_mc[(r["model"], r["category"])].append(r)
            sa_by_m[r["model"]].append(r)

    def metric_stats(model, fn):
        overall = float(np.mean([fn(r) for r in sa_by_m[model]]))
        cat_means = [float(np.mean([fn(r) for r in sa_by_mc[(model, cat)]])) for cat in CATEGORIES]
        sem = float(np.std(cat_means, ddof=1) / np.sqrt(len(cat_means)))
        return overall, sem, cat_means

    fig, (ax1, ax2, ax3) = plt.subplots(1, 3, figsize=(13.6, 5.2), facecolor="white")
    fig.subplots_adjust(wspace=0.34, bottom=0.23, top=0.91)

    bw = 0.155
    m_offsets = np.linspace(-2 * bw, 2 * bw, len(MODELS))

    def draw_group_bars(ax, metrics_list, ylim=None):
        x = np.arange(len(metrics_list))
        for m_idx, m in enumerate(MODELS):
            col = MODEL_COLORS[m]
            xs = x + m_offsets[m_idx]
            vals, sems, pts_all = [], [], []
            for _, fn in metrics_list:
                mu, se, pts = metric_stats(m, fn)
                vals.append(mu)
                sems.append(se)
                pts_all.append(pts)
            ax.bar(xs, vals, width=bw * 0.90, color=col, edgecolor="none", label=MODEL_LABELS[m], zorder=2)
            for xi, mu, se, pts in zip(xs, vals, sems, pts_all):
                if se > 1e-3:
                    lo = min(se, mu)
                    ax.errorbar(xi, mu, yerr=[[lo], [se]], fmt="none", ecolor="#222222",
                                elinewidth=0.9, capsize=2.0, capthick=0.8, zorder=4)
                ax.scatter([xi] * len(pts), pts, s=13, facecolor=col, edgecolor="#222222",
                           linewidth=0.65, zorder=5)
        ax.set_xticks(x)
        ax.set_xticklabels([lbl for lbl, _ in metrics_list], fontsize=8.5, rotation=32, ha="right")
        if ylim:
            ax.set_ylim(*ylim)

    add_panel_letter(ax1, "a", x=-0.20, y=1.03)
    draw_group_bars(ax1, [
        ("模型调用次数", lambda r: float(r.get("llmCalls", 0))),
        ("工具调用次数", lambda r: float(r.get("toolCalls", 0))),
        ("候选修改次数", lambda r: float(r.get("revisions", 0))),
    ], ylim=(0, 14.5))
    ax1.set_ylabel("次数 Count", fontsize=9.5, color="#1A1A1A")
    style_l_axes(ax1)

    add_panel_letter(ax2, "b", x=-0.20, y=1.03)
    draw_group_bars(ax2, [
        ("总 Token (k)",   lambda r: float(r.get("totalTokens", 0)) / 1000.0),
        ("计费 Token (k)", lambda r: float(r.get("effectiveTokens", r.get("totalTokens", 0))) / 1000.0),
        ("输出 Token (k)", lambda r: float(r.get("completionTokens", 0)) / 1000.0),
        ("单轮 Token (k)", lambda r: float(r.get("totalTokens", 0)) / max(1.0, float(r.get("llmCalls", 1))) / 1000.0),
    ], ylim=(0, 95))
    ax2.set_ylabel("Token 数量 (k tokens)", fontsize=9.5, color="#1A1A1A")
    style_l_axes(ax2)
    ax2.legend(loc="upper right", frameon=True, facecolor="white", edgecolor="none", fontsize=7.6)

    add_panel_letter(ax3, "c", x=-0.20, y=1.03)
    ax3_r = ax3.twinx()
    left_metrics = [
        ("任务正确率", lambda r: 100.0 if r["finalEval"]["taskPass"] else 0.0),
        ("缓存命中率", lambda r: 100.0 * float(r.get("cacheHitTokens", 0)) / max(1.0, float(r.get("promptTokens", 1)))),
    ]
    right_metrics = [
        ("端到端耗时", lambda r: float(r.get("elapsedSec", 0))),
        ("单轮耗时",   lambda r: float(r.get("elapsedSec", 0)) / max(1.0, float(r.get("llmCalls", 1)))),
    ]
    for m_idx, m in enumerate(MODELS):
        col = MODEL_COLORS[m]
        for j, (_, fn) in enumerate(left_metrics):
            xi = j + m_offsets[m_idx]
            mu, se, pts = metric_stats(m, fn)
            ax3.bar(xi, mu, width=bw * 0.90, color=col, edgecolor="none", zorder=2)
            if se > 0.25:
                lo, hi = min(se, mu), min(se, 100.0 - mu)
                ax3.errorbar(xi, mu, yerr=[[lo], [hi]], fmt="none", ecolor="#222222",
                             elinewidth=0.9, capsize=2.0, capthick=0.8, zorder=4)
            ax3.scatter([xi] * len(pts), pts, s=13, facecolor=col, edgecolor="#222222",
                        linewidth=0.65, zorder=5)
        for j, (_, fn) in enumerate(right_metrics):
            xi = (j + 2) + m_offsets[m_idx]
            mu, se, pts = metric_stats(m, fn)
            ax3_r.bar(xi, mu, width=bw * 0.90, color=col, edgecolor="none", zorder=2)
            if se > 0.15:
                lo = min(se, mu)
                ax3_r.errorbar(xi, mu, yerr=[[lo], [se]], fmt="none", ecolor="#222222",
                               elinewidth=0.9, capsize=2.0, capthick=0.8, zorder=4)
            ax3_r.scatter([xi] * len(pts), pts, s=13, facecolor=col, edgecolor="#222222",
                          linewidth=0.65, zorder=5)

    ax3.axvline(1.5, color="#CCCCCC", linestyle="--", linewidth=0.8, zorder=1)
    ax3.set_xticks([0, 1, 2, 3])
    ax3.set_xticklabels([x[0] for x in left_metrics] + [x[0] for x in right_metrics],
                        fontsize=8.5, rotation=32, ha="right")
    ax3.set_ylabel("比率 Rate (%)", fontsize=9.5, color="#1A1A1A")
    ax3.set_ylim(0, 112)
    ax3_r.set_ylabel("耗时 Time (s)", fontsize=9.5, color="#1A1A1A")
    ax3_r.set_ylim(0, 68)
    style_l_axes(ax3, right_spine=False)
    ax3_r.spines["top"].set_visible(False)
    ax3_r.spines["left"].set_visible(False)
    ax3_r.spines["right"].set_color("#333333")
    ax3_r.grid(False)

    fig.text(0.50, 0.02, "完整智能体 (S-A) 多维构建开销对比：柱高为 100 项任务均值，散点为 T1–T5 各类别均值，误差棒为 ±SEM",
             fontsize=8.2, color="#555555", ha="center")
    save_fig(fig, "fig7_overhead")


# =============================================================================
# 图 8：端到端全流程催化反应实验（T4-25）—— 统一同源 Nature 梅紫/灰青/烟粉/灰绿/暖石色板
# =============================================================================
def plot_fig8_end2end():
    fig = plt.figure(figsize=(13.2, 8.4), facecolor="white")
    gs = fig.add_gridspec(2, 1, height_ratios=[1.22, 1.0], hspace=0.30)

    ax_top = fig.add_subplot(gs[0])
    ax_top.set_xlim(-0.3, 13.5)
    ax_top.set_ylim(-0.35, 5.45)
    ax_top.axis("off")
    add_panel_letter(ax_top, "a", x=-0.02, y=1.00)
    ax_top.text(0.03, 1.015, "智能体生成并经两阶段校验修正后的 20 节点全流程工作流拓扑（T4-25）",
                transform=ax_top.transAxes, fontsize=10.8, fontweight="bold", color="#1A1A1A", va="bottom")

    bands = [
        (0.0,  4.15, 3.05, 2.05, "① 自动装填石英管 (SUBFLOW)", "#F3F8F8", PAL["teal"]),
        (4.35, 4.15, 3.05, 2.05, "② 吹扫、加压与配气 (DEV)",     "#F6F5F8", PAL["plum"]),
        (8.70, 4.55, 3.05, 2.05, "③ 催化反应与冷却监测 (DEV)",   "#F5F8F6", PAL["sage"]),
        (0.0, 13.25, -0.05, 2.65, "④ 常温分支判定、泄压卸载与 AGGREGATE(1) 汇聚（R6 修正）", "#FDF4F6", PAL["rose"]),
    ]
    for bx, bw, by, bh, btitle, bg, bd in bands:
        ax_top.add_patch(mpatches.FancyBboxPatch(
            (bx, by), bw, bh, boxstyle="round,pad=0.06,rounding_size=0.14",
            facecolor=bg, edgecolor=bd, linewidth=0.9, alpha=0.85, zorder=0,
        ))
        ax_top.text(bx + 0.14, by + bh - 0.14, btitle, fontsize=7.6, fontweight="bold",
                    color="#222222", va="top", ha="left")

    node_styles = {
        "FUNC": {"fc": "#ECECE7", "ec": "#777770",    "tc": "#1A1A1A"},
        "SUB":  {"fc": "#DFECEC", "ec": PAL["teal"],  "tc": "#1F4B4E"},
        "DEV":  {"fc": "#E6E2EC", "ec": PAL["plum"],  "tc": "#2E253B"},
        "COND": {"fc": "#E4EDE8", "ec": "#6E917F",    "tc": "#1F3F2F"},
        "FIX":  {"fc": "#F9E0E6", "ec": PAL["rose"],  "tc": "#6E2136"},
    }

    def draw_node(x, y, text, style_key, w=1.18, h=0.72, lw=1.1):
        st = node_styles[style_key]
        rect = mpatches.FancyBboxPatch(
            (x - w / 2, y - h / 2), w, h,
            boxstyle="round,pad=0.03,rounding_size=0.10",
            facecolor=st["fc"], edgecolor=st["ec"], linewidth=lw, zorder=3,
        )
        ax_top.add_patch(rect)
        ax_top.text(x, y, text, ha="center", va="center", fontsize=6.9,
                    fontweight="bold", color=st["tc"], zorder=4, linespacing=1.16)

    def draw_edge(p1, p2, color="#444444", ls="-", lw=1.1, rad=0.0, label="", lpos=None):
        ax_top.annotate(
            "", xy=p2, xytext=p1,
            arrowprops=dict(
                arrowstyle="-|>,head_width=0.22,head_length=0.35",
                color=color, linestyle=ls, linewidth=lw,
                connectionstyle=f"arc3,rad={rad}", shrinkA=1, shrinkB=1,
            ),
            zorder=2,
        )
        if label and lpos:
            ax_top.text(
                lpos[0], lpos[1], label, fontsize=6.8, color=color, fontweight="bold",
                ha="center", va="center",
                bbox=dict(boxstyle="round,pad=0.14", facecolor="white", edgecolor=color, linewidth=0.65, alpha=0.96),
                zorder=5,
            )

    draw_node(0.62, 3.95, "START", "FUNC", w=0.86)
    draw_node(1.75, 3.95, "拿取石英管\nSUB(101)", "SUB", w=1.08)
    draw_node(2.96, 3.95, "装入1#通道\nSUB(102)", "SUB", w=1.08)
    draw_node(4.98, 3.95, "闭合连接器\nSUB(100)", "SUB", w=1.08)
    draw_node(6.18, 3.95, "机械臂复位\nDEV44·cap8", "DEV", w=1.08)
    draw_node(7.38, 3.95, "开/关电磁阀\nDEV35·1→2", "DEV", w=1.10)
    draw_node(9.35, 3.95, "加压 1.5MPa\nDEV41·cap2", "DEV", w=1.12)
    draw_node(10.60, 3.95, "配气 50ml/m\nDEV38·cap1", "DEV", w=1.12)
    draw_node(11.95, 3.95, "280℃ 30m\n→停热冷却", "DEV", w=1.35)

    for (x1, x2) in [(1.05, 1.21), (2.29, 2.42), (3.50, 4.44), (5.52, 5.64),
                     (6.72, 6.83), (7.93, 8.79), (9.91, 10.04), (11.16, 11.27)]:
        draw_edge((x1, 3.95), (x2, 3.95))

    draw_node(1.30, 1.30, "常温判定\nBRANCH\nT≤30℃?", "COND", w=1.22, h=0.92, lw=1.3)
    draw_node(3.35, 1.85, "开电磁阀\nDEV35·cap1", "DEV", w=1.12)
    draw_node(4.78, 1.85, "泄压 0MPa\nDEV41·cap2", "DEV", w=1.12)
    draw_node(6.22, 1.85, "开连接器\nSUB(99)", "SUB", w=1.05)
    draw_node(7.58, 1.85, "取石英管\nSUB(103)", "SUB", w=1.05)
    draw_node(8.94, 1.85, "放回架位\nSUB(104)", "SUB", w=1.05)
    draw_node(5.30, 0.55, "未达常温保护分支：再次停热\nDEV41·cap3 (T > 30℃)", "DEV", w=3.15, h=0.60)
    draw_node(10.85, 1.30, "AGGREGATE(1)\n[R6 自动插入]", "FIX", w=1.42, h=0.86, lw=1.45)
    draw_node(12.55, 1.30, "END", "FUNC", w=0.86)

    ax_top.plot([11.95, 11.95, 0.30, 0.30, 0.69], [3.59, 2.86, 2.86, 1.45, 1.45], color="#444444", lw=1.1, zorder=2)
    draw_edge((0.55, 1.45), (0.69, 1.45), color="#444444")
    ax_top.plot([11.65, 11.65, 0.16, 0.16, 0.69], [3.59, 2.74, 2.74, 1.15, 1.15],
                color=PAL["teal"], lw=1.35, ls="--", zorder=2)
    draw_edge((0.55, 1.15), (0.69, 1.15), color=PAL["teal"], ls="--")
    ax_top.text(6.6, 2.79, "数据端口 portConnections: reactor_temp (attribute_1, DOUBLE) → cur_temp",
                fontsize=6.9, color="#1F4B4E", fontweight="bold", ha="center", va="center",
                bbox=dict(boxstyle="round,pad=0.14", facecolor="#F3F8F8", edgecolor=PAL["teal"], linewidth=0.75), zorder=5)

    draw_edge((1.91, 1.56), (2.79, 1.85), color=PAL["teal"], label="T ≤ 30℃", lpos=(2.32, 2.02))
    draw_edge((1.91, 1.00), (3.72, 0.55), color=PAL["rose"], label="T > 30℃", lpos=(2.58, 0.56))
    for (x1, x2) in [(3.91, 4.22), (5.34, 5.69), (6.75, 7.05), (8.11, 8.41)]:
        draw_edge((x1, 1.85), (x2, 1.85))
    draw_edge((9.47, 1.85), (10.14, 1.48))
    draw_edge((6.88, 0.55), (10.14, 1.12), rad=0.05)
    draw_edge((11.56, 1.30), (12.12, 1.30))

    leg_items = [
        mpatches.Patch(facecolor="#DFECEC", edgecolor=PAL["teal"], label="复用子流程 SUBFLOW (6)"),
        mpatches.Patch(facecolor="#E6E2EC", edgecolor=PAL["plum"], label="设备调用 DEV_NODE (10)"),
        mpatches.Patch(facecolor="#E4EDE8", edgecolor="#6E917F",   label="条件分支 BRANCH (1)"),
        mpatches.Patch(facecolor="#F9E0E6", edgecolor=PAL["rose"], label="校验修正 AGGREGATE (1)"),
        plt.Line2D([0], [0], color="#444444",   lw=1.15, label="控制接口 (31)"),
        plt.Line2D([0], [0], color=PAL["teal"], lw=1.35, ls="--", label="数据端口 (1)"),
    ]
    ax_top.legend(handles=leg_items, loc="lower left", bbox_to_anchor=(0.0, -0.06),
                  ncol=6, frameon=False, fontsize=7.2, columnspacing=0.9)

    ax_bot = fig.add_subplot(gs[1])
    add_panel_letter(ax_bot, "b", x=-0.06, y=1.08)
    ax_bot.text(0.0, 1.10, "全流程工艺执行阶段、反应釜温度/压力响应与约束监督对应时序",
                transform=ax_bot.transAxes, fontsize=10.8, fontweight="bold", color="#1A1A1A", va="bottom")

    t = np.array([0, 4, 7, 9, 12, 15, 22, 52, 57, 62, 64, 67, 73], dtype=float)
    temp = np.array([25, 25, 25, 25, 25, 25, 280, 280, 145, 58, 29.5, 27.5, 26], dtype=float)
    pres = np.array([0, 0, 0, 0.05, 1.5, 1.5, 1.5, 1.5, 1.5, 1.5, 1.5, 0.0, 0.0], dtype=float)

    ax_bot.axhspan(350, 395, color="#FDF0F3", alpha=0.9, zorder=0)
    ax_bot.axhspan(0, 30, color="#EFF7F7", alpha=0.9, zorder=0)
    ax_bot.text(72.5, 362, "超温安全禁止区 (C: T > 350℃ → SYSTEM:ABORT + 停热)",
                ha="right", va="bottom", fontsize=7.6, color="#8C2F49", fontweight="bold")
    ax_bot.text(28.0, 8, "常温分支触发区 (attribute_1 ≤ 30℃)", ha="left", va="bottom",
                fontsize=7.4, color="#2D6A6E", fontweight="bold")

    l1, = ax_bot.plot(t, temp, color=PAL["rose"], linewidth=2.3, marker="o", markersize=4.5,
                      markerfacecolor="white", markeredgecolor="#8C2F49", markeredgewidth=1.2,
                      label="反应釜实时温度 attribute_1 (℃)", zorder=4)
    l2 = ax_bot.axhline(350, color="#8C2F49", linestyle="--", linewidth=1.3, label="约束层超温保护阈值 (350℃)", zorder=3)
    l3 = ax_bot.axhline(30, color=PAL["teal"], linestyle=":", linewidth=1.4, label="常温分支判定阈值 (30℃)", zorder=3)

    ax_bot.set_xlabel("全流程工艺执行时间 (min)", fontsize=9.3, color="#1A1A1A")
    ax_bot.set_ylabel("反应釜温度 (℃)", fontsize=9.3, color="#8C2F49")
    ax_bot.set_xlim(0, 74)
    ax_bot.set_ylim(0, 395)
    style_l_axes(ax_bot)

    ax_p = ax_bot.twinx()
    l4, = ax_p.step(t, pres, where="post", color=PAL["plum"], linewidth=2.0, linestyle="-.",
                    label="反应釜压力 (MPa)", zorder=3)
    ax_p.set_ylabel("反应釜压力 (MPa)", fontsize=9.3, color=PAL["plum"])
    ax_p.set_ylim(-0.1, 2.2)
    ax_p.spines["top"].set_visible(False)
    ax_p.spines["left"].set_visible(False)
    ax_p.spines["right"].set_color("#333333")
    ax_p.grid(False)

    events = [
        (3.5, "①装管&复位", 68),
        (7.5, "②吹扫", 122),
        (10.5, "③加压&配气", 185),
        (18.0, "④280℃恒温30m", 242),
        (52.0, "⑤停热冷却", 308),
        (63.5, "⑥T≤30℃泄压", 118),
        (70.5, "⑦放回石英管", 64),
    ]
    for et, elabel, ey in events:
        ax_bot.axvline(et, color="#D8D8D2", linestyle=":", linewidth=0.9, zorder=1)
        ax_bot.text(et, ey, elabel, ha="center", va="bottom", fontsize=7.0, fontweight="bold",
                    color="#222222",
                    bbox=dict(boxstyle="round,pad=0.16", facecolor="white", edgecolor="#B8B8B0", alpha=0.95),
                    zorder=5)

    lines = [l1, l4, l3, l2]
    ax_bot.legend(lines, [ln.get_label() for ln in lines], loc="upper left",
                  bbox_to_anchor=(0.0, 1.09), ncol=4, frameon=False, fontsize=7.4, columnspacing=1.0)
    save_fig(fig, "fig8_end2end_case")


def main():
    summary = json.loads(STATS_PATH.read_text(encoding="utf-8"))
    runs = load_2000_runs()
    plot_fig4_overview(summary)
    plot_fig5_venn_and_repair(summary, runs)
    plot_fig6_refinement_and_heatmap(summary, runs)
    plot_fig7_overhead(runs)
    plot_fig8_end2end()
    print("All 5 final Nature-palette 600 DPI figures (fig4..fig8) generated successfully!")


if __name__ == "__main__":
    main()
