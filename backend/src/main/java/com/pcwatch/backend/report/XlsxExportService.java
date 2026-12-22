package com.pcwatch.backend.report;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.DataFormat;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStream;
import java.time.Instant;
import java.util.List;

@Service
public class XlsxExportService {

    public void writeXlsx(OutputStream out,
                          ReportDtos.ReportCategory category,
                          ReportDtos.ReportFilter filter,
                          Instant generatedAt,
                          List<String> columns,
                          List<List<Object>> rows) throws IOException {
        SXSSFWorkbook wb = new SXSSFWorkbook(100);
        wb.setCompressTempFiles(true);
        try {
            Font boldFont = wb.createFont();
            boldFont.setBold(true);

            CellStyle headerStyle = wb.createCellStyle();
            headerStyle.setFont(boldFont);

            DataFormat df = wb.createDataFormat();
            CellStyle intStyle = wb.createCellStyle();
            intStyle.setDataFormat(df.getFormat("#,##0"));

            CellStyle decimalStyle = wb.createCellStyle();
            decimalStyle.setDataFormat(df.getFormat("#,##0.00"));

            CellStyle pctStyle = wb.createCellStyle();
            pctStyle.setDataFormat(df.getFormat("0.00\"%\""));

            // 1. Metadata / Summary Sheet
            Sheet summary = wb.createSheet("Summary");
            writeMetaRow(summary, 0, "Report Title", category.displayName(), headerStyle);
            writeMetaRow(summary, 1, "Category", category.name(), headerStyle);
            writeMetaRow(summary, 2, "Generated At (UTC)", generatedAt.toString(), headerStyle);
            writeMetaRow(summary, 3, "Reporting Period", filter.fromDate() + " to " + filter.toDate(), headerStyle);
            writeMetaRow(summary, 4, "Reporting Timezone", filter.timezone(), headerStyle);
            writeMetaRow(summary, 5, "Total Exported Rows", String.valueOf(rows.size()), headerStyle);
            summary.setColumnWidth(0, 26 * 256);
            summary.setColumnWidth(1, 48 * 256);

            // 2. Data Sheet
            SXSSFSheet dataSheet = wb.createSheet(category.fileSlug());
            dataSheet.trackAllColumnsForAutoSizing();

            Row headerRow = dataSheet.createRow(0);
            for (int c = 0; c < columns.size(); c++) {
                Cell cell = headerRow.createCell(c);
                cell.setCellValue(SpreadsheetSanitizer.sanitizeCell(columns.get(c)));
                cell.setCellStyle(headerStyle);
            }
            dataSheet.createFreezePane(0, 1);

            for (int r = 0; r < rows.size(); r++) {
                Row row = dataSheet.createRow(r + 1);
                List<Object> vals = rows.get(r);
                for (int c = 0; c < vals.size(); c++) {
                    Cell cell = row.createCell(c);
                    Object v = vals.get(c);
                    if (v == null) {
                        cell.setCellValue("");
                    } else if (v instanceof Integer || v instanceof Long) {
                        cell.setCellValue(((Number) v).doubleValue());
                        cell.setCellStyle(intStyle);
                    } else if (v instanceof Number num) {
                        cell.setCellValue(num.doubleValue());
                        String colName = c < columns.size() ? columns.get(c) : "";
                        cell.setCellStyle(colName.contains("(%)") ? pctStyle : decimalStyle);
                    } else {
                        // Never write untrusted text as a formula
                        cell.setCellValue(SpreadsheetSanitizer.sanitizeCell(v.toString()));
                    }
                }
            }

            if (!columns.isEmpty()) {
                int lastRow = Math.max(1, rows.size());
                dataSheet.setAutoFilter(new CellRangeAddress(0, lastRow, 0, columns.size() - 1));
                for (int c = 0; c < columns.size(); c++) {
                    int width = Math.min(48, Math.max(14, columns.get(c).length() + 4));
                    dataSheet.setColumnWidth(c, width * 256);
                }
            }

            wb.write(out);
            out.flush();
        } finally {
            wb.dispose();
            wb.close();
        }
    }

    private static void writeMetaRow(Sheet sheet, int rowIdx, String key, String value, CellStyle keyStyle) {
        Row r = sheet.createRow(rowIdx);
        Cell k = r.createCell(0);
        k.setCellValue(key);
        k.setCellStyle(keyStyle);
        r.createCell(1).setCellValue(SpreadsheetSanitizer.sanitizeCell(value));
    }
}
