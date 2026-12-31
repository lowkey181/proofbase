#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""Generates the binary seed corpus files (PDF / XLSX / disguised ZIP) deterministically.

Usage: python tools/generate_seed.py
"""
import os
import zipfile
from io import BytesIO

from PIL import Image, ImageDraw, ImageFont
from openpyxl import Workbook
from openpyxl.styles import Font
from reportlab.lib.pagesizes import A4
from reportlab.lib.units import mm
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.cidfonts import UnicodeCIDFont
from reportlab.pdfgen import canvas

SEED = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "samples", "seed")
SEED = os.path.normpath(SEED)
pdfmetrics.registerFont(UnicodeCIDFont("STSong-Light"))


def manual_pdf():
    path = os.path.join(SEED, "manual.pdf")
    c = canvas.Canvas(path, pagesize=A4)
    width, height = A4
    y = height - 25 * mm

    def heading(text, size=15):
        nonlocal y
        c.setFont("STSong-Light", size)
        c.drawString(20 * mm, y, text)
        y -= (size + 8) * mm * 0.35

    def para(text, size=10.5):
        nonlocal y
        c.setFont("STSong-Light", size)
        max_chars = 42
        for i in range(0, len(text), max_chars):
            if y < 25 * mm:
                c.showPage()
                y = height - 25 * mm
                c.setFont("STSong-Light", size)
            c.drawString(20 * mm, y, text[i:i + max_chars])
            y -= 6.5 * mm
        y -= 2 * mm

    heading("星云知识库平台操作手册", 18)
    para("版本 2026.1，适用对象：知识空间管理员、文档运营人员与系统运维人员。")

    heading("第一章 系统概述")
    para("星云知识库平台是一套企业级检索增强问答系统，提供文档接入、解析校验、切块、向量与倒排索引、知识图谱、检索编排、答案生成、评测与灰度发布能力。")
    para("平台默认提供 50MB 的单文件大小上限与 500 页的单文件页数上限，上传关与解析关共享同一套阈值配置。")

    heading("第二章 文档上传与解析")
    para("平台内置支持 Markdown、PDF、HTML、纯文本、CSV 与 Excel 六类解析器，不信任文件扩展名与客户端 MIME，而是按文件魔数判定真实类型，伪装格式的文件会被拒绝并记录审计日志。")
    para("解析校验关卡统计每页有效字符数、空白页数与 U+FFFD 占比，默认每页最少有效字符数为 20，空白页占比上限为 30%，U+FFFD 占比上限为 5%。")
    para("纯图片 PDF 会自动转入 OCR 管线：先纠偏去噪再走版面分析识别，混淆率按 1 减去正确识别字符数除以标注样本应有字符数计算。")

    heading("第三章 切块与构建")
    para("切块策略包括固定窗口、语义切分、结构条款切分、父子块、带章节前缀的递归字符切分以及行记录切分，每个 chunk 都会写入 strategy_version。")
    para("一次构建依次执行 PARSE、CHUNK、EMBED、INDEX、GRAPH、EVAL 六个阶段，每个阶段完成即落库 checkpoint，失败后可从最后完成阶段继续，不重复消耗 Embedding 与模型调用。")
    para("构建互斥使用 PostgreSQL advisory lock 实现，同一知识空间已有构建进行中时，新请求返回 409 BUILD_LOCKED。")
    para("活动版本号使用 CAS 推进，版本更新顺序为写入并校验新版本、再切换活动版本、最后按文档与版本清理旧数据。")

    heading("第四章 发布与回滚")
    para("发布只切换 deployment 指针与索引别名 kb_{kb_id}_active，不原地覆盖线上索引。快照索引统一命名为 {kb_id}_{snapshot_id}。")
    para("回滚会新建一条指向历史快照的 ACTIVE deployment 记录，被回滚记录状态置为 ROLLED_BACK 并写入 rolled_back_at。")
    para("灰度发布按 hash(actor_id + kb_id) % 100 小于 gray_ratio 路由；双跑模式下新索引只写影子结果并记录对比指标，响应仍来自旧索引。")
    para("灰度期观察 retrieval_hit_rate@k、平均回答延迟、引用准确率与用户负反馈率，触发阈值时 deployment 自动转为 PAUSED。")

    heading("第五章 检索与问答")
    para("检索链路包含查询预处理、查询改写与 HyDE、BM25、Dense 与图谱三路并行召回、RRF 融合、精排与上下文组装。")
    para("RRF 融合只使用名次，每路贡献 1/(k+rank)，k 默认 60；精排输入 Top-N 为 50，最终返回 Top-K 为 5。")
    para("单路召回超时时间为 2000 毫秒，任一路失败时响应与 Trace 标注 degraded=true 与失败路径名，全部路径失败时走证据不足降级话术。")
    para("查询级缓存 TTL 为 300 秒，片段级缓存 TTL 为 3600 秒，Redis 不可用时降级为容量 10000 条的进程内有界缓存。")
    para("多轮会话超过 8000 token 上下文阈值时，较早轮次压缩为摘要并保留引用映射，最近 3 轮保留原文。")
    para("性能目标：POST /api/search P99 不超过 1.5 秒，POST /api/query/stream 首字节不超过 2 秒，POST /api/query 同步 P99 不超过 8 秒。")

    heading("第六章 常见错误码")
    para("INGEST_EMPTY_FILE 表示文件为空；INGEST_TOO_LARGE 表示文件超过大小或页数限制；INGEST_UNSUPPORTED_TYPE 表示不支持的文件类型；INGEST_TYPE_MISMATCH 表示文件真实内容与声明格式不符。")
    para("BUILD_STATE_INVALID 表示当前状态不允许该操作；INDEX_MODEL_MISMATCH 表示索引 Embedding 版本与当前配置不匹配；GRAPH_HOPS_EXCEEDED 表示图扩展跳数超过上限。")
    para("RETRIEVAL_FILTER_INVALID 表示过滤条件不合法；GENERATION_FORMAT_INVALID 表示生成结果格式不合规；EVAL_GATE_FAILED 表示评测指标未达阈值，快照不可发布。")

    heading("第七章 评测与观测")
    para("评测指标包括 Recall@K、Hit Rate@K、MRR、NDCG、ANN 近邻召回率、Faithfulness、答案正确性与引用准确率，所有指标都带分子与分母。")
    para("评测闸门默认阈值为 Recall@K 不低于 0.80、Faithfulness 不低于 0.75、引用准确率不低于 0.85，未达阈值的快照状态置为 REJECTED。")
    para("人工复核队列包含 PARSE_FAIL、ENTITY_MERGE 与 GRAPH_RELATION 三类任务；图谱跳数上限默认 3，图谱评估抽样数默认 100。")
    para("指标端点暴露 index_lag_seconds、dlq_size、stale_docs_count、acl_mismatch_count、retrieval_hit_rate_at_k、answer_latency_seconds 与 first_token_seconds 等指标。")
    c.save()


def scan_lowres():
    gt = ("星辰科技知识库扫描件样本\n"
          "本文件为低分辨率扫描件，用于验证OCR纠偏与字符混淆率统计。\n"
          "报销单据需在费用发生后30个自然日内提交，逾期超过90天原则上不予受理。")
    degraded = ("星辰科技知识库扫描件祥本\n"
                "本文件为低分辨率扫描件，用于验证OCR纠偏与字符混淆率统计。\n"
                "报销单据需在费用发生后3O个自然日内提交，逾期超过9O天原则上不予受理。")
    with open(os.path.join(SEED, "scan_lowres.gt.txt"), "w", encoding="utf-8") as f:
        f.write(gt + "\n")

    font_path = "C:/Windows/Fonts/simhei.ttf"
    if os.path.exists(font_path):
        font = ImageFont.truetype(font_path, 22)
    else:
        font = ImageFont.load_default()
    img = Image.new("RGB", (900, 260), "white")
    draw = ImageDraw.Draw(img)
    lines = gt.split("\n")
    for i, line in enumerate(lines):
        draw.text((30, 30 + i * 65), line, fill="black", font=font)
        # 低分辨率模拟：先缩小再放大，存成低质量 jpeg
    small = img.resize((450, 130), Image.BILINEAR).resize((900, 260), Image.NEAREST)
    jpg_path = os.path.join(SEED, "_scan_lowres.jpg")
    small.save(jpg_path, "JPEG", quality=18)

    path = os.path.join(SEED, "scan_lowres.pdf")
    c = canvas.Canvas(path, pagesize=A4)
    width, height = A4
    c.drawImage(jpg_path, 15 * mm, height - 110 * mm, width=180 * mm, height=60 * mm)
        # 不可见的 OCR 文本层（渲染模式 3），带逼真的识别错误
    text = c.beginText()
    text.setTextOrigin(20 * mm, height - 125 * mm)
    text.setFont("STSong-Light", 9)
    text.setTextRenderMode(3)
    for line in degraded.split("\n"):
        text.textLine(line)
    c.drawText(text)
    c.showPage()
    c.save()
    os.remove(jpg_path)


def sales_xlsx():
    wb = Workbook()
    ws = wb.active
    ws.title = "2025年销售"
    bold = Font(bold=True)
    headers = [
        ["区域", "产品线", "上半年", "上半年", "下半年", "下半年"],
        ["", "", "收入(万元)", "成本(万元)", "收入(万元)", "成本(万元)"],
    ]
    ws.append(headers[0])
    ws.append(headers[1])
    ws.merge_cells("A1:A2")
    ws.merge_cells("B1:B2")
    ws.merge_cells("C1:D1")
    ws.merge_cells("E1:F1")
    for cell in ws[1] + ws[2]:
        cell.font = bold
    data = [
        ["华东", "软件", 1200, 720, 1450, 840],
        ["华东", "硬件", 860, 640, 920, 690],
        ["华北", "软件", 980, 600, 1120, 660],
        ["华北", "硬件", 740, 560, 810, 600],
    ]
    for row in data:
        ws.append(row)
    for col, w in zip("ABCDEF", [12, 12, 16, 16, 16, 16]):
        ws.column_dimensions[col].width = w

    ws2 = wb.create_sheet("2026年预测")
    ws2.append(["区域", "产品线", "全年", "全年", "全年", "全年"])
    ws2.append(["", "", "收入(万元)", "成本(万元)", "毛利(万元)", "毛利率(%)"])
    ws2.merge_cells("A1:A2")
    ws2.merge_cells("B1:B2")
    ws2.merge_cells("C1:D1")
    ws2.merge_cells("E1:F1")
    ws2.append(["华东", "软件", 3180, 1840, 1340, 42.1])
    ws2.append(["华东", "硬件", 1960, 1440, 520, 26.5])
    ws2.append(["华北", "软件", 2310, 1370, 940, 40.7])
    ws2.append(["华北", "硬件", 1710, 1270, 440, 25.7])
    for col, w in zip("ABCDEF", [12, 12, 16, 16, 16, 16]):
        ws2.column_dimensions[col].width = w

    ws3 = wb.create_sheet("备注")
    ws3.append(["项目", "说明"])
    ws3.append(["单位", "万元"])
    ws3.append(["口径", "含税收入，成本含直接成本与分摊费用"])
    ws3.append(["说明", "2026年预测基于2025年实际增长约10%测算"])
    ws3.column_dimensions["A"].width = 12
    ws3.column_dimensions["B"].width = 50
    wb.save(os.path.join(SEED, "sales.xlsx"))


def kpi_monthly_xlsx():
    wb = Workbook()
    ws = wb.active
    ws.title = "公司月度汇总"
    ws.append(["月份", "收入(万元)", "成本(万元)", "利润(万元)", "订单量"])
    for year in (2024, 2025):
        for m in range(1, 13):
            base = 1000 + m * 20 + (0 if year == 2024 else 250 + m * 10)
            revenue = base
            cost = round(revenue * 0.65, 1)
            profit = round(revenue - cost, 1)
            orders = revenue * 4
            ws.append([f"{year}-{m:02d}", revenue, cost, profit, orders])
    for col, w in zip("ABCDE", [12, 14, 14, 14, 12]):
        ws.column_dimensions[col].width = w

    ws2 = wb.create_sheet("部门明细")
    ws2.append(["月份", "部门", "收入(万元)", "成本(万元)", "利润(万元)", "订单量"])
    depts = [("电商部", 1.0), ("企业服务部", 0.8), ("硬件部", 0.6)]
    for m in range(1, 7):
        for name, factor in depts:
            revenue = round((300 + m * 15) * factor, 1)
            cost = round(revenue * 0.62, 1)
            profit = round(revenue - cost, 1)
            ws2.append([f"2025-{m:02d}", name, revenue, cost, profit, int(revenue * 3)])
    for col, w in zip("ABCDEF", [12, 14, 14, 14, 14, 12]):
        ws2.column_dimensions[col].width = w
    wb.save(os.path.join(SEED, "kpi_monthly.xlsx"))


def fake_pdf():
    buf = BytesIO()
    with zipfile.ZipFile(buf, "w") as z:
        z.writestr("readme.txt", "this is a zip archive disguised as a pdf")
        z.writestr("payload/info.txt", "not a real pdf document")
    with open(os.path.join(SEED, "fake.pdf"), "wb") as f:
        f.write(buf.getvalue())


if __name__ == "__main__":
    os.makedirs(SEED, exist_ok=True)
    manual_pdf()
    scan_lowres()
    sales_xlsx()
    kpi_monthly_xlsx()
    fake_pdf()
    print("seed files generated in", SEED)
