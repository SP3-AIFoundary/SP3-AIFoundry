package com.sp3.foundry.platform.governance;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sp3.foundry.platform.governance.AuditDtos.AuditEntry;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * CSV for the audit export: RFC 4180 quoting, UTF-8 with a byte-order mark so that Excel reads it right, and protection against
 * spreadsheet formula injection (a cell that starts with = + - @ tab or CR gets a leading apostrophe).
 */
final class AuditCsv {

    private static final String HEADER = "occurredAt,actorName,actorKind,action,resourceType,resourceId,outcome,traceId,details";

    private AuditCsv() {}

    static byte[] write(List<AuditEntry> rows, ObjectMapper mapper) {
        StringBuilder sb = new StringBuilder("\uFEFF").append(HEADER).append("\r\n");
        for (AuditEntry e : rows) {
            sb.append(cell(e.occurredAt().toString())).append(',').append(cell(e.actorName())).append(',').append(cell(e.actorKind()))
                    .append(',').append(cell(e.action())).append(',').append(cell(e.resourceType())).append(',')
                    .append(cell(e.resourceId())).append(',').append(cell(e.outcome())).append(',').append(cell(e.traceId())).append(',')
                    .append(cell(json(e, mapper))).append("\r\n");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String json(AuditEntry e, ObjectMapper mapper) {
        try {
            return e.details() == null || e.details().isEmpty() ? "" : mapper.writeValueAsString(e.details());
        } catch (JsonProcessingException ex) {
            return "";
        }
    }

    static String cell(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        String v = value;
        char first = v.charAt(0);
        if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
            v = "'" + v;
        }
        if (v.contains(",") || v.contains("\"") || v.contains("\n") || v.contains("\r")) {
            return "\"" + v.replace("\"", "\"\"") + "\"";
        }
        return v;
    }
}
