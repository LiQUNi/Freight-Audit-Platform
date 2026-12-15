"""Generate clearly synthetic, business-shaped source documents from the frozen manual case."""
from __future__ import annotations

import csv
import sys
from collections import defaultdict
from decimal import Decimal
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "fixtures" / "manual-20261213"
OUT = ROOT / "fixtures" / "realistic-20261214"

from openpyxl import Workbook
from openpyxl.styles import Alignment, Font, PatternFill
from reportlab.lib import colors
from reportlab.lib.styles import getSampleStyleSheet, ParagraphStyle
from reportlab.lib.enums import TA_CENTER
from reportlab.lib.pagesizes import A4
from reportlab.lib.units import mm
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.platypus import SimpleDocTemplate, Paragraph, Spacer, Table, TableStyle, PageBreak

pdfmetrics.registerFont(TTFont("SimSun", r"C:\Windows\Fonts\simhei.ttf"))
styles = getSampleStyleSheet()
styles.add(ParagraphStyle(name="CNTitle", fontName="SimSun", fontSize=18, leading=25, spaceAfter=12))
styles.add(ParagraphStyle(name="CNHead", fontName="SimSun", fontSize=11, leading=17, spaceBefore=10, spaceAfter=6))
styles.add(ParagraphStyle(name="CNBody", fontName="SimSun", fontSize=9, leading=15, spaceAfter=5))
styles.add(ParagraphStyle(name="CNSmall", fontName="SimSun", fontSize=7.5, leading=11))


def read_csv(name):
    with (SOURCE / name).open(encoding="utf-8-sig", newline="") as stream:
        return list(csv.DictReader(stream))


def p(value, style="CNBody"):
    return Paragraph(str(value), styles[style])


def money(cents):
    return f"{Decimal(cents) / 100:.2f}"


def pdf(name, elements):
    def footer(canvas, doc):
        canvas.saveState()
        canvas.setFont("SimSun", 8)
        canvas.setFillColor(colors.grey)
        canvas.drawString(18 * mm, 13 * mm, "合成演示材料 · 非真实交易、发票或索赔依据")
        canvas.drawRightString(192 * mm, 13 * mm, f"第 {doc.page} 页")
        canvas.restoreState()
    SimpleDocTemplate(str(OUT / name), pagesize=A4, rightMargin=18*mm,
                      leftMargin=18*mm, topMargin=17*mm, bottomMargin=19*mm).build(
        elements, onFirstPage=footer, onLaterPages=footer)


def table(rows, widths, header=True):
    data = [[p(cell, "CNSmall") for cell in row] for row in rows]
    obj = Table(data, colWidths=widths, repeatRows=1 if header else 0, hAlign="LEFT")
    commands = [
        ("VALIGN", (0, 0), (-1, -1), "TOP"),
        ("GRID", (0, 0), (-1, -1), .35, colors.HexColor("#B8C4D0")),
        ("LEFTPADDING", (0, 0), (-1, -1), 5),
        ("RIGHTPADDING", (0, 0), (-1, -1), 5),
        ("TOPPADDING", (0, 0), (-1, -1), 5),
        ("BOTTOMPADDING", (0, 0), (-1, -1), 5),
    ]
    if header:
        commands += [("BACKGROUND", (0, 0), (-1, 0), colors.HexColor("#E9F0F5"))]
    obj.setStyle(TableStyle(commands))
    return obj


