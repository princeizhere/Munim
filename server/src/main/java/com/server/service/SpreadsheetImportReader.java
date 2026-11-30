package com.server.service;

import com.server.dto.importer.ImportParty;
import com.server.dto.importer.ImportPreview;
import com.server.dto.importer.ImportProblem;
import com.server.dto.importer.ImportProduct;
import com.server.dto.importer.ImportStock;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Reads a Busy (or Tally) report exported to Excel or CSV: an account list (customers and
 * suppliers, with their balances) or an item list or stock status (products, with stock per
 * material centre).
 * <p>
 * Busy has no fixed export layout: each trader picks the columns (docs/research_notes/Tally and
 * Busy data import). So the columns are found by their headings, from a list of the names Busy
 * and Tally use ("Account Name", "Particulars", "Op. Bal.", "Material Centre", "Sale Price"...),
 * after any title rows. Total rows, repeated headings and blank rows are skipped. Accounts with no
 * group are taken as the list the file is imported into (customers or suppliers), so their Dr/Cr
 * is read the right way round.
 * Rows for the same account are added together (a bill-wise outstanding list). A bad row is
 * reported and skipped; it never stops the file.
 */
@Component
public class SpreadsheetImportReader {

    private enum Col {
        NAME, ITEM, GROUP, MOBILE, CITY, ADDRESS, ADDRESS2, STATE, PIN, GSTIN, BALANCE, DRCR, DEBIT, CREDIT,
        UNIT, SALE, PURCHASE, QTY, MC, COMPANY
    }

    private static final Map<String, Col> HEADINGS = new HashMap<>();

    static {
        put(Col.NAME, "name", "account name", "account", "party name", "party", "particulars", "ledger name", "ledger",
                "customer name", "supplier name", "customer", "supplier", "name of account", "account title");
        put(Col.ITEM, "item name", "item", "product name", "product", "stock item", "item description", "name of item",
                "stock item name", "items");
        put(Col.GROUP, "group", "under", "group name", "parent group", "account group", "item group", "stock group",
                "category", "sub group", "item category", "parent");
        put(Col.MOBILE, "mobile", "mobile no", "mobile number", "phone", "phone no", "phone number", "contact no",
                "contact number", "contact", "whatsapp", "whatsapp no", "mob no", "mob", "tel", "telephone", "cell");
        put(Col.CITY, "city", "station", "town", "place");
        put(Col.ADDRESS, "address", "address 1", "address line 1", "address1", "address line", "addr");
        put(Col.ADDRESS2, "address 2", "address line 2", "address2", "address 3", "address line 3");
        put(Col.STATE, "state", "state name");
        put(Col.PIN, "pin", "pincode", "pin code");
        put(Col.GSTIN, "gstin", "gst no", "gstin no", "gst number", "gstin uin", "gst", "gst in", "gst registration no");
        put(Col.BALANCE, "balance", "opening balance", "op bal", "op balance", "opening bal", "closing balance", "cl bal",
                "closing bal", "balance amount", "outstanding", "pending amt", "pending amount", "due amount",
                "total outstanding", "net balance", "op bal amt", "balance amt");
        put(Col.DRCR, "dr cr", "drcr", "d c", "balance type", "cr dr");
        put(Col.DEBIT, "debit", "dr", "debit amount", "dr amount", "debit balance", "debit amt");
        put(Col.CREDIT, "credit", "cr", "credit amount", "cr amount", "credit balance", "credit amt");
        put(Col.UNIT, "unit", "units", "main unit", "uom", "base unit", "unit name", "primary unit");
        put(Col.SALE, "sale price", "sales price", "selling price", "sale rate", "sales rate", "rate", "price", "s price",
                "sp", "selling rate");
        put(Col.PURCHASE, "purchase price", "purc price", "purch price", "purchase rate", "cost price", "cost",
                "pur price", "pp", "purc rate", "purch rate");
        put(Col.QTY, "opening stock", "op stock", "opening qty", "op qty", "opening quantity", "closing stock",
                "cl stock", "closing qty", "cl qty", "closing quantity", "qty", "quantity", "stock", "balance qty",
                "bal qty", "stock qty", "op qty main", "closing balance qty");
        put(Col.MC, "material centre", "material center", "mc", "godown", "location", "warehouse", "store", "branch",
                "mc name", "material centre name");
        put(Col.COMPANY, "company", "brand", "manufacturer", "make", "company name");
    }

