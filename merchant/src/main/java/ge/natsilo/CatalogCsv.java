package ge.natsilo;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/** Loads the bundled mock catalog. Each CSV record occupies one physical line. */
final class CatalogCsv {
    private static final List<String> HEADER = List.of(
            "merchant_id", "offer_id", "name", "oem_code", "sku", "brand",
            "catalog_type", "description_ka", "delivery_days", "stock", "unit_price_tetri"
    );

    record Entry(String merchant, String id, String name, String oem, String sku, String brand,
                 String type, String description, Integer deliveryDays, int stock, long price) {}

    static List<Entry> read(InputStream input) throws IOException {
        try (var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            String header = reader.readLine();
            if (header == null || !HEADER.equals(fields(header.replaceFirst("^\uFEFF", "")))) {
                throw new IOException("Unexpected mock catalog CSV header");
            }
            var entries = new ArrayList<Entry>();
            var ids = new HashSet<String>();
            String line;
            int lineNumber = 1;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                if (line.isBlank()) continue;
                try {
                    var row = fields(line);
                    if (row.size() != HEADER.size()) throw new IllegalArgumentException("column count");
                    String merchant = row.get(0);
                    String id = row.get(1);
                    String name = row.get(2).strip();
                    String oem = code(row.get(3));
                    String sku = code(row.get(4));
                    String type = row.get(6);
                    Integer days = row.get(8).isBlank() ? null : Integer.valueOf(row.get(8));
                    int stock = Integer.parseInt(row.get(9));
                    long price = Long.parseLong(row.get(10));
                    if (!merchant.matches("[ABC]") || !id.matches(merchant + "-[1-9][0-9]*")
                            || !ids.add(id) || name.isEmpty() || !type.matches("ORIGINAL|ANALOG|")
                            || !oem.matches("[A-Z0-9./]{0,40}") || !sku.matches("[A-Z0-9./]{0,40}")
                            || stock < 0 || price < 1 || price > 1_000_000
                            || days != null && (days < 1 || days > 365)) {
                        throw new IllegalArgumentException("invalid offer");
                    }
                    entries.add(new Entry(merchant, id, name, oem, sku, row.get(5), type,
                            row.get(7), days, stock, price));
                } catch (IllegalArgumentException invalid) {
                    throw new IOException("Invalid mock catalog row " + lineNumber, invalid);
                }
            }
            return List.copyOf(entries);
        }
    }

    static String code(String value) {
        return value == null ? "" : value.toUpperCase(Locale.ROOT).replaceAll("[\\s-]+", "");
    }

    static String name(String value) {
        return value == null ? "" : Normalizer.normalize(value, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT).strip().replaceAll("\\s+", " ");
    }

    private static List<String> fields(String line) {
        var fields = new ArrayList<String>();
        var field = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"' && quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                field.append('"');
                i++;
            } else if (ch == '"') {
                quoted = !quoted;
            } else if (ch == ',' && !quoted) {
                fields.add(field.toString());
                field.setLength(0);
            } else {
                field.append(ch);
            }
        }
        if (quoted) throw new IllegalArgumentException("unclosed quoted field");
        fields.add(field.toString());
        return fields;
    }
}