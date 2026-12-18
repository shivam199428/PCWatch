package com.pcwatch.backend.inventory;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
public class PcInventoryRepository {

    private static final Map<String, String> SORT_COLUMNS = Map.of(
            "hostname", "p.hostname",
            "ipAddress", "p.ip_address",
            "assetNumber", "p.asset_number",
            "osFamily", "p.os_family",
            "updatedAt", "p.updated_at",
            "createdAt", "p.created_at"
    );

    private final JdbcTemplate jdbcTemplate;

    public PcInventoryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<PcDtos.PcDetailDto> findById(UUID pcId) {
        List<PcDtos.PcDetailDto> list = jdbcTemplate.query(
                """
                SELECT p.pc_id, p.asset_number, p.serial_number, p.manufacturer, p.model,
                       p.hostname, HOST(p.ip_address) AS ip_address, p.mac_address::text AS mac_address,
                       p.os_family, p.os_name, p.os_version,
                       p.department_id, d.code AS dept_code,
                       p.location_id, l.code AS loc_code,
                       p.assigned_user, p.registration_source, p.ip_conflict,
                       p.is_excluded_from_power_mgmt, p.exclusion_reason, p.is_active,
                       p.remarks, p.created_by, p.updated_by, p.created_at, p.updated_at
                FROM pc_master p
                LEFT JOIN pc_department d ON d.department_id = p.department_id
                LEFT JOIN pc_location l ON l.location_id = p.location_id
                WHERE p.pc_id = ?
                """,
                (rs, rowNum) -> new PcDtos.PcDetailDto(
                        rs.getObject("pc_id", UUID.class),
                        rs.getString("asset_number"),
                        rs.getString("serial_number"),
                        rs.getString("manufacturer"),
                        rs.getString("model"),
                        rs.getString("hostname"),
                        rs.getString("ip_address"),
                        rs.getString("mac_address"),
                        OsFamily.valueOf(rs.getString("os_family")),
                        rs.getString("os_name"),
                        rs.getString("os_version"),
                        rs.getObject("department_id", UUID.class),
                        rs.getString("dept_code"),
                        rs.getObject("location_id", UUID.class),
                        rs.getString("loc_code"),
                        rs.getString("assigned_user"),
                        RegistrationSource.valueOf(rs.getString("registration_source")),
                        rs.getBoolean("ip_conflict"),
                        rs.getBoolean("is_excluded_from_power_mgmt"),
                        rs.getString("exclusion_reason"),
                        rs.getBoolean("is_active"),
                        rs.getString("remarks"),
                        rs.getObject("created_by", UUID.class),
                        rs.getObject("updated_by", UUID.class),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("updated_at").toInstant()),
                pcId);
        return list.stream().findFirst();
    }

    public PcDtos.PagedResponse<PcDtos.PcSummaryDto> search(String search,
                                                            UUID departmentId,
                                                            UUID locationId,
                                                            OsFamily osFamily,
                                                            Boolean active,
                                                            int page,
                                                            int size,
                                                            String sortField,
                                                            String sortDir) {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> params = new ArrayList<>();

        if (search != null && !search.isBlank()) {
            String like = "%" + search.trim().toLowerCase() + "%";
            where.append("""
                     AND (LOWER(p.hostname) LIKE ?
                          OR LOWER(HOST(p.ip_address)) LIKE ?
                          OR LOWER(p.asset_number) LIKE ?
                          OR LOWER(p.serial_number) LIKE ?
                          OR LOWER(p.assigned_user) LIKE ?)
                    """);
            params.add(like);
            params.add(like);
            params.add(like);
            params.add(like);
            params.add(like);
        }
        if (departmentId != null) {
            where.append(" AND p.department_id = ?");
            params.add(departmentId);
        }
        if (locationId != null) {
            where.append(" AND p.location_id = ?");
            params.add(locationId);
        }
        if (osFamily != null) {
            where.append(" AND p.os_family = ?");
            params.add(osFamily.name());
        }
        if (active != null) {
            where.append(" AND p.is_active = ?");
            params.add(active);
        }

        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pc_master p" + where,
                Long.class,
                params.toArray());
        long totalElements = total != null ? total : 0L;