    private static void put(Col col, String... names) {
        for (String n : names) HEADINGS.put(n, col);
    }

    private static final Pattern TOTAL = Pattern.compile("(?i)^(grand\\s+|sub[\\s-]*)?total\\b.*|^net\\s+total\\b.*");
    private static final Set<String> MAIN_STORE = Set.of("main store", "main location", "main godown", "main", "default");

    /**
     * Reads the rows (from {@link SpreadsheetRows}) of a file called {@code fileName}.
     *
     * @param noGroupAs the list accounts with no group belong to (CUSTOMERS or SUPPLIERS); any
     *                  other value leaves them unsorted
     */
    public ImportPreview read(List<List<String>> rows, List<ImportProblem> fileProblems, String source, String fileName,
                              ImportService.Section noGroupAs) {
        List<ImportProblem> problems = new ArrayList<>(fileProblems);
        int headerRow = -1;
        Map<Col, Integer> cols = null;
        int bestScore = 0;
        for (int r = 0; r < Math.min(rows.size(), 40); r++) {
            Map<Col, Integer> found = columns(rows.get(r));
            int score = found.size();
            boolean named = found.containsKey(Col.NAME) || found.containsKey(Col.ITEM);
            if (named && score >= 2 && score > bestScore) {
                bestScore = score;
                headerRow = r;
                cols = found;
            }
        }
        if (cols == null) {
            problems.add(new ImportProblem("File", "No column headings were recognised. The first row with headings should "
                    + "name the columns, for example \"Account Name\", \"Group\", \"Mobile\", \"Op. Bal.\" for accounts, or "
                    + "\"Item Name\", \"Unit\", \"Sale Price\", \"Op. Stock\" for items.", true));
            return new ImportPreview(source, fileName, List.of(), List.of(), List.of(), List.of(), List.of(), problems, 0);
        }

        int productSigns = count(cols, Col.ITEM, Col.UNIT, Col.SALE, Col.PURCHASE, Col.QTY, Col.MC, Col.COMPANY);
        int partySigns = count(cols, Col.MOBILE, Col.CITY, Col.ADDRESS, Col.STATE, Col.PIN, Col.GSTIN, Col.BALANCE,
                Col.DRCR, Col.DEBIT, Col.CREDIT);
        boolean products = cols.containsKey(Col.ITEM) || productSigns > partySigns;
        return products
                ? products(rows, headerRow, cols, problems, source, fileName)
                : parties(rows, headerRow, cols, problems, source, fileName, noGroupAs);
    }

    // ------------------------------------------------------------------ accounts

    private enum Kind { CUSTOMER, SUPPLIER, UNSORTED, OTHER }

    private static final class PartyRow {
        final String name;
        String phone, city, gstin, address, state, pin;
        BigDecimal balance = BigDecimal.ZERO;
        final Kind kind;
        final int row;
        int rows = 1;

        PartyRow(String name, Kind kind, int row) {
            this.name = name;
            this.kind = kind;
            this.row = row;
        }
    }