def workbook(name, headers, rows):
    book = Workbook()
    sheet = book.active
    sheet.title = "导入数据"
    sheet.append(headers)
    for row in rows:
        sheet.append(row)
    for cell in sheet[1]:
        cell.font = Font(name="Microsoft YaHei", bold=True, color="FFFFFF")
        cell.fill = PatternFill("solid", fgColor="244B66")
    for col in sheet.columns:
        letter = col[0].column_letter
        width = min(34, max(12, max(len(str(cell.value or "")) for cell in col) + 3))
        sheet.column_dimensions[letter].width = width
        for cell in col:
            cell.alignment = Alignment(vertical="center")
            cell.number_format = "@"
    sheet.freeze_panes = "A2"
    sheet.auto_filter.ref = sheet.dimensions
    book.save(OUT / name)


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    shipments = read_csv("运单表.csv")
    charges = read_csv("账单表.csv")
    track = {f"CN{i:03d}": f"CNUS2610A{i:06d}" for i in range(1, 13)}
    line = {f"L{i}": f"CHG-202610-{i:04d}" for i in range(1, 16)}
    statement = {"OCT26A": "FBA-CNUS-202610-A", "OCT26B": "FBA-CNUS-202610-B"}
    sh_headers = list(shipments[0])
    bill_headers = list(charges[0])
    sh_rows = [[track[row["运单号"]] if key == "运单号" else row[key] for key in sh_headers] for row in shipments]
    bill_rows = []
    groups = defaultdict(list)
    for row in charges:
        code = row["费目"]
        if code.startswith("CREDIT:"):
            code = "CREDIT:" + line[code.split(":", 1)[1]]
        values = [statement[row["账单号"]], line[row["行号"]], track[row["运单号"]],
                  code, row["计费克"], row["收费分"]]
        bill_rows.append(values)
        groups[values[0]].append(values)
    workbook("仓库交运台账.xlsx", sh_headers, sh_rows)
    workbook("承运商收费明细.xlsx", bill_headers, bill_rows)

    for suffix, from_date, until_date, first, extra, remote in [
        ("旧费率期", "2026-10-01", "2026-10-15", "26.00", "4.00", "12.00"),
        ("新费率期", "2026-10-16", "2026-10-31", "28.00", "4.00", "14.00")]:
        pdf(f"运输服务合同-{suffix}.pdf", [
            p("跨境小包运输服务合同 · 计费条款摘录", "CNTitle"),
            p("合同编号 CN-US-2026-10　承运商 TEST-CARRIER-A　服务线路 中国 → 美国"),
            p("本文件为合成合同样例，合同编号与承运商仅用于本地演示。", "CNBody"),
            p("一、计费期间与币种", "CNHead"),
            p(f"交运日期为 {from_date} 至 {until_date}（含首尾日）的运单适用本费率。结算币种为人民币 CNY。"),
            p("二、重量与尺寸", "CNHead"),
            p("实重与体积重取较大值。体积重（克）= 长（厘米）× 宽（厘米）× 高（厘米）÷ 5000 × 1000。首重 500 克；超出部分每 100 克向上取整。"),
            p("三、费用", "CNHead"),
            table([["收费项目", "价格", "计费口径"], ["首重", first + " 元", "前 500 克"],
                   ["续重", extra + " 元", "每增加 100 克"], ["偏远附加费", remote + " 元", "须有授权记录"]],
                  [38*mm, 35*mm, 101*mm]),
            Spacer(1, 6*mm),
            p("旺季附加费为基础运费的 8%，按分四舍五入。偏远附加费不参与旺季费计算。"),
            p("四、对账和争议", "CNHead"),
            p("账单按运单号、费目、原始行号核对；冲销行须引用原收费行。争议须附交运、计费与账单证据，由人工复核后登记。"),
            p("甲方：演示发货方（虚构）　　　乙方：演示承运商（虚构）")])

    for statement_id, lines in groups.items():
        total = sum(int(row[5]) for row in lines)
        rows = [["收费行", "运单号", "费目", "计费克", "金额/元"]]
        rows += [[r[1], r[2], r[3], r[4], money(r[5])] for r in lines]
        pdf(f"承运商结算发票-{statement_id[-1]}.pdf", [
            p("跨境运输结算发票（合成）", "CNTitle"),
            p(f"结算单号：{statement_id}　开单日期：2026-10-31"),
            p("收款方：演示承运商（虚构）　付款方：演示发货方（虚构）"),
            p("合同：CN-US-2026-10　币种：CNY　结算周期：2026 年 10 月"),
            p("费用明细", "CNHead"), table(rows, [39*mm, 41*mm, 44*mm, 20*mm, 30*mm]),
            Spacer(1, 5*mm), p(f"本单合计：CNY {money(total)}　　收费行数：{len(lines)}"),
            p("说明：负数行为账单冲销；发票用于人工核对，平台的小包导入使用对应 XLSX 明细。")])

    expected = [
        (1, "正常", "28.08", "28.08", "0.00", "旧期费率"),
        (2, "正常", "34.56", "34.56", "0.00", "新期、向上计重"),
        (3, "超收", "60.48", "69.60", "9.12", "基础费超收"),
        (4, "正常", "30.24", "30.24", "0.00", "首重"),
        (5, "正常", "30.24", "30.24", "0.00", "原收费与冲销抵消"),
        (6, "正常", "74.48", "74.48", "0.00", "偏远费已授权"),
        (7, "缺费", "30.24", "0.00", "0.00", "缺基础费，不形成追回"),
        (8, "待匹配", "—", "30.24", "—", "账单无仓库记录"),
        (9, "重复收费", "30.24", "60.48", "30.24", "两条基础费"),
        (10, "取消后收费", "0.00", "30.24", "30.24", "面单取消"),
        (11, "计重差异", "38.88", "60.48", "21.60", "账单计费重不符"),
        (12, "未授权附加费", "30.24", "44.24", "14.00", "偏远费未授权"),
    ]
    report_rows = [["运单", "审核结论", "应收/元", "账单/元", "可争议/元", "证据摘要"]]
    report_rows += [[track[f"CN{i:03d}"], status, due, billed, claim, note]
                    for i, status, due, billed, claim, note in expected]
    pdf("审核结果报告-预期对照.pdf", [
        p("2026 年 10 月跨境小包费用审核结果", "CNTitle"),
        p("报告类型：合成样例预期对照　合同：CN-US-2026-10　币种：CNY"),
        p("本报告依据本包内的仓库交运台账、承运商收费明细和两期合同条款编制，供本地演示核对。它不是系统运行后自动导出的实测报告，也不代表实际退款。"),
        p("审核摘要", "CNHead"),
        p("仓库运单 11 票，账单出现运单 12 票，收费行 15 条。预期可争议金额合计 CNY 105.20；其中待匹配 1 票需补证。"),
        table(report_rows, [39*mm, 25*mm, 23*mm, 23*mm, 25*mm, 39*mm]),
        Spacer(1, 6*mm),
        p("复核建议", "CNHead"),
        p("对超收、重复收费、取消后收费、计重差异和未授权附加费逐项核验原始凭证。CNUS2610A000008 缺交运记录，先补证再判断；缺基础费不计入追回额。人工登记争议前，应确认合同版本、计重与冲销引用。")])
    print(f"Generated {len(list(OUT.iterdir()))} files in {OUT}")


if __name__ == "__main__":
    main()
