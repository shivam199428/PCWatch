package com.pcwatch.backend.report;

import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.List;

@Service
public class CsvExportService {

    public void writeCsv(OutputStream out, List<String> columns, List<List<Object>> rows) throws IOException {
        try (Writer writer = new OutputStreamWriter(out, StandardCharsets.UTF_8)) {
            writeRow(writer, columns.stream().map(c -> (Object) c).toList());
            for (List<Object> row : rows) {
                writeRow(writer, row);
            }
            writer.flush();
        }
    }

    private static void writeRow(Writer writer, List<Object> cells) throws IOException {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                writer.write(',');
            }
            writer.write(formatCsvCell(cells.get(i)));
        }
        writer.write("\r\n");
    }

    public static String formatCsvCell(Object value) {
        if (value == null) {
            return "";
        }
        String raw = value.toString();
        String safe = (value instanceof Number) ? raw : SpreadsheetSanitizer.sanitizeCell(raw);
        boolean needsQuotes = safe.indexOf(',') >= 0
                || safe.indexOf('"') >= 0
                || safe.indexOf('\n') >= 0
                || safe.indexOf('\r') >= 0;
        if (!needsQuotes) {
            return safe;
        }
        return "\"" + safe.replace("\"", "\"\"") + "\"";
    }
}