    private ImportPreview parties(List<List<String>> rows, int headerRow, Map<Col, Integer> cols, List<ImportProblem> problems,
                                  String source, String fileName, ImportService.Section noGroupAs) {
        Kind noGroup = noGroupAs == ImportService.Section.CUSTOMERS ? Kind.CUSTOMER
                : noGroupAs == ImportService.Section.SUPPLIERS ? Kind.SUPPLIER : Kind.UNSORTED;
        Map<String, PartyRow> byName = new LinkedHashMap<>();
        String groupContext = null;
        int ignored = 0;
        boolean addedTogether = false;
        int nameCol = cols.getOrDefault(Col.NAME, cols.get(Col.ITEM));
        String headingName = ImportValues.key(cell(rows.get(headerRow), nameCol));

        for (int r = headerRow + 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            String where = "Row " + (r + 1);
            try {
                String name = ImportValues.clean(cell(row, nameCol));
                if (name == null) continue;
                if (TOTAL.matcher(name).matches() || ImportValues.key(name).equals(headingName)) continue;
                if (onlyCell(row, nameCol)) {
                    // A group heading in a grouped list ("Sundry Debtors"), not an account.
                    Kind k = kindOfGroup(name);
                    if (k == Kind.CUSTOMER || k == Kind.SUPPLIER) { groupContext = name; continue; }
                }
                String group = ImportValues.clean(cell(row, cols.get(Col.GROUP)));
                Kind kind = group != null ? kindOfGroup(group) : groupContext != null ? kindOfGroup(groupContext) : noGroup;
                if (kind == Kind.OTHER) { ignored++; continue; }
                if (name.length() > 150) {
                    problems.add(new ImportProblem(where, "The name is longer than 150 characters, so it's shortened.", false));
                    name = ImportValues.fit(name, 150);
                }

                BigDecimal balance = balance(row, cols, kind, where, problems);
                String key = kind + ":" + ImportValues.key(name);
                PartyRow existing = byName.get(key);
                if (existing != null) {
                    // The same account again: a bill-wise list has a row per bill.
                    existing.balance = existing.balance.add(balance);
                    existing.rows++;
                    addedTogether = true;
                    continue;
                }
                PartyRow p = new PartyRow(name, kind, r + 1);
                p.balance = balance;
                String rawPhone = ImportValues.clean(cell(row, cols.get(Col.MOBILE)));
                p.phone = ImportValues.mobile(rawPhone);
                if (p.phone == null && rawPhone != null) {
                    problems.add(new ImportProblem(where + " ('" + name + "')", "Phone '" + rawPhone
                            + "' isn't a 10-digit mobile number, so it's left out.", false));
                }
                p.city = ImportValues.clean(cell(row, cols.get(Col.CITY)));
                String a1 = ImportValues.clean(cell(row, cols.get(Col.ADDRESS)));
                String a2 = ImportValues.clean(cell(row, cols.get(Col.ADDRESS2)));
                p.address = a1 != null && a2 != null ? a1 + ", " + a2 : a1 != null ? a1 : a2;
                p.state = ImportValues.clean(cell(row, cols.get(Col.STATE)));
                p.pin = ImportValues.clean(cell(row, cols.get(Col.PIN)));
                p.gstin = ImportValues.clean(cell(row, cols.get(Col.GSTIN)));
                byName.put(key, p);
            } catch (RuntimeException e) {
                problems.add(new ImportProblem(where, "It couldn't be read, so it's left out.", true));
            }
        }
        if (addedTogether) {
            problems.add(new ImportProblem("File", "Some accounts have more than one row (a bill-wise list); "
                    + "their amounts are added together.", false));
        }

        List<ImportParty> customers = new ArrayList<>(), suppliers = new ArrayList<>(), unsorted = new ArrayList<>();
        for (PartyRow p : byName.values()) {
            String where = "Row " + p.row + " ('" + p.name + "')";
            BigDecimal due = p.balance;
            if (due.signum() < 0) {
                problems.add(new ImportProblem(where, "It has an advance of " + ActivityChanges.rupees(due.abs())
                        + ". Munim doesn't hold advances, so its balance starts at 0.", false));
                due = BigDecimal.ZERO;
            }
            if (due.abs().compareTo(ImportValues.MAX_AMOUNT) > 0) {
                problems.add(new ImportProblem(where, "The balance is too large, so it starts at 0.", false));
                due = BigDecimal.ZERO;
            }
            String city = p.city != null ? p.city : p.state;
            StringBuilder notes = new StringBuilder();
            if (p.address != null || p.state != null || p.pin != null) {
                notes.append("Address: ").append(p.address != null ? p.address : "");
                if (p.state != null) notes.append(p.address != null ? ", " : "").append(p.state);
                if (p.pin != null) notes.append(" ").append(p.pin);
            }
            if (p.gstin != null && p.kind != Kind.SUPPLIER) notes.append(notes.isEmpty() ? "" : ". ").append("GSTIN: ").append(p.gstin);
            notes.append(notes.isEmpty() ? "" : ". ").append("From ").append(source).append(" import.");
            ImportParty party = new ImportParty(p.name, p.phone, ImportValues.fit(city, 100),
                    p.kind == Kind.CUSTOMER ? null : ImportValues.fit(p.gstin != null ? p.gstin.toUpperCase(Locale.ROOT) : null, 20),
                    ImportValues.fit(notes.toString(), 1000), due, ImportValues.fit(where, 200));
            switch (p.kind) {
                case CUSTOMER -> customers.add(party);
                case SUPPLIER -> suppliers.add(party);
                default -> unsorted.add(party);
            }
        }
        return new ImportPreview(source, fileName, customers, suppliers, unsorted, List.of(), List.of(), problems, ignored);
    }

