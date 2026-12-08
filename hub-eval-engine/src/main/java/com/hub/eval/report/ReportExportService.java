package com.hub.eval.report;

import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.vo.report.EvalReportVO;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** 从同一经授权报告生成 Markdown、Excel 和可分页的 PDF。 */
@Component
@RequiredArgsConstructor
public class ReportExportService {

    /** 本机字体路径由部署环境配置。 */
    private final Environment environment;

    /**
     * 将真实报告编码为目标文件。
     *
     * @param report 已授权报告。
     * @param format 导出格式。
     * @return 文件字节。
     */
    public byte[] export(EvalReportVO report, String format) {
        try {
            return switch (format) {
                case "md" -> markdown(report).getBytes(StandardCharsets.UTF_8);
                case "xlsx" -> excel(report);
                case "pdf" -> pdf(report);
                default -> throw new HubException(ErrorCode.INVALID_ARGUMENT, "导出格式必须是 md、xlsx 或 pdf");
            };
        } catch (IOException | IllegalArgumentException exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "暂时无法生成评测报告导出文件");
        }
    }

    /**
     * 输出可读取、不可触发写入行为的 Markdown 表格。
     *
     * @param report 已授权报告。
     * @return UTF-8 正文。
     */
    private String markdown(EvalReportVO report) {
        var text = new StringBuilder("# ").append(escaped(report.getName())).append("\n\n")
                .append("评测任务 ").append(escaped(report.getTaskId())).append("\n\n")
                .append("生成时间 ").append(report.getGeneratedAt()).append("\n\n");
        for (var usage : overview(report)) {
            text.append("- ").append(escaped(usage.get(0).toString())).append(" ")
                    .append(escaped(display(usage.get(1)))).append('\n');
        }
        text.append("\n| 指标 | 被测对象 | 数值 | 单位 | 95% 置信区间 |\n|---|---|---:|---|---|\n");
        for (var metric : report.getMetrics()) {
            for (var value : metric.getValues()) {
                text.append("| ").append(escaped(metric.getName())).append(" | ")
                        .append(escaped(value.getSutName())).append(" | ").append(display(value.getValue()))
                        .append(" | ").append(escaped(metric.getUnit())).append(" | ")
                        .append(interval(value.getCiLow(), value.getCiHigh())).append(" |\n");
            }
        }
        return text.toString();
    }

    /**
     * 创建带类型化数值和空白未知值的工作簿。
     *
     * @param report 已授权报告。
     * @return XLSX 字节。
     * @throws IOException 写入失败。
     */
    private byte[] excel(EvalReportVO report) throws IOException {
        try (var workbook = new XSSFWorkbook(); var output = new ByteArrayOutputStream()) {
            var header = workbook.createCellStyle();
            header.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());
            header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            var heading = workbook.createFont();
            heading.setColor(IndexedColors.WHITE.getIndex());
            heading.setBold(true);
            header.setFont(heading);
            var summary = workbook.createSheet("概览");
            row(summary, 0, List.of("字段", "值")).forEach(cell -> cell.setCellStyle(header));
            row(summary, 1, List.of("评测名称", report.getName()));
            row(summary, 2, List.of("评测任务", report.getTaskId()));
            row(summary, 3, List.of("生成时间", report.getGeneratedAt().toString()));
            int index = 4;
            for (var item : overview(report)) {
                row(summary, index++, item);
            }
            summary.setColumnWidth(0, 18 * 256);
            summary.setColumnWidth(1, 48 * 256);
            summary.createFreezePane(0, 1);

            var metrics = workbook.createSheet("指标");
            row(metrics, 0, List.of("指标键", "指标", "被测对象", "被测版本", "数值", "单位",
                    "区间下界", "区间上界", "方向")).forEach(cell -> cell.setCellStyle(header));
            index = 1;
            for (var metric : report.getMetrics()) {
                for (var value : metric.getValues()) {
                    row(metrics, index++, Arrays.asList(metric.getKey(), metric.getName(), value.getSutName(),
                            value.getSutId(), value.getValue(), metric.getUnit(), value.getCiLow(), value.getCiHigh(),
                            metric.isHigherIsBetter() ? "高优" : "低优"));
                }
            }
            for (int column = 0; column < 9; column++) {
                metrics.setColumnWidth(column, (column < 4 ? 28 : 16) * 256);
            }
            metrics.createFreezePane(0, 1);
            workbook.write(output);
            return output.toByteArray();
        }
    }

    /**
     * 在 PDF 页面中展示可选择的 Unicode 文本，通过自动换行避免截断。
     *
     * @param report 已授权报告。
     * @return PDF 字节。
     * @throws IOException 字体或文档写入失败。
     */
    private byte[] pdf(EvalReportVO report) throws IOException {
        try (var document = new PDDocument(); var output = new ByteArrayOutputStream()) {
            PDFont font = loadFont(document);
            document.getDocumentInformation().setTitle(report.getName());
            var lines = new ArrayList<String>();
            lines.add("评测报告  " + report.getName());
            lines.add("评测任务  " + report.getTaskId());
            lines.add("生成时间  " + report.getGeneratedAt());
            lines.add("");
            for (var item : overview(report)) {
                lines.add(item.get(0) + "  " + display(item.get(1)));
            }
            lines.add("");
            lines.add("指标结果");
            for (var metric : report.getMetrics()) {
                lines.add("");
                lines.add(metric.getName() + "  " + metric.getUnit());
                for (var value : metric.getValues()) {
                    lines.add("  " + value.getSutName() + "  " + display(value.getValue())
                            + "    95% CI " + interval(value.getCiLow(), value.getCiHigh()));
                }
            }

            var wrapped = new ArrayList<String>();
            for (String line : lines) {
                wrap(font, line).forEach(wrapped::add);
            }
            for (int offset = 0; offset < wrapped.size(); offset += 45) {
                writePage(document, font, wrapped.subList(offset, Math.min(offset + 45, wrapped.size())), offset / 45 + 1);
            }
            document.save(output);
            return output.toByteArray();
        }
    }

    /**
     * 加载部署配置或本机已有的开源 Noto 简体中文字体。
     *
     * @param document 输出文档。
     * @return 被嵌入的字体。
     * @throws IOException 无法读取字体时抛出。
     */
    private PDFont loadFont(PDDocument document) throws IOException {
        String configured = environment.getProperty("hub.reporting.pdf-font");
        List<String> paths = configured != null && !configured.isBlank() ? List.of(configured) : List.of(
                "C:/Windows/Fonts/NotoSansSC-VF.ttf",
                "/usr/local/share/fonts/NotoSansSC-Regular.ttf",
                "/usr/share/fonts/truetype/noto/NotoSansSC-Regular.ttf");
        for (String file : paths) {
            var path = Path.of(file);
            if (Files.isRegularFile(path)) {
                try (var input = Files.newInputStream(path)) {
                    return PDType0Font.load(document, input);
                }
            }
        }
        throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "PDF 导出需要配置可嵌入的中文 TrueType 字体");
    }

    /**
     * 用字体实际宽度换行，极少量不支持的字形显示 Unicode 编码。
     *
     * @param font 实际字体。
     * @param value 一条文本。
     * @return 自动换行后的行。
     * @throws IOException 字形宽度读取失败。
     */
    private List<String> wrap(PDFont font, String value) throws IOException {
        var result = new ArrayList<String>();
        var line = new StringBuilder();
        float width = 0;
        for (int codepoint : value.codePoints().toArray()) {
            String glyph = Character.isISOControl(codepoint) ? " " : Character.toString(codepoint);
            float glyphWidth;
            try {
                glyphWidth = font.getStringWidth(glyph) * 11 / 1000;
            } catch (IllegalArgumentException exception) {
                glyph = String.format("[U+%04X]", codepoint);
                glyphWidth = font.getStringWidth(glyph) * 11 / 1000;
            }
            if (width + glyphWidth > 505 && !line.isEmpty()) {
                result.add(line.toString());
                line.setLength(0);
                width = 0;
            }
            line.append(glyph);
            width += glyphWidth;
        }
        result.add(line.toString());
        return result;
    }

    /**
     * 写入一页内容和页码。
     *
     * @param document 输出文档。
     * @param font 嵌入字体。
     * @param lines 本页文本。
     * @param pageNumber 当前页。
     * @throws IOException PDF 写入失败。
     */
    private void writePage(PDDocument document, PDFont font, List<String> lines, int pageNumber) throws IOException {
        var page = new PDPage(PDRectangle.A4);
        document.addPage(page);
        try (var stream = new PDPageContentStream(document, page)) {
            stream.beginText();
            stream.setFont(font, 11);
            stream.setLeading(16);
            stream.newLineAtOffset(45, 795);
            for (String line : lines) {
                stream.showText(line);
                stream.newLine();
            }
            stream.endText();

            stream.beginText();
            stream.setFont(font, 9);
            stream.newLineAtOffset(45, 45);
            stream.showText("评测报告  /  " + pageNumber);
            stream.endText();
        }
    }

    /**
     * 写入一行明确类型的 Excel 单元格，文本永远不作为公式执行。
     *
     * @param sheet 工作表。
     * @param index 行索引。
     * @param values 有界单元格值。
     * @return 已写创建的工作表行。
     */
    private Row row(Sheet sheet, int index, List<?> values) {
        var row = sheet.createRow(index);
        for (int column = 0; column < values.size(); column++) {
            var cell = row.createCell(column);
            Object value = values.get(column);
            if (value instanceof Number number) {
                cell.setCellValue(number.doubleValue());
            } else if (value != null) {
                cell.setCellValue(value.toString());
            }
        }
        return row;
    }

    /**
     * 汇总不同导出共用的真实计量。
     *
     * @param report 报告。
     * @return 单位与观测值。
     */
    private List<List<Object>> overview(EvalReportVO report) {
        var usage = report.getUsage();
        return List.of(Arrays.asList("输入 Token", usage.getInputTokens()),
                Arrays.asList("输出 Token", usage.getOutputTokens()),
                Arrays.asList("缓存命中率", usage.getCacheHitRate()),
                Arrays.asList("推理费用 (" + usage.getCurrency() + ")", usage.getCost()));
    }

    /**
     * 显示真实数值或未知。
     *
     * @param value 观测值。
     * @return 稳定文本。
     */
    private String display(Object value) {
        if (value instanceof Number number) {
            return new BigDecimal(number.toString()).stripTrailingZeros().toPlainString();
        }
        return value == null ? "未提供" : value.toString();
    }

    /**
     * 显示置信区间。
     *
     * @param low 下界。
     * @param high 上界。
     * @return 区间文本。
     */
    private String interval(Double low, Double high) {
        return low == null || high == null ? "未提供" : "[" + display(low) + ", " + display(high) + "]";
    }

    /**
     * 将用户可控名称安全呈现为纯 Markdown 字符。
     *
     * @param value 字符串。
     * @return 已转义文本。
     */
    private String escaped(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\\", "\\\\").replace("|", "\\|").replace("[", "\\[").replace("]", "\\]")
                .replace("*", "\\*").replace("`", "\\`").replace('\r', ' ').replace('\n', ' ');
    }
}
