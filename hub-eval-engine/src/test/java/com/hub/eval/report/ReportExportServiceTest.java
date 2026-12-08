package com.hub.eval.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hub.core.vo.report.EvalReportVO;
import com.hub.core.vo.report.ReportMetricVO;
import com.hub.core.vo.report.ReportMetricValueVO;
import com.hub.core.vo.report.ReportUsageVO;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.mock.env.MockEnvironment;

/** 校验导出文件可被各自格式的读取器正确解析。 */
class ReportExportServiceTest {

    /** 同一报告的格式生成器。 */
    private final ReportExportService exports = new ReportExportService(new MockEnvironment());

    /**
     * 校验 Markdown 转义，Excel 保留数值类型及未知值。
     *
     * @throws Exception 工作簿解析或样例写出失败时抛出。
     */
    @Test
    void exportsStructuredMarkdownAndWorkbook() throws Exception {
        byte[] md = exports.export(report(), "md");
        String text = new String(md, StandardCharsets.UTF_8);
        assertTrue(text.contains("回归评测 \\| 验证"));
        assertTrue(text.contains("[0.6, 0.9]"));
        byte[] excel = exports.export(report(), "xlsx");
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(excel))) {
            var metrics = workbook.getSheet("指标");
            assertTrue(metrics.getPaneInformation().isFreezePane());
            assertEquals(CellType.NUMERIC, metrics.getRow(1).getCell(4).getCellType());
            assertEquals(0.75, metrics.getRow(1).getCell(4).getNumericCellValue());
            assertEquals(CellType.BLANK, workbook.getSheet("概览").getRow(7).getCell(1).getCellType());
        }
        save("report.md", md);
        save("report.xlsx", excel);
    }

    /**
     * 用已部署的中文字体确认 PDF 中的中文可读、置信区间未丢失。
     *
     * @throws Exception PDF 解析或样例写出失败时抛出。
     */
    @Test
    @EnabledIfEnvironmentVariable(named = "HUB_IT_REPORT_PDF_FONT", matches = ".+")
    void embedsReadableChinesePdfText() throws Exception {
        var environment = new MockEnvironment().withProperty(
                "hub.reporting.pdf-font", System.getenv("HUB_IT_REPORT_PDF_FONT"));
        byte[] bytes = new ReportExportService(environment).export(report(), "pdf");
        try (var document = Loader.loadPDF(bytes)) {
            assertEquals(1, document.getNumberOfPages());
            String text = new PDFTextStripper().getText(document);
            assertTrue(text.contains("评测报告"));
            assertTrue(text.contains("文本准确率"));
            assertTrue(text.contains("[0.6, 0.9]"));
        }
        save("report.pdf", bytes);
    }

    /**
     * 构造含中文名称、真实数值及未知成本的报告。
     *
     * @return 测试报告。
     */
    private EvalReportVO report() {
        var values = List.of(new ReportMetricValueVO("target-a", "被测版本甲", 0.75, 0.6, 0.9));
        return new EvalReportVO("eval-task", "回归评测 | 验证", OffsetDateTime.parse("2026-12-08T08:30:00+08:00"),
                List.of(new ReportMetricVO("score", "文本准确率", "分", true, values)),
                new ReportUsageVO(42L, 34L, 0.25, null, "USD"));
    }

    /**
     * 为本地人工渲染检查留出临时导出样例。
     *
     * @param name 文件名。
     * @param bytes 导出文件。
     * @throws Exception 无法创建样例时抛出。
     */
    private void save(String name, byte[] bytes) throws Exception {
        String folder = System.getenv("HUB_IT_REPORT_EXPORT_DIR");
        if (folder != null) {
            var directory = Files.createDirectories(Path.of(folder));
            Files.write(directory.resolve(name), bytes);
        }
    }
}