    /**
     * What the account owes us (a customer) or we owe (a supplier), positive; negative for an
     * advance. From a balance with Dr/Cr (in the cell, or a column of its own), or Debit and Credit
     * columns. A plain number with no Dr/Cr is taken the account's usual way round.
     */
    private static BigDecimal balance(List<String> row, Map<Col, Integer> cols, Kind kind, String where, List<ImportProblem> problems) {
        BigDecimal debit = null;
        if (cols.containsKey(Col.BALANCE)) {
            String raw = ImportValues.clean(cell(row, cols.get(Col.BALANCE)));
            if (raw != null) {
                ImportValues.Amount a = ImportValues.amount(raw);
                if (a == null) {
                    problems.add(new ImportProblem(where, "The balance '" + raw + "' couldn't be read, so it starts at 0.", false));
                    return BigDecimal.ZERO;
                }
                String drcr = ImportValues.clean(cell(row, cols.get(Col.DRCR)));
                Boolean isDebit = a.debit();
                if (isDebit == null && drcr != null) {
                    String l = drcr.toLowerCase(Locale.ROOT);
                    if (l.startsWith("dr") || l.startsWith("d")) isDebit = true;
                    else if (l.startsWith("cr") || l.startsWith("c")) isDebit = false;
                }
                if (isDebit != null) debit = isDebit ? a.value().abs() : a.value().abs().negate();
                else return a.value(); // no side given: the account's usual way round
            }
        } else if (cols.containsKey(Col.DEBIT) || cols.containsKey(Col.CREDIT)) {
            ImportValues.Amount dr = ImportValues.amount(cell(row, cols.get(Col.DEBIT)));
            ImportValues.Amount cr = ImportValues.amount(cell(row, cols.get(Col.CREDIT)));
            debit = (dr != null ? dr.value().abs() : BigDecimal.ZERO).subtract(cr != null ? cr.value().abs() : BigDecimal.ZERO);
        }
        if (debit == null) return BigDecimal.ZERO;
        return kind == Kind.SUPPLIER ? debit.negate() : debit;
    }

    private static Kind kindOfGroup(String group) {
        String g = group.toLowerCase(Locale.ROOT);
        if (g.contains("debtor") || g.contains("customer") || g.contains("receivable")) return Kind.CUSTOMER;
        if (g.contains("creditor") || g.contains("supplier") || g.contains("vendor") || g.contains("payable")) return Kind.SUPPLIER;
        return Kind.OTHER;
    }

    // ------------------------------------------------------------------ items