        String orderCol = SORT_COLUMNS.getOrDefault(sortField, "p.updated_at");
        String dir = "asc".equalsIgnoreCase(sortDir) ? "ASC" : "DESC";

        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, 200));
        int offset = safePage * safeSize;

        List<Object> dataParams = new ArrayList<>(params);
        dataParams.add(safeSize);
        dataParams.add(offset);

        List<PcDtos.PcSummaryDto> content = jdbcTemplate.query(
                """
                SELECT p.pc_id, p.hostname, HOST(p.ip_address) AS ip_address, p.mac_address::text AS mac_address,
                       p.asset_number, p.serial_number, p.os_family, p.os_name,
                       p.department_id, d.code AS dept_code,
                       p.location_id, l.code AS loc_code,
                       p.assigned_user, p.registration_source, p.ip_conflict, p.is_active, p.updated_at
                FROM pc_master p
                LEFT JOIN pc_department d ON d.department_id = p.department_id
                LEFT JOIN pc_location l ON l.location_id = p.location_id
                """ + where + " ORDER BY " + orderCol + " " + dir + " LIMIT ? OFFSET ?",
                (rs, rowNum) -> new PcDtos.PcSummaryDto(
                        rs.getObject("pc_id", UUID.class),
                        rs.getString("hostname"),
                        rs.getString("ip_address"),
                        rs.getString("mac_address"),
                        rs.getString("asset_number"),
                        rs.getString("serial_number"),
                        OsFamily.valueOf(rs.getString("os_family")),
                        rs.getString("os_name"),
                        rs.getObject("department_id", UUID.class),
                        rs.getString("dept_code"),
                        rs.getObject("location_id", UUID.class),
                        rs.getString("loc_code"),
                        rs.getString("assigned_user"),
                        RegistrationSource.valueOf(rs.getString("registration_source")),
                        rs.getBoolean("ip_conflict"),
                        rs.getBoolean("is_active"),
                        rs.getTimestamp("updated_at").toInstant()),
                dataParams.toArray());

        int totalPages = (int) Math.ceil((double) totalElements / safeSize);
        return new PcDtos.PagedResponse<>(content, safePage, safeSize, totalElements, totalPages);
    }

    public PcDtos.PcStatsDto getStats(UUID departmentId) {
        String filter = departmentId != null ? " WHERE department_id = ?" : "";
        Object[] args = departmentId != null ? new Object[]{departmentId} : new Object[]{};
        return jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) AS total_pcs,
                       COUNT(*) FILTER (WHERE is_active = TRUE) AS active_pcs,
                       COUNT(*) FILTER (WHERE is_active = FALSE) AS inactive_pcs,
                       COUNT(*) FILTER (WHERE os_family = 'WINDOWS') AS windows_pcs,
                       COUNT(*) FILTER (WHERE os_family = 'LINUX') AS linux_pcs,
                       COUNT(*) FILTER (WHERE ip_conflict = TRUE) AS ip_conflict_pcs
                FROM pc_master
                """ + filter,
                (rs, rowNum) -> new PcDtos.PcStatsDto(
                        rs.getLong("total_pcs"),
                        rs.getLong("active_pcs"),
                        rs.getLong("inactive_pcs"),
                        rs.getLong("windows_pcs"),
                        rs.getLong("linux_pcs"),
                        rs.getLong("ip_conflict_pcs")),
                args);
    }

    public boolean existsByAssetNumber(String assetNumber, UUID excludePcId) {
        if (assetNumber == null) return false;
        Integer count = excludePcId == null
                ? jdbcTemplate.queryForObject("SELECT COUNT(*) FROM pc_master WHERE asset_number = ?", Integer.class, assetNumber)
                : jdbcTemplate.queryForObject("SELECT COUNT(*) FROM pc_master WHERE asset_number = ? AND pc_id <> ?", Integer.class, assetNumber, excludePcId);
        return count != null && count > 0;
    }

    public boolean existsBySerialNumber(String serialNumber, UUID excludePcId) {
        if (serialNumber == null) return false;
        Integer count = excludePcId == null
                ? jdbcTemplate.queryForObject("SELECT COUNT(*) FROM pc_master WHERE serial_number = ?", Integer.class, serialNumber)
                : jdbcTemplate.queryForObject("SELECT COUNT(*) FROM pc_master WHERE serial_number = ? AND pc_id <> ?", Integer.class, serialNumber, excludePcId);
        return count != null && count > 0;
    }

    public boolean existsActiveIp(String ipAddress, UUID excludePcId) {
        if (ipAddress == null) return false;
        Integer count = excludePcId == null
                ? jdbcTemplate.queryForObject("SELECT COUNT(*) FROM pc_master WHERE ip_address = CAST(? AS INET) AND is_active = TRUE", Integer.class, ipAddress)
                : jdbcTemplate.queryForObject("SELECT COUNT(*) FROM pc_master WHERE ip_address = CAST(? AS INET) AND is_active = TRUE AND pc_id <> ?", Integer.class, ipAddress, excludePcId);
        return count != null && count > 0;
    }

    public void insertPc(UUID pcId,
                         String assetNumber,
                         String serialNumber,
                         String manufacturer,
                         String model,
                         String hostname,
                         String ipAddress,
                         String macAddress,
                         OsFamily osFamily,
                         String osName,
                         String osVersion,
                         UUID departmentId,
                         UUID locationId,
                         String assignedUser,
                         RegistrationSource source,
                         boolean ipConflict,
                         boolean excludedFromPowerMgmt,
                         String exclusionReason,
                         String remarks,
                         UUID createdBy,
                         Instant now) {
        jdbcTemplate.update(
                """
                INSERT INTO pc_master
                    (pc_id, asset_number, serial_number, manufacturer, model, hostname,
                     ip_address, mac_address, os_family, os_name, os_version,
                     department_id, location_id, assigned_user, registration_source,
                     ip_conflict, is_excluded_from_power_mgmt, exclusion_reason, is_active,
                     remarks, created_by, updated_by, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, CAST(? AS INET), CAST(? AS MACADDR), ?, ?, ?,
                        ?, ?, ?, ?, ?, ?, ?, TRUE, ?, ?, ?, ?, ?)
                """,
                pcId, assetNumber, serialNumber, manufacturer, model, hostname,
                ipAddress, macAddress, osFamily.name(), osName, osVersion,
                departmentId, locationId, assignedUser, source.name(),
                ipConflict, excludedFromPowerMgmt, exclusionReason,
                remarks, createdBy, createdBy, Timestamp.from(now), Timestamp.from(now));
    }

    public void updatePc(UUID pcId,
                         String assetNumber,
                         String serialNumber,
                         String manufacturer,
                         String model,
                         String hostname,
                         String ipAddress,
                         String macAddress,
                         OsFamily osFamily,
                         String osName,
                         String osVersion,
                         UUID departmentId,
                         UUID locationId,
                         String assignedUser,
                         boolean ipConflict,
                         boolean excludedFromPowerMgmt,
                         String exclusionReason,
                         boolean active,
                         String remarks,
                         UUID updatedBy,
                         Instant now) {
        jdbcTemplate.update(
                """
                UPDATE pc_master
                SET asset_number = ?, serial_number = ?, manufacturer = ?, model = ?, hostname = ?,
                    ip_address = CAST(? AS INET), mac_address = CAST(? AS MACADDR),
                    os_family = ?, os_name = ?, os_version = ?,
                    department_id = ?, location_id = ?, assigned_user = ?,
                    ip_conflict = ?, is_excluded_from_power_mgmt = ?, exclusion_reason = ?,
                    is_active = ?, remarks = ?, updated_by = ?, updated_at = ?
                WHERE pc_id = ?
                """,
                assetNumber, serialNumber, manufacturer, model, hostname,
                ipAddress, macAddress, osFamily.name(), osName, osVersion,
                departmentId, locationId, assignedUser,
                ipConflict, excludedFromPowerMgmt, exclusionReason,
                active, remarks, updatedBy, Timestamp.from(now), pcId);
    }

    public boolean departmentExists(UUID departmentId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pc_department WHERE department_id = ?", Integer.class, departmentId);
        return count != null && count > 0;
    }

    public Optional<UUID> findDepartmentIdByCode(String code) {
        List<UUID> ids = jdbcTemplate.queryForList(
                "SELECT department_id FROM pc_department WHERE UPPER(code) = UPPER(?)",
                UUID.class, code);
        return ids.stream().findFirst();
    }

    public List<PcDtos.DepartmentDto> listDepartments() {
        return jdbcTemplate.query(
                "SELECT department_id, code, name, created_at FROM pc_department ORDER BY code ASC",
                (rs, rowNum) -> new PcDtos.DepartmentDto(
                        rs.getObject("department_id", UUID.class),
                        rs.getString("code"),
                        rs.getString("name"),
                        rs.getTimestamp("created_at").toInstant()));
    }

    public void insertDepartment(UUID id, String code, String name, Instant now) {
        jdbcTemplate.update(
                "INSERT INTO pc_department (department_id, code, name, created_at) VALUES (?, ?, ?, ?)",
                id, code, name, Timestamp.from(now));
    }

    public boolean locationExists(UUID locationId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pc_location WHERE location_id = ?", Integer.class, locationId);
        return count != null && count > 0;
    }

    public Optional<UUID> findLocationIdByCode(String code) {
        List<UUID> ids = jdbcTemplate.queryForList(
                "SELECT location_id FROM pc_location WHERE UPPER(code) = UPPER(?)",
                UUID.class, code);
        return ids.stream().findFirst();
    }

    public List<PcDtos.LocationDto> listLocations() {
        return jdbcTemplate.query(
                "SELECT location_id, code, name, timezone, created_at FROM pc_location ORDER BY code ASC",
                (rs, rowNum) -> new PcDtos.LocationDto(
                        rs.getObject("location_id", UUID.class),
                        rs.getString("code"),
                        rs.getString("name"),
                        rs.getString("timezone"),
                        rs.getTimestamp("created_at").toInstant()));
    }

    public void insertLocation(UUID id, String code, String name, String timezone, Instant now) {
        jdbcTemplate.update(
                "INSERT INTO pc_location (location_id, code, name, timezone, created_at) VALUES (?, ?, ?, ?, ?)",
                id, code, name, timezone, Timestamp.from(now));
    }
}
