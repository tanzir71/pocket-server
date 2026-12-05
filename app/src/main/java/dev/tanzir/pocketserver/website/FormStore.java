package dev.tanzir.pocketserver.website;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Storage abstraction for website form submissions (backed by Android SQLite in production
 * and sqlite-jdbc in JVM tests).
 */
public interface FormStore {
    int MAX_SUBMISSIONS_PER_SHARE = 5_000;

    record Submission(
            long id,
            String shareId,
            String form,
            long created,
            Map<String, String> fields,
            String client,
            String userAgent,
            boolean read
    ) {
        public String senderDisplay() {
            String name = fields.get("name");
            if (name != null && !name.isBlank()) return name.trim();
            String email = fields.get("email");
            if (email != null && !email.isBlank()) return email.trim();
            return "someone";
        }
    }

    long insert(String shareId, String form, long created, Map<String, String> fields,
                String maskedClient, String userAgent);

    List<Submission> list(String shareId, int limit);

    int countUnread(String shareId);

    void markRead(long id);

    void delete(long id);

    void deleteAllForShare(String shareId);

    static String toCsv(List<Submission> submissions) {
        Set<String> fieldKeys = new LinkedHashSet<>();
        for (Submission s : submissions) {
            fieldKeys.addAll(s.fields().keySet());
        }
        List<String> headers = new ArrayList<>();
        headers.add("id");
        headers.add("form");
        headers.add("created");
        headers.add("client");
        headers.addAll(fieldKeys);

        StringBuilder sb = new StringBuilder();
        appendCsvRow(sb, headers);
        for (Submission s : submissions) {
            List<String> row = new ArrayList<>(headers.size());
            row.add(String.valueOf(s.id()));
            row.add(s.form());
            row.add(String.valueOf(s.created()));
            row.add(s.client() == null ? "" : s.client());
            for (String k : fieldKeys) {
                row.add(s.fields().getOrDefault(k, ""));
            }
            appendCsvRow(sb, row);
        }
        return sb.toString();
    }

    private static void appendCsvRow(StringBuilder sb, List<String> cols) {
        for (int i = 0; i < cols.size(); i++) {
            if (i > 0) sb.append(',');
            String val = cols.get(i) == null ? "" : cols.get(i);
            if (val.contains(",") || val.contains("\"") || val.contains("\n") || val.contains("\r")) {
                sb.append('"').append(val.replace("\"", "\"\"")).append('"');
            } else {
                sb.append(val);
            }
        }
        sb.append('\n');
    }
}