    private ImportPreview products(List<List<String>> rows, int headerRow, Map<Col, Integer> cols, List<ImportProblem> problems,
                                   String source, String fileName) {
        int nameCol = cols.containsKey(Col.ITEM) ? cols.get(Col.ITEM) : cols.get(Col.NAME);
        String headingName = ImportValues.key(cell(rows.get(headerRow), nameCol));
        Map<String, ProductRow> byName = new LinkedHashMap<>();
        Set<String> godowns = new LinkedHashSet<>();
        int headings = 0;
        boolean merged = false;

        for (int r = headerRow + 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            String where = "Row " + (r + 1);
            try {
                String name = ImportValues.clean(cell(row, nameCol));
                if (name == null) continue;
                if (TOTAL.matcher(name).matches() || ImportValues.key(name).equals(headingName)) continue;
                if (onlyCell(row, nameCol) && cols.containsKey(Col.QTY)) {
                    // A group or material-centre heading in a grouped stock list. Which it is can't
                    // be told, so no godown is guessed from it.
                    headings++;
                    continue;
                }
                if (name.length() > 200) {
                    problems.add(new ImportProblem(where, "The name is longer than 200 characters, so it's shortened.", false));
                    name = ImportValues.fit(name, 200);
                }
                String key = ImportValues.key(name);
                ProductRow p = byName.get(key);
                if (p == null) {
                    p = new ProductRow(name, r + 1);
                    byName.put(key, p);
                    p.category = ImportValues.fit(ImportValues.clean(cell(row, cols.get(Col.GROUP))), 100);
                    p.unit = ImportValues.clean(cell(row, cols.get(Col.UNIT)));
                    p.compound = ImportValues.compound(p.unit);
                    p.company = ImportValues.fit(ImportValues.clean(cell(row, cols.get(Col.COMPANY))), 100);
                } else {
                    merged = true;
                }
                if (p.sale == null) {
                    p.saleText = ImportValues.clean(cell(row, cols.get(Col.SALE)));
                    p.sale = ImportValues.price(p.saleText);
                }
                if (p.cost == null) {
                    p.costText = ImportValues.clean(cell(row, cols.get(Col.PURCHASE)));
                    p.cost = ImportValues.price(p.costText);
                }

                String rawQty = ImportValues.clean(cell(row, cols.get(Col.QTY)));
                if (rawQty != null) {
                    if (ImportValues.number(rawQty) == null) {
                        problems.add(new ImportProblem(where + " ('" + name + "')", "Stock '" + rawQty + "' couldn't be read, so it's left out.", false));
                    } else {
                        String mc = ImportValues.clean(cell(row, cols.get(Col.MC)));
                        if (mc != null && MAIN_STORE.contains(ImportValues.key(mc))) mc = null;
                        if (mc != null) godowns.add(ImportValues.fit(mc, 100));
                        p.stock.add(new StockText(mc == null ? "" : ImportValues.fit(mc, 100), rawQty, where + " ('" + name + "')"));
                    }
                }
            } catch (RuntimeException e) {
                problems.add(new ImportProblem(where, "It couldn't be read, so it's left out.", true));
            }
        }
        if (merged) {
            problems.add(new ImportProblem("File", "Some items have more than one row (one per material centre); "
                    + "their stock is added up per material centre.", false));
        }
        if (headings > 0) {
            problems.add(new ImportProblem("File", headings + (headings == 1 ? " row has" : " rows have")
                    + " only a name and no stock, so they're taken as headings and skipped. For stock per material "
                    + "centre, export with a Material Centre column.", false));
        }

        List<ImportProduct> products = new ArrayList<>();
        for (ProductRow p : byName.values()) {
            String where = "Row " + p.row + " ('" + p.name + "')";
            // A compound unit ("Box of 12 Nos") becomes the one of its two units the stock is
            // written in, with its prices in that unit and no conversion, as from Tally (30 Oct 2026).
            String unit = p.unit;
            TallyXmlReader.KeptUnit kept = null;
            if (p.compound != null) {
                kept = TallyXmlReader.keptUnit(p.compound, p.stock.stream().map(StockText::raw).toList(),
                        List.of(new TallyXmlReader.Rate("sale price", p.saleText), new TallyXmlReader.Rate("purchase price", p.costText)));
                unit = kept.unit();
            }
            if (unit != null && unit.length() > 20) {
                problems.add(new ImportProblem(where, "The unit '" + unit + "' is shortened to 20 characters.", false));
                unit = ImportValues.fit(unit, 20);
            }
            BigDecimal sale = TallyXmlReader.ratePer(p.sale, p.saleText, p.compound, kept, "sale price", where, problems);
            BigDecimal cost = TallyXmlReader.ratePer(p.cost, p.costText, p.compound, kept, "purchase price", where, problems);

            Map<String, BigDecimal> perGodown = new LinkedHashMap<>();
            for (StockText s : p.stock) {
                BigDecimal qty = TallyXmlReader.openingStock(s.raw(), p.compound, kept, s.where(), problems);
                if (qty == null) {
                    problems.add(new ImportProblem(s.where(), "Stock '" + s.raw() + "' couldn't be read, so it's left out.", false));
                } else {
                    perGodown.merge(s.godown(), qty, BigDecimal::add);
                }
            }
            List<ImportStock> stock = new ArrayList<>();
            for (Map.Entry<String, BigDecimal> e : perGodown.entrySet()) {
                String godown = e.getKey().isEmpty() ? null : e.getKey();
                BigDecimal qty = TallyXmlReader.stockQuantity(e.getValue(), unit, where + (godown != null ? " in " + godown : ""), problems);
                if (qty != null && qty.signum() > 0) stock.add(new ImportStock(godown, qty));
            }
            products.add(new ImportProduct(p.name, p.category, unit, sale, cost, p.company, stock, ImportValues.fit(where, 200)));
        }
        return new ImportPreview(source, fileName, List.of(), List.of(), List.of(), products, new ArrayList<>(godowns), problems, 0);
    }

