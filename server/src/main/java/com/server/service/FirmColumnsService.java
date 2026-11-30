package com.server.service;

import com.server.dto.columns.ColumnDef;
import com.server.exception.BadRequestException;
import com.server.model.ActivityAction;
import com.server.model.FirmColumns;
import com.server.repository.FirmColumnsRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Pattern;

/**
 * A firm's own columns and renamed columns on its list pages (owner, 16 Nov 2026), and the values of its
 * own columns, kept in each record's {@code extra} (a JSON object, column key to value, as text).
 * <ul>
 *   <li>Products, Customers, Suppliers and Bills have columns of their own. Inventory shows
 *       products, so it uses the Products' own columns and only renames, hides and moves its built-in ones.</li>
 *   <li>Only the Owner and Managers change a page's columns (checked in {@code ColumnsController}).</li>
 *   <li>At most {@value #MAX_MINE} own columns a page, names of up to {@value #MAX_NAME} letters, values of up
 *       to {@value #MAX_VALUE}.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class FirmColumnsService {

    public static final int MAX_MINE = 10;
    public static final int MAX_NAME = 30;
    public static final int MAX_VALUE = 200;
    private static final int MAX_CHOICES = 30;
    private static final int MAX_CHOICE = 40;

    /** The list pages, each with the table its records are in (none for Inventory). */
    public static final Map<String, String> PAGES = Map.of(
            "products", "products",
            "customers", "customers",
            "suppliers", "suppliers",
            "inventory", "",
            "bills", "bills");

    private static final Set<String> KINDS = Set.of("text", "number", "date", "yesno", "choice");
    private static final Pattern MINE_KEY = Pattern.compile("c\\d{1,6}");
    private static final Pattern BUILT_IN_KEY = Pattern.compile("[a-z][a-zA-Z0-9]{1,39}");
    private static final TypeReference<List<ColumnDef>> COLUMNS = new TypeReference<>() {};
    private static final TypeReference<LinkedHashMap<String, String>> VALUES = new TypeReference<>() {};

    private final FirmColumnsRepository repository;
    private final ActivityService activity;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbc;

    // ── Columns ──────────────────────────────────────────────────────────────

    /** Every page's columns as the firm set them; a page it never changed isn't in it. */
    @Transactional(readOnly = true)
    public Map<String, List<ColumnDef>> all(Long shopId) {
        Map<String, List<ColumnDef>> out = new TreeMap<>();
        for (FirmColumns row : repository.findByShopId(shopId)) out.put(row.getPage(), parse(row.getColumns()));
        return out;
    }

    /** One page's columns as the firm set them (empty: the website's own). */
    @Transactional(readOnly = true)
    public List<ColumnDef> get(Long shopId, String page) {
        return repository.findByShopIdAndPage(shopId, page).map(r -> parse(r.getColumns())).orElse(List.of());
    }

    /** One page's own columns, in order. */
    @Transactional(readOnly = true)
    public List<ColumnDef> mine(Long shopId, String page) {
        return get(shopId, page).stream().filter(ColumnDef::mine).toList();
    }

    /**
     * Saves a page's columns, in the order given. A new own column (no key) gets the next key; an own column
     * left out is deleted with its values on every record. An own column keeps its kind.
     */
    @Transactional
    public List<ColumnDef> save(Long shopId, Long userId, String page, List<ColumnDef> incoming) {
        String table = PAGES.get(page);
        if (table == null) throw new BadRequestException("There's no list called " + page + ".");
        if (incoming == null) incoming = List.of();
        if (incoming.size() > 60) throw new BadRequestException("Too many columns.");

        FirmColumns row = repository.findByShopIdAndPage(shopId, page)
                .orElseGet(() -> FirmColumns.builder().shopId(shopId).page(page).columns("[]").nextKey(1).build());
        List<ColumnDef> before = parse(row.getColumns());
        Map<String, ColumnDef> beforeMine = new LinkedHashMap<>();
        for (ColumnDef c : before) if (c.mine()) beforeMine.put(c.key(), c);

        List<ColumnDef> after = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        Set<String> names = new HashSet<>();
        int nextKey = row.getNextKey();
        int mineCount = 0;
        for (ColumnDef c : incoming) {
            if (c == null) continue;
            String name = clean(c.name());
            if (name != null && name.length() > MAX_NAME) {
                throw new BadRequestException("A column name can be at most " + MAX_NAME + " letters.");
            }
            boolean hidden = c.isHidden();
            if (c.mine() || (c.key() == null || c.key().isBlank())) {
                if (table.isEmpty()) {
                    throw new BadRequestException("Inventory uses the Products' own columns: add them on Products.");
                }
                ColumnDef old = c.key() == null ? null : beforeMine.get(c.key());
                String kind = old != null ? old.kind() : c.kind() == null ? "" : c.kind().trim().toLowerCase(Locale.ROOT);
                if (!KINDS.contains(kind)) throw new BadRequestException("Pick what kind of column \"" + name + "\" is.");
                if (name == null) throw new BadRequestException("Every column needs a name.");
                if (++mineCount > MAX_MINE) {
                    throw new BadRequestException("A list can have at most " + MAX_MINE + " columns of your own.");
                }
                List<String> choices = "choice".equals(kind) ? choices(name, c.choices()) : null;
                String key = old != null ? old.key() : "c" + nextKey++;
                add(after, keys, names, new ColumnDef(key, name, kind, choices, hidden, null));
            } else {
                String key = c.key().trim();
                if (!BUILT_IN_KEY.matcher(key).matches() || MINE_KEY.matcher(key).matches()) {
                    throw new BadRequestException("Unknown column " + key + ".");
                }
                String builtIn = clean(c.builtIn());
                if (builtIn != null && builtIn.length() > 60) builtIn = builtIn.substring(0, 60);
                add(after, keys, names, new ColumnDef(key, name, null, null, hidden, builtIn));
            }
        }

        // Own columns left out: deleted, with their values on every record.
        Set<String> kept = new HashSet<>(keys);
        for (ColumnDef old : beforeMine.values()) {
            if (!kept.contains(old.key())) dropValues(table, shopId, old.key());
        }

        row.setColumns(write(after));
        row.setNextKey(nextKey);
        row.setUpdatedAt(Instant.now());
        row.setUpdatedBy(userId);
        repository.save(row);

        String summary = summary(before, after);
        if (!summary.isEmpty()) activity.record(shopId, action(page), "COLUMNS", null, summary);
        return after;
    }

    private static void add(List<ColumnDef> after, Set<String> keys, Set<String> names, ColumnDef c) {
        if (!keys.add(c.key())) throw new BadRequestException("The column " + c.shown() + " is there twice.");
        if (c.name() != null && !names.add(c.name().toLowerCase(Locale.ROOT))) {
            throw new BadRequestException("There's already a column called \"" + c.name() + "\".");
        }
        after.add(c);
    }

    private static List<String> choices(String name, List<String> given) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        if (given != null) {
            for (String g : given) {
                String v = clean(g);
                if (v == null) continue;
                if (v.length() > MAX_CHOICE) v = v.substring(0, MAX_CHOICE);
                out.putIfAbsent(v.toLowerCase(Locale.ROOT), v);
            }
        }
        if (out.size() < 2) throw new BadRequestException("\"" + name + "\" needs at least 2 choices.");
        if (out.size() > MAX_CHOICES) throw new BadRequestException("\"" + name + "\" can have at most " + MAX_CHOICES + " choices.");
        return List.copyOf(out.values());
    }

    private void dropValues(String table, Long shopId, String key) {
        // jsonb_exists, not the ? operator, which JDBC would read as a parameter.
        jdbc.update("UPDATE " + table + " SET extra = NULLIF((extra::jsonb - ?)::text, '{}')"
                + " WHERE shop_id = ? AND extra IS NOT NULL AND jsonb_exists(extra::jsonb, ?)", key, shopId, key);
    }

    private static ActivityAction action(String page) {
        return switch (page) {
            case "products" -> ActivityAction.PRODUCT_COLUMNS_CHANGED;
            case "inventory" -> ActivityAction.STOCK_COLUMNS_CHANGED;
            case "customers" -> ActivityAction.CUSTOMER_COLUMNS_CHANGED;
            case "suppliers" -> ActivityAction.SUPPLIER_COLUMNS_CHANGED;
            default -> ActivityAction.BILL_COLUMNS_CHANGED;
        };
    }

    /** What changed, in words: 'added "Rack no."; renamed "Company" to "Brand"; hid "MRP"; moved columns'. */
    private static String summary(List<ColumnDef> before, List<ColumnDef> after) {
        Map<String, ColumnDef> was = new LinkedHashMap<>();
        for (ColumnDef c : before) was.put(c.key(), c);
        Map<String, ColumnDef> now = new LinkedHashMap<>();
        for (ColumnDef c : after) now.put(c.key(), c);
        List<String> parts = new ArrayList<>();
        for (ColumnDef c : after) {
            ColumnDef old = was.get(c.key());
            if (old == null) {
                if (c.mine()) parts.add("added \"" + c.name() + "\"");
                else if (c.name() != null) parts.add("renamed \"" + c.shown() + "\"");
                if (c.isHidden()) parts.add("hid \"" + c.shown() + "\"");
                continue;
            }
            if (!Objects.equals(old.name(), c.name())) {
                if (c.name() == null) parts.add("put back \"" + c.shown() + "\"");
                else parts.add("renamed \"" + old.shown() + "\" to \"" + c.name() + "\"");
            }
            if (old.isHidden() != c.isHidden()) parts.add((c.isHidden() ? "hid \"" : "showed \"") + c.shown() + "\"");
            if (c.mine() && !Objects.equals(old.choices(), c.choices())) parts.add("changed the choices of \"" + c.shown() + "\"");
        }
        for (ColumnDef old : before) {
            if (old.mine() && !now.containsKey(old.key())) parts.add("deleted \"" + old.shown() + "\"");
        }
        List<String> beforeOrder = before.stream().map(ColumnDef::key).filter(now::containsKey).toList();
        List<String> afterOrder = after.stream().map(ColumnDef::key).filter(was::containsKey).toList();
        if (!beforeOrder.equals(afterOrder)) parts.add("moved columns");
        String s = String.join("; ", parts);
        return s.length() > 480 ? s.substring(0, 477) + "…" : s;
    }

    // ── Values ───────────────────────────────────────────────────────────────

    /** A record's values (column key to value), never null. */
    public Map<String, String> values(String json) {
        if (json == null || json.isBlank()) return new LinkedHashMap<>();
        try {
            LinkedHashMap<String, String> m = objectMapper.readValue(json, VALUES);
            return m == null ? new LinkedHashMap<>() : m;
        } catch (RuntimeException e) {
            return new LinkedHashMap<>();
        }
    }

    /** Values back to what a record keeps: null when there are none. */
    public String json(Map<String, String> values) {
        if (values == null || values.isEmpty()) return null;
        return objectMapper.writeValueAsString(values);
    }

    /**
     * A record's values after a save from its form: each sent value of one of the page's own columns is
     * checked and set (empty clears it); keys that aren't the page's own columns are dropped. A value that
     * doesn't fit its column (a word in a number) is refused with a message naming the column.
     */
    @Transactional(readOnly = true)
    public String merge(Long shopId, String page, String existing, Map<String, String> sent) {
        if (sent == null) return existing;
        Map<String, String> values = values(existing);
        for (ColumnDef c : mine(shopId, page)) {
            if (!sent.containsKey(c.key())) continue;
            String raw = clean(sent.get(c.key()));
            if (raw == null) {
                values.remove(c.key());
                continue;
            }
            String v = normalize(c, raw);
            if (v == null) throw new BadRequestException(problem(c));
            values.put(c.key(), v);
        }
        return json(values);
    }

    /**
     * Values read from a bill or a file, by column key, onto a record (owner, 22 Nov 2026): every one of the
     * page's own columns the bill or file has a value for is set, so the latest bill updates it, for new and
     * existing records alike; one it has no value for keeps the record's own. A value that doesn't fit its
     * column (a word in a number) is skipped, as is a key that isn't one of {@code mine}: an import never
     * fails on it.
     */
    public String fill(List<ColumnDef> mine, String existing, Map<String, String> read) {
        if (read == null || read.isEmpty() || mine == null || mine.isEmpty()) return existing;
        Map<String, String> values = values(existing);
        boolean changed = false;
        for (ColumnDef c : mine) {
            String raw = clean(read.get(c.key()));
            if (raw == null) continue;
            String v = normalize(c, raw);
            if (v == null || v.equals(values.get(c.key()))) continue;
            values.put(c.key(), v);
            changed = true;
        }
        return changed ? json(values) : existing;
    }

    /**
     * Values named by column name (a bill's or a file's: "batch NO." or "Batch  no."), by the column's key:
     * a name matched in any capitals and spaces, a value that fits its column only, as it keeps it
     * ({@link #normalize}). Names that aren't one of {@code mine} are left out. Never null.
     */
    public static Map<String, String> byName(List<ColumnDef> mine, Map<String, String> named) {
        Map<String, String> out = new LinkedHashMap<>();
        if (named == null || named.isEmpty() || mine == null) return out;
        Map<String, String> read = new HashMap<>();
        named.forEach((k, v) -> {
            if (k != null) read.putIfAbsent(nameKey(k), v);
        });
        for (ColumnDef c : mine) {
            if (c.name() == null) continue;
            String v = normalize(c, read.get(nameKey(c.name())));
            if (v != null) out.put(c.key(), v);
        }
        return out;
    }

    /** A column name as names are compared: lower case, letters and digits only ("Batch No." = "batch no"). */
    static String nameKey(String name) {
        return name.replaceAll("[^\\p{L}\\p{N}]+", " ").strip().toLowerCase(Locale.ROOT);
    }

    /** A record's values by column name, for the activity log ("Rack no." → "B-4"). */
    @Transactional(readOnly = true)
    public Map<String, String> named(Long shopId, String page, String json) {
        Map<String, String> v = values(json);
        if (v.isEmpty()) return Map.of();
        Map<String, String> out = new LinkedHashMap<>();
        for (ColumnDef c : mine(shopId, page)) {
            String x = v.get(c.key());
            if (x == null) continue;
            out.put(c.name(), "yesno".equals(c.kind()) ? ("yes".equals(x) ? "Yes" : "No") : x);
        }
        return out;
    }

    /** A record's values for the website: only the page's own columns' (none for a deleted one). */
    public Map<String, String> shown(String json) {
        Map<String, String> v = values(json);
        return v.isEmpty() ? null : v;
    }

    private static String problem(ColumnDef c) {
        return switch (c.kind()) {
            case "number" -> "\"" + c.name() + "\" needs a number.";
            case "date" -> "\"" + c.name() + "\" needs a date.";
            case "yesno" -> "\"" + c.name() + "\" is Yes or No.";
            case "choice" -> "\"" + c.name() + "\" is one of: " + String.join(", ", c.choices()) + ".";
            default -> "\"" + c.name() + "\" can be at most " + MAX_VALUE + " letters.";
        };
    }

    private static final List<DateTimeFormatter> DATES = List.of(
            DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("d/M/uuuu"), DateTimeFormatter.ofPattern("d-M-uuuu"),
            DateTimeFormatter.ofPattern("d.M.uuuu"), DateTimeFormatter.ofPattern("d/M/uu"),
            DateTimeFormatter.ofPattern("d-M-uu"), DateTimeFormatter.ofPattern("d.M.uu"),
            // A month's short name in any capitals: "31 Aug 2027", Tally's "30-Sep-26" (22 Nov 2026).
            caseless("d MMM uuuu"), caseless("d MMM uu"), caseless("d-MMM-uuuu"), caseless("d-MMM-uu"));
    private static final Pattern MONTH_YEAR = Pattern.compile("(\\d{1,2})\\s*[/\\-.]\\s*(\\d{2}|\\d{4})");
    /** A month's name and the year, as packets print it: "Aug-2027", "AUG/27", "August 2027" (22 Nov 2026). */
    private static final Pattern NAMED_MONTH_YEAR = Pattern.compile("([a-z]{3,9})\\.?\\s*[/\\-.,']?\\s*(\\d{2}|\\d{4})");
    private static final Map<String, Integer> MONTHS = months();
    /** A bill's or a file's Yes and No, in English letters and in Hindi (हाँ, नहीं). */
    private static final Set<String> YES = Set.of("yes", "y", "true", "1", "haan", "ha", "han", "हाँ", "हां", "हा");
    private static final Set<String> NO = Set.of("no", "n", "false", "0", "nahi", "nahin", "na", "नहीं", "नही", "ना");

    private static DateTimeFormatter caseless(String pattern) {
        return new java.time.format.DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern)
                .toFormatter(Locale.ENGLISH);
    }

    private static Map<String, Integer> months() {
        Map<String, Integer> m = new HashMap<>();
        String[] names = {"january", "february", "march", "april", "may", "june", "july", "august", "september",
                "october", "november", "december"};
        for (int i = 0; i < 12; i++) {
            m.put(names[i], i + 1);
            m.put(names[i].substring(0, 3), i + 1);
        }
        m.put("sept", 9);
        return Map.copyOf(m);
    }

    /** A month and year's last day ("08/27": 31 Aug 2027), or null when it isn't one. */
    private static String monthEnd(int month, int year) {
        if (year < 100) year += 2000;
        if (month < 1 || month > 12 || year < 1990 || year > 2200) return null;
        LocalDate first = LocalDate.of(year, month, 1);
        return first.withDayOfMonth(first.lengthOfMonth()).toString();
    }

    /** A value as its column keeps it, or null when it doesn't fit. */
    public static String normalize(ColumnDef c, String raw) {
        String v = clean(raw);
        if (v == null) return null;
        // "NA" is "not applicable", except in a Yes/No column, where "na" is Hindi for no.
        if (v.equalsIgnoreCase("na") && !"yesno".equals(c.kind())) return null;
        switch (c.kind()) {
            case "number": {
                try {
                    // "₹1,250", and "12.5%" in a Disc % column (22 Nov 2026).
                    BigDecimal n = new BigDecimal(v.replace(",", "").replace("₹", "").replaceFirst("\\s*%$", "").trim());
                    return n.stripTrailingZeros().toPlainString();
                } catch (NumberFormatException e) {
                    return null;
                }
            }
            case "date": {
                for (DateTimeFormatter f : DATES) {
                    try {
                        return LocalDate.parse(v, f).toString();
                    } catch (DateTimeParseException ignored) {
                        // next one
                    }
                }
                // A month and year, as on packets ("08/27", "Exp 8-2027", "Aug-2027"): the month's last day.
                String my = v.replaceAll("(?i)^(exp\\.?|expiry|best before|bb)\\s*:?\\s*", "");
                var m = MONTH_YEAR.matcher(my);
                if (m.matches()) return monthEnd(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
                var named = NAMED_MONTH_YEAR.matcher(my.toLowerCase(Locale.ROOT));
                if (named.matches() && MONTHS.containsKey(named.group(1))) {
                    return monthEnd(MONTHS.get(named.group(1)), Integer.parseInt(named.group(2)));
                }
                return null;
            }
            case "yesno": {
                String s = v.toLowerCase(Locale.ROOT);
                if (YES.contains(s)) return "yes";
                if (NO.contains(s)) return "no";
                return null;
            }
            case "choice": {
                if (c.choices() == null) return null;
                for (String o : c.choices()) if (o.equalsIgnoreCase(v)) return o;
                return null;
            }
            default:
                return v.length() > MAX_VALUE ? null : v;
        }
    }

    private List<ColumnDef> parse(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            List<ColumnDef> l = objectMapper.readValue(json, COLUMNS);
            return l == null ? List.of() : l;
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private String write(List<ColumnDef> columns) {
        return objectMapper.writeValueAsString(columns);
    }

    /**
     * A mark that says there's nothing: "?" (an AI's "can't read"), dashes, dots, "N/A", "nil", "none".
     * Found reading a real bill with Sarvam (22 Nov 2026): an empty Batch cell came back as "?".
     */
    private static final Pattern NOTHING = Pattern.compile("[?\\-–—.\\s]+|(?i)(n/a|nil|none|null)");

    private static String clean(String s) {
        if (s == null) return null;
        String t = s.strip();
        return t.isEmpty() || NOTHING.matcher(t).matches() ? null : t;
    }
}
