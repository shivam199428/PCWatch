package com.pcwatch.backend.excelimport;

import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class ExcelParserService {

    public static final int MAX_ROWS = 10_000;
    public static final int MAX_COLUMNS = 50;
    public static final long MAX_BYTES = 10L * 1024 * 1024;

    private static final Map<String, List<String>> FIELD_ALIASES = Map.ofEntries(
            Map.entry("ipAddress", List.of("ip", "ipaddress", "ip_address", "ip address", "ipv4")),
            Map.entry("hostname", List.of("hostname", "host", "host_name", "computer_name", "pc_name")),
            Map.entry("macAddress", List.of("mac", "macaddress", "mac_address", "mac address")),
            Map.entry("assetNumber", List.of("asset", "assetnumber", "asset_number", "asset_tag", "asset tag")),
            Map.entry("serialNumber", List.of("serial", "serialnumber", "serial_number", "serial number")),
            Map.entry("manufacturer", List.of("manufacturer", "vendor", "make")),
            Map.entry("model", List.of("model", "device_model")),
            Map.entry("osFamily", List.of("os", "osfamily", "os_family", "operating_system", "operating system")),
            Map.entry("osName", List.of("osname", "os_name", "os name")),
            Map.entry("osVersion", List.of("osversion", "os_version", "os version")),
            Map.entry("departmentCode", List.of("department", "departmentcode", "department_code", "dept", "dept_code")),
            Map.entry("locationCode", List.of("location", "locationcode", "location_code", "loc", "site")),
            Map.entry("assignedUser", List.of("user", "assigneduser", "assigned_user", "owner")),
            Map.entry("remarks", List.of("remarks", "notes", "comment", "comments"))
    );

    public List<RawRow> parse(String fileName, byte[] content, Map<String, String> customMapping) {
        if (content == null || content.length == 0) {
            throw new IllegalArgumentException("Uploaded file is empty");
        }
        if (content.length > MAX_BYTES) {
            throw new IllegalArgumentException("Uploaded file exceeds 10 MB limit");
        }
        String lower = fileName != null ? fileName.toLowerCase(Locale.ROOT) : "";
        if (lower.endsWith(".xlsx")) {
            validateXlsxMagicBytes(content);
            return parseXlsx(content, customMapping);
        }
        if (lower.endsWith(".csv")) {
            return parseCsv(content, customMapping);
        }
        throw new IllegalArgumentException("Unsupported file format; only .xlsx and .csv are supported");
    }

    private static void validateXlsxMagicBytes(byte[] content) {
        if (content.length < 4 || content[0] != 0x50 || content[1] != 0x4B || content[2] != 0x03 || content[3] != 0x04) {
            throw new IllegalArgumentException("Invalid .xlsx file signature");
        }
    }

    private List<RawRow> parseXlsx(byte[] content, Map<String, String> customMapping) {
        double prevRatio = ZipSecureFile.getMinInflateRatio();
        ZipSecureFile.setMinInflateRatio(0.01);
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(content))) {
            if (workbook.getNumberOfSheets() == 0) {
                throw new IllegalArgumentException("Workbook contains no worksheets");
            }
            Sheet sheet = workbook.getSheetAt(0);
            int lastRowNum = sheet.getLastRowNum();
            if (lastRowNum > MAX_ROWS) {
                throw new IllegalArgumentException("Workbook exceeds maximum row limit of " + MAX_ROWS);
            }
            Row headerRow = sheet.getRow(sheet.getFirstRowNum());
            if (headerRow == null) {
                throw new IllegalArgumentException("Missing header row in worksheet");
            }

            DataFormatter formatter = new DataFormatter(Locale.ROOT);
            int colCount = Math.min(headerRow.getLastCellNum(), MAX_COLUMNS);
            if (headerRow.getLastCellNum() > MAX_COLUMNS) {
                throw new IllegalArgumentException("Worksheet exceeds maximum column limit of " + MAX_COLUMNS);
            }

            Map<Integer, String> colIndexToField = mapHeaders(readXlsxHeaders(headerRow, colCount, formatter), customMapping);
            List<RawRow> rows = new ArrayList<>();

            for (int r = sheet.getFirstRowNum() + 1; r <= lastRowNum; r++) {
                Row row = sheet.getRow(r);
                if (row == null) {
                    continue;
                }
                Map<String, String> fields = new LinkedHashMap<>();
                boolean nonEmpty = false;
                for (Map.Entry<Integer, String> entry : colIndexToField.entrySet()) {
                    Cell cell = row.getCell(entry.getKey());
                    String val = readCellValue(cell, formatter);
                    if (val != null && !val.isBlank()) {
                        nonEmpty = true;
                        fields.put(entry.getValue(), val.trim());
                    }
                }
                if (nonEmpty) {
                    rows.add(new RawRow(r + 1, fields));
                }
            }
            return rows;
        } catch (IOException ex) {
            throw new IllegalArgumentException("Malformed .xlsx workbook: " + ex.getMessage(), ex);
        } finally {
            ZipSecureFile.setMinInflateRatio(prevRatio);
        }
    }

    private List<RawRow> parseCsv(byte[] content, Map<String, String> customMapping) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new ByteArrayInputStream(content), StandardCharsets.UTF_8))) {
            String headerLine = reader.readLine();
            if (headerLine == null || headerLine.isBlank()) {
                throw new IllegalArgumentException("CSV file is missing a header row");
            }
            List<String> headers = splitCsvLine(headerLine);
            if (headers.size() > MAX_COLUMNS) {
                throw new IllegalArgumentException("CSV exceeds maximum column limit of " + MAX_COLUMNS);
            }
            Map<Integer, String> colIndexToField = mapHeaders(headers, customMapping);

            List<RawRow> rows = new ArrayList<>();
            String line;
            int rowNumber = 1;
            while ((line = reader.readLine()) != null) {
                rowNumber++;
                if (rowNumber > MAX_ROWS + 1) {
                    throw new IllegalArgumentException("CSV exceeds maximum row limit of " + MAX_ROWS);
                }
                if (line.isBlank()) {
                    continue;
                }
                List<String> cols = splitCsvLine(line);
                Map<String, String> fields = new LinkedHashMap<>();
                boolean nonEmpty = false;
                for (Map.Entry<Integer, String> entry : colIndexToField.entrySet()) {
                    int idx = entry.getKey();
                    if (idx < cols.size()) {
                        String val = cols.get(idx).trim();
                        if (!val.isEmpty()) {
                            nonEmpty = true;
                            fields.put(entry.getValue(), val);
                        }
                    }
                }
                if (nonEmpty) {
                    rows.add(new RawRow(rowNumber, fields));
                }
            }
            return rows;
        } catch (IOException ex) {
            throw new IllegalArgumentException("Failed to read CSV file", ex);
        }
    }

    private static List<String> readXlsxHeaders(Row headerRow, int colCount, DataFormatter formatter) {
        List<String> headers = new ArrayList<>();
        for (int c = 0; c < colCount; c++) {
            headers.add(readCellValue(headerRow.getCell(c), formatter));
        }
        return headers;
    }

    private static String readCellValue(Cell cell, DataFormatter formatter) {
        if (cell == null || cell.getCellType() == CellType.BLANK) {
            return null;
        }
        if (cell.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) {
            return cell.getDateCellValue().toInstant().atOffset(ZoneOffset.UTC).toLocalDate().toString();
        }
        if (cell.getCellType() == CellType.FORMULA) {
            return formatter.formatCellValue(cell);
        }
        return formatter.formatCellValue(cell);
    }

    private static Map<Integer, String> mapHeaders(List<String> headers, Map<String, String> customMapping) {
        Map<String, String> normalizedCustom = new LinkedHashMap<>();
        if (customMapping != null) {
            for (Map.Entry<String, String> e : customMapping.entrySet()) {
                if (e.getValue() != null) {
                    normalizedCustom.put(e.getValue().trim().toLowerCase(Locale.ROOT), e.getKey());
                }
            }
        }

        Map<Integer, String> result = new LinkedHashMap<>();
        for (int i = 0; i < headers.size(); i++) {
            String rawHeader = headers.get(i);
            if (rawHeader == null || rawHeader.isBlank()) {
                continue;
            }
            String norm = rawHeader.trim().toLowerCase(Locale.ROOT);
            if (normalizedCustom.containsKey(norm)) {
                result.put(i, normalizedCustom.get(norm));
                continue;
            }
            for (Map.Entry<String, List<String>> aliasEntry : FIELD_ALIASES.entrySet()) {
                if (aliasEntry.getValue().contains(norm)) {
                    result.put(i, aliasEntry.getKey());
                    break;
                }
            }
        }
        if (!result.containsValue("ipAddress")) {
            throw new IllegalArgumentException("Required column 'ipAddress' (or IP header) is missing");
        }
        return result;
    }

    private static List<String> splitCsvLine(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                inQuotes = !inQuotes;
            } else if (ch == ',' && !inQuotes) {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        out.add(cur.toString());
        return out;
    }

    public record RawRow(int rowNumber, Map<String, String> fields) {
    }
}