    /** One row's stock as written, in a material centre ("" for the main one). */
    private record StockText(String godown, String raw, String where) {
    }

    private static final class ProductRow {
        final String name;
        final int row;
        String category, unit, company;
        ImportValues.Compound compound;
        BigDecimal sale, cost;
        /** The sale and purchase price cells as written ("4.00/Nos"), for the unit they're per. */
        String saleText, costText;
        final List<StockText> stock = new ArrayList<>();

        ProductRow(String name, int row) {
            this.name = name;
            this.row = row;
        }
    }

    // ------------------------------------------------------------------ cells

    /** The recognised columns of a heading row; the first column wins for a heading named twice. */
    private static Map<Col, Integer> columns(List<String> row) {
        Map<Col, Integer> found = new EnumMap<>(Col.class);
        for (int c = 0; c < row.size(); c++) {
            Col col = HEADINGS.get(heading(row.get(c)));
            if (col != null) found.putIfAbsent(col, c);
        }
        return found;
    }

    /**
     * The longest cell read as a heading: Busy's and Tally's are a few words. A longer cell isn't
     * one, and stripping brackets from it ("(((...") would take time growing with its square.
     */
    private static final int MAX_HEADING = 80;

    /** "Op. Bal." → "op bal", "GSTIN/UIN" → "gstin uin", "Mobile No." → "mobile no"; "" for a cell too long to be one. */
    private static String heading(String raw) {
        if (raw == null || raw.length() > MAX_HEADING) return "";
        return raw.toLowerCase(Locale.ROOT).replaceAll("\\(.*?\\)", " ").replaceAll("[^a-z0-9]+", " ").trim();
    }

    private static String cell(List<String> row, Integer col) {
        if (col == null || col < 0 || col >= row.size()) return null;
        return row.get(col);
    }

    private static boolean onlyCell(List<String> row, int col) {
        for (int c = 0; c < row.size(); c++) {
            if (c != col && ImportValues.clean(row.get(c)) != null) return false;
        }
        return true;
    }

    private static int count(Map<Col, Integer> cols, Col... wanted) {
        int n = 0;
        for (Col c : wanted) if (cols.containsKey(c)) n++;
        return n;
    }
}
