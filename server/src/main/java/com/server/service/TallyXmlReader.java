package com.server.service;

import com.server.dto.importer.ImportParty;
import com.server.dto.importer.ImportPreview;
import com.server.dto.importer.ImportProblem;
import com.server.dto.importer.ImportProduct;
import com.server.dto.importer.ImportStock;
import com.server.util.Quantities;
import org.springframework.stereotype.Component;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.StringReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a Tally masters export (TallyPrime or Tally.ERP 9: Alt+E > Masters > XML, "Master.xml")
 * into customers, suppliers, products with their opening stock per godown, and godowns.
 * <p>
 * Real exports aren't clean XML (docs/research_notes/Tally and Busy data import), so before
 * parsing it:
 * <ul>
 *   <li>decodes UTF-16 (little or big endian) or UTF-8, with or without a byte-order mark;</li>
 *   <li>drops the {@code &#4;} Tally writes before system values ("&#4; Not Applicable") and
 *       any other character XML forbids, raw or as a reference, and escapes a bare {@code &};</li>
 *   <li>ignores the {@code UDF:} prefix Tally uses without declaring it.</li>
 * </ul>
 * Each master (LEDGER, GROUP, STOCKITEM, STOCKGROUP, GODOWN, UNIT) is then parsed on its own:
 * a broken one is reported and skipped, and the rest of the file is still read. Never throws for
 * bad content; DTDs and external entities are off. Limits keep a hostile file from using up the
 * server: one master's tree is held only while it's read (MAX_MASTER_NODES), and a file of more
 * than MAX_MASTERS masters or MAX_NODES elements is refused.
 */
@Component
public class TallyXmlReader {

    /** The largest export read, in characters (a big firm's masters are a few MB). */
    static final int MAX_CHARS = 80_000_000;
    /** Masters with no end in the file listed one by one, at most; the rest are counted in one line. */
    static final int MAX_UNENDED_LISTED = 100;
    /** The longest master start tag looked for, attributes and all (Tally's are well under 1 KB). */
    static final int MAX_TAG = 4096;
    /** The most masters read from one file: a big firm's ledgers and stock items are tens of thousands. */
    static final int MAX_MASTERS = 100_000;
    /**
     * The most elements and attributes one master may have (a ledger with a thousand opening bills
     * has some 10,000). Its tree is held while it's read, so a larger one is left out.
     */
    static final int MAX_MASTER_NODES = 50_000;
    /** The most elements and attributes read from one file in all (a 25 MB export has about a million). */
    static final int MAX_NODES = 3_000_000;
    /** The longest notes kept for a customer or supplier. */
    private static final int MAX_NOTES = 1000;

    /** The masters read, by their tag's name (any case, as Tally may write it). */
    private static final String[] MASTERS = {"LEDGER", "GROUP", "STOCKITEM", "STOCKGROUP", "GODOWN", "UNIT"};
    private static final Pattern CHAR_REF = Pattern.compile("&#(x[0-9A-Fa-f]{1,6}|[0-9]{1,7});");
    private static final Pattern BARE_AMP = Pattern.compile("&(?!(?:amp|lt|gt|quot|apos);|#[0-9]{1,7};|#x[0-9A-Fa-f]{1,6};)");
    private static final Pattern BAD_CHARS = Pattern.compile("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\uFFFE\\uFFFF]");
    private static final Map<String, Pattern> CLOSE = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Pattern NAME_ATTR = Pattern.compile("NAME\\s*=\\s*\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
    private static final String DEBTORS = "sundry debtors";
    private static final String CREDITORS = "sundry creditors";
    private static final String MAIN_LOCATION = "main location";

    private final XMLInputFactory xml;

    public TallyXmlReader() {
        xml = XMLInputFactory.newFactory();
        xml.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        xml.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        xml.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, false);
        xml.setProperty(XMLInputFactory.IS_COALESCING, true);
    }

    /** Whether the bytes look like XML (a Tally export), whatever their encoding. */
    public static boolean looksLikeXml(byte[] bytes) {
        String head = decode(Arrays.copyOf(bytes, Math.min(bytes.length, 2048))).stripLeading();
        return head.startsWith("<");
    }

    public ImportPreview read(byte[] bytes, String fileName) {
        List<ImportProblem> problems = new ArrayList<>();
        String text = decode(bytes);
        if (text.length() > MAX_CHARS) {
            problems.add(new ImportProblem("File", "The file is too large to read (over "
                    + (MAX_CHARS / 1_000_000) + " million characters). Export fewer masters at a time.", true));
            return empty(fileName, problems);
        }
        text = sanitize(text);

        // Each master's tree is dropped once read: a ledger or stock item is kept as the little its
        // import needs (Ledger, Item), as its group may come later in the file.
        Map<String, Group> groups = new HashMap<>();
        List<Ledger> ledgers = new ArrayList<>();
        List<Item> items = new ArrayList<>();
        Set<String> godowns = new LinkedHashSet<>();
        int masters = 0;
        int[] nodes = {0};

        StartTag m;
        int from = 0;
        Lines lines = new Lines(text);
        // Tags whose end was searched for from some point and not found: there is none after that
        // point either, so a later tag of the kind isn't searched again (that made a file of
        // unended tags take time growing with the square of its size).
        Set<String> unended = new HashSet<>();
        int unendedCount = 0;
        while ((m = nextMaster(text, from)) != null) {
            String tag = m.tag();
            if (m.empty()) { from = m.end(); continue; }
            Matcher close = CLOSE.computeIfAbsent(tag, t -> Pattern.compile("</" + t + "\\s*>", Pattern.CASE_INSENSITIVE)).matcher(text);
            if (unended.contains(tag) || !close.find(m.end())) {
                unended.add(tag);
                if (++unendedCount <= MAX_UNENDED_LISTED) {
                    problems.add(new ImportProblem(label(tag, m.text(text)) + " (line " + lines.at(m.start()) + ")",
                            "It has no end in the file (the file may be cut short), so it's left out.", true));
                }
                from = m.end();
                continue;
            }
            String label = label(tag, m.text(text));
            if (++masters > MAX_MASTERS) return tooLarge(fileName, "more than " + MAX_MASTERS + " masters");
            String chunk = text.substring(m.start(), close.end());
            from = close.end();
            try {
                Node node = parse(chunk, nodes);
                switch (tag) {
                    case "GROUP" -> {
                        String name = nameOf(node);
                        if (name != null) groups.put(ImportValues.key(name), new Group(name,
                                ImportValues.cleanTally(node.text("PARENT")), ImportValues.clean(node.attr("RESERVEDNAME"))));
                    }
                    case "LEDGER" -> ledgers.add(Ledger.of(node));
                    case "STOCKITEM" -> items.add(Item.of(node));
                    case "GODOWN" -> {
                        String name = nameOf(node);
                        if (name != null && !ImportValues.key(name).equals(MAIN_LOCATION)) godowns.add(name);
                    }
                    default -> { /* units and stock groups: read through the items that use them */ }
                }
            } catch (XMLStreamException | RuntimeException e) {
                if (nodes[0] > MAX_NODES) return tooLarge(fileName, "more than " + MAX_NODES + " XML elements");
                problems.add(new ImportProblem(label + " (line " + lines.at(m.start()) + ")",
                        "It couldn't be read (" + shortReason(e) + "), so it's left out.", true));
            }
        }

        if (unendedCount > MAX_UNENDED_LISTED) {
            problems.add(new ImportProblem("Masters", (unendedCount - MAX_UNENDED_LISTED)
                    + " more have no end in the file (it may be cut short), so they're left out.", true));
        }
        if (masters == 0) {
            problems.add(new ImportProblem("File", "No Tally masters were found. In Tally, use Alt+E > Masters, "
                    + "choose All Masters and the XML (Data Interchange) format, then upload that file.", true));
            return empty(fileName, problems);
        }

        List<ImportParty> customers = new ArrayList<>();
        List<ImportParty> suppliers = new ArrayList<>();
        Set<String> seenParty = new HashSet<>();
        int ignored = 0;
        for (Ledger ledger : ledgers) {
            String name = ledger.name();
            String where = "Ledger '" + (name != null ? name : "?") + "'";
            if (name == null) {
                problems.add(new ImportProblem(where, "It has no name, so it's left out.", true));
                continue;
            }
            Kind kind = kindOf(ImportValues.cleanTally(ledger.parent()), groups);
            if (kind == Kind.OTHER) { ignored++; continue; }
            if (!seenParty.add(kind + ":" + ImportValues.key(name))) {
                problems.add(new ImportProblem(where, "The same name appears twice; only the first is used.", true));
                continue;
            }
            try {
                ImportParty party = party(ledger, name, kind, where, problems);
                (kind == Kind.CUSTOMER ? customers : suppliers).add(party);
            } catch (RuntimeException e) {
                problems.add(new ImportProblem(where, "It couldn't be read (" + shortReason(e) + "), so it's left out.", true));
            }
        }

        List<ImportProduct> products = new ArrayList<>();
        Set<String> seenItem = new HashSet<>();
        for (Item item : items) {
            String name = item.name();
            String where = "Stock item '" + (name != null ? name : "?") + "'";
            if (name == null) {
                problems.add(new ImportProblem(where, "It has no name, so it's left out.", true));
                continue;
            }
            if (!seenItem.add(ImportValues.key(name))) {
                problems.add(new ImportProblem(where, "The same name appears twice; only the first is used.", true));
                continue;
            }
            try {
                ImportProduct product = product(item, name, where, problems);
                products.add(product);
                for (ImportStock s : product.stock()) if (s.warehouse() != null) godowns.add(s.warehouse());
            } catch (RuntimeException e) {
                problems.add(new ImportProblem(where, "It couldn't be read (" + shortReason(e) + "), so it's left out.", true));
            }
        }

        return new ImportPreview("Tally XML", fileName, customers, suppliers, List.of(), products,
                new ArrayList<>(godowns), problems, ignored);
    }

    // ------------------------------------------------------------------ masters

    /** A master's start tag in the text: its name, where it starts and ends, and whether it closes itself ("/>"). */
    record StartTag(String tag, int start, int end, boolean empty) {
        String text(String in) {
            return in.substring(start, end);
        }
    }

    /**
     * The next master start tag at or after {@code from}, or null when there is none. A forward
     * scan that never goes back: a candidate's attributes are read only up to the next "<" (a tag
     * can't hold one) and for at most MAX_TAG characters, and the search goes on from where that
     * stopped. (The regex it replaced, {@code <(LEDGER|...)[^>]*>}, read to the end of the file
     * for every start tag with no ">", so a file of them took time growing with the square of
     * its size.)
     */
    static StartTag nextMaster(String text, int from) {
        int lt = text.indexOf('<', from);
        while (lt >= 0) {
            String tag = masterAt(text, lt + 1);
            int i = lt + 1;
            if (tag != null) {
                int limit = Math.min(text.length(), lt + MAX_TAG);
                for (i = lt + 1 + tag.length(); i < limit; i++) {
                    char c = text.charAt(i);
                    if (c == '>') return new StartTag(tag, lt, i + 1, text.charAt(i - 1) == '/');
                    if (c == '<') break;
                }
            }
            lt = text.indexOf('<', i);
        }
        return null;
    }

    /** The master named at {@code at}, any case, followed by a space, ">" or "/" (so "UNITS" isn't "UNIT"); null if none. */
    private static String masterAt(String text, int at) {
        for (String name : MASTERS) {
            int end = at + name.length();
            if (end < text.length() && text.regionMatches(true, at, name, 0, name.length())) {
                char next = text.charAt(end);
                if (next == '>' || next == '/' || next == ' ' || next == '\t' || next == '\n' || next == '\r'
                        || next == '\f' || next == '\u000B') {
                    return name;
                }
            }
        }
        return null;
    }

    private enum Kind { CUSTOMER, SUPPLIER, OTHER }

    private record Group(String name, String parent, String reserved) {}

    /**
     * Customer or supplier: the ledger's group, or a group above it, is Sundry Debtors or
     * Sundry Creditors (by name, or by Tally's reserved name when the group was renamed).
     */
    private static Kind kindOf(String parent, Map<String, Group> groups) {
        String current = parent;
        Set<String> seen = new HashSet<>();
        while (current != null && seen.add(ImportValues.key(current)) && seen.size() < 40) {
            String key = ImportValues.key(current);
            if (key.equals(DEBTORS)) return Kind.CUSTOMER;
            if (key.equals(CREDITORS)) return Kind.SUPPLIER;
            Group g = groups.get(key);
            if (g == null) break;
            if (g.reserved() != null) {
                String reserved = ImportValues.key(g.reserved());
                if (reserved.equals(DEBTORS)) return Kind.CUSTOMER;
                if (reserved.equals(CREDITORS)) return Kind.SUPPLIER;
            }
            current = g.parent();
        }
        return Kind.OTHER;
    }

    /**
     * What a ledger's import needs, taken out of its XML as soon as it's read, so its tree isn't
     * kept: whether it's a customer or a supplier is known only once every group is read. Its
     * address lines are joined only as far as the notes keep them; the last one gives the city.
     */
    private record Ledger(String name, String parent, String address, String lastLine, String state, String pincode,
                          String gstin, String mobile, String phone, String opening) {

        static Ledger of(Node ledger) {
            // Current TallyPrime keeps address and GST in dated lists; older exports in flat tags.
            Node mailing = latest(ledger.children("LEDMAILINGDETAILS.LIST"), "APPLICABLEFROM");
            Node gst = latest(ledger.children("LEDGSTREGDETAILS.LIST"), "APPLICABLEFROM");
            StringBuilder address = new StringBuilder();
            String lastLine = null;
            Node addressList = mailing != null && mailing.child("ADDRESS.LIST") != null ? mailing.child("ADDRESS.LIST") : ledger.child("ADDRESS.LIST");
            if (addressList != null) {
                for (Node a : addressList.children("ADDRESS")) {
                    String line = ImportValues.clean(a.text.toString());
                    if (line == null) continue;
                    if (address.length() <= MAX_NOTES) address.append(address.isEmpty() ? "" : ", ").append(line);
                    lastLine = line;
                }
            }
            return new Ledger(nameOf(ledger), ledger.text("PARENT"), lastLine != null ? address.toString() : null, lastLine,
                    firstNonNull(mailing != null ? ImportValues.cleanTally(mailing.text("STATE")) : null,
                            ImportValues.cleanTally(ledger.text("LEDSTATENAME")), ImportValues.cleanTally(ledger.text("STATENAME"))),
                    firstNonNull(mailing != null ? ImportValues.clean(mailing.text("PINCODE")) : null, ImportValues.clean(ledger.text("PINCODE"))),
                    firstNonNull(gst != null ? ImportValues.cleanTally(gst.text("GSTIN")) : null,
                            ImportValues.cleanTally(ledger.text("GSTREGISTRATIONNUMBER")), ImportValues.cleanTally(ledger.text("PARTYGSTIN"))),
                    ImportValues.clean(ledger.text("LEDGERMOBILE")), ImportValues.clean(ledger.text("LEDGERPHONE")),
                    ledger.text("OPENINGBALANCE"));
        }
    }

    private static ImportParty party(Ledger ledger, String name, Kind kind, String where, List<ImportProblem> problems) {
        String fitted = fitName(name, 150, where, problems);
        String state = ledger.state();
        String pincode = ledger.pincode();
        String gstin = ledger.gstin();

        String rawPhone = firstNonNull(ledger.mobile(), ledger.phone());
        String phone = ImportValues.mobile(rawPhone);
        if (phone == null && ImportValues.mobile(ledger.phone()) != null) {
            phone = ImportValues.mobile(ledger.phone());
        }
        if (phone == null && rawPhone != null) {
            problems.add(new ImportProblem(where, "Phone '" + rawPhone + "' isn't a 10-digit mobile number, so it's left out.", false));
        }

        // The city: the address's last line when it's short, else the state.
        String city = null;
        if (ledger.lastLine() != null) {
            String last = ledger.lastLine().replaceAll("[-,]?\\s*\\d{6}$", "").trim();
            if (!last.isEmpty() && last.length() <= 40 && !last.matches("\\d+")) city = last;
        }
        if (city == null) city = state;

        StringBuilder notes = new StringBuilder();
        String address = ledger.address();
        if (address != null || state != null || pincode != null) {
            notes.append("Address: ").append(address != null ? address : "");
            if (state != null) notes.append(address == null ? "" : ", ").append(state);
            if (pincode != null) notes.append(" ").append(pincode);
        }
        if (gstin != null && kind == Kind.CUSTOMER) notes.append(notes.isEmpty() ? "" : ". ").append("GSTIN: ").append(gstin);
        notes.append(notes.isEmpty() ? "" : ". ").append("From Tally.");

        BigDecimal due = BigDecimal.ZERO;
        String rawOpening = ledger.opening();
        if (ImportValues.clean(rawOpening) != null) {
            ImportValues.Amount amount = ImportValues.amount(rawOpening);
            if (amount == null) {
                problems.add(new ImportProblem(where, "The opening balance '" + ImportValues.clean(rawOpening)
                        + "' couldn't be read, so it starts at 0.", false));
            } else {
                // Tally: negative (or Dr) is a debit. A customer's debit is what they owe; a supplier's credit is what we owe.
                BigDecimal debit = amount.asDebit(true);
                BigDecimal owed = kind == Kind.CUSTOMER ? debit : debit.negate();
                if (owed.signum() > 0) due = owed;
                else if (owed.signum() < 0) {
                    problems.add(new ImportProblem(where, "It has an advance of " + ActivityChanges.rupees(owed.abs())
                            + " in Tally. Munim doesn't hold advances, so its balance starts at 0.", false));
                }
            }
        }

        return new ImportParty(fitted, phone, ImportValues.fit(city, 100),
                kind == Kind.SUPPLIER ? ImportValues.fit(gstin != null ? gstin.toUpperCase(Locale.ROOT) : null, 20) : null,
                ImportValues.fit(notes.toString(), MAX_NOTES), due, ImportValues.fit(where, 200));
    }

    /** What a stock item's import needs, taken out of its XML as soon as it's read (see Ledger). */
    private record Item(String name, String parent, String unit, String sellingRate, String costRate, String openingRate,
                        String total, List<String[]> allocations) {

        static Item of(Node item) {
            // Opening stock as written: the item's total, and per godown in its allocations.
            List<String[]> allocations = new ArrayList<>(); // {godown ("" for the main one), stock as written}
            for (Node batch : item.children("BATCHALLOCATIONS.LIST")) {
                String raw = ImportValues.clean(batch.text("OPENINGBALANCE"));
                if (raw == null) continue;
                String godown = ImportValues.cleanTally(batch.text("GODOWNNAME"));
                if (godown == null || ImportValues.key(godown).equals(MAIN_LOCATION)) godown = "";
                allocations.add(new String[] {godown, raw});
            }
            return new Item(nameOf(item), item.text("PARENT"), item.text("BASEUNITS"),
                    latestText(item.children("STANDARDPRICELIST.LIST"), "DATE", "RATE"),
                    latestText(item.children("STANDARDCOSTLIST.LIST"), "DATE", "RATE"),
                    item.text("OPENINGRATE"), ImportValues.clean(item.text("OPENINGBALANCE")), allocations);
        }
    }

    private static ImportProduct product(Item item, String name, String where, List<ImportProblem> problems) {
        String fitted = fitName(name, 200, where, problems);
        String category = ImportValues.fit(ImportValues.cleanTally(item.parent()), 100);
        String unit = ImportValues.cleanTally(item.unit());
        String sellingRate = item.sellingRate();
        String costRate = item.costRate();
        String openingRate = item.openingRate();
        String total = item.total();
        List<String[]> allocations = item.allocations();

        // A compound unit ("Box of 12 Nos") becomes the one of its two units Tally writes the stock
        // in, with no conversion (30 Oct 2026): "30 Nos" is 30 Nos, "10 Box" is 10 Box.
        ImportValues.Compound compound = ImportValues.compound(unit);
        KeptUnit kept = null;
        if (compound != null) {
            List<String> written = new ArrayList<>();
            if (total != null) written.add(total);
            for (String[] a : allocations) written.add(a[1]);
            kept = keptUnit(compound, written, List.of(new Rate("selling rate", sellingRate),
                    new Rate("cost rate", costRate), new Rate("opening rate", openingRate)));
            unit = kept.unit();
        }
        if (unit != null && unit.length() > 20) {
            problems.add(new ImportProblem(where, "The unit '" + unit + "' is shortened to 20 characters.", false));
            unit = ImportValues.fit(unit, 20);
        }

        BigDecimal selling = rate(sellingRate, compound, kept, "selling rate", where, problems);
        BigDecimal cost = rate(costRate, compound, kept, "cost rate", where, problems);
        if (cost == null) cost = rate(openingRate, compound, kept, "opening rate", where, problems);

        // Opening stock per godown, from the item's allocations; with none, all of it in the main godown.
        Map<String, BigDecimal> perGodown = new LinkedHashMap<>();
        for (String[] a : allocations) {
            String godown = a[0], raw = a[1];
            BigDecimal qty = openingStock(raw, compound, kept, where + (godown.isEmpty() ? "" : " in " + godown), problems);
            if (qty == null) {
                problems.add(new ImportProblem(where, "Opening stock '" + raw + "' couldn't be read, so it's left out.", false));
                continue;
            }
            perGodown.merge(godown, qty, BigDecimal::add);
        }
        if (perGodown.isEmpty() && total != null) {
            BigDecimal qty = openingStock(total, compound, kept, where, problems);
            if (qty == null) problems.add(new ImportProblem(where, "Opening stock '" + total + "' couldn't be read, so it starts at 0.", false));
            else perGodown.put("", qty);
        }
        List<ImportStock> stock = new ArrayList<>();
        for (Map.Entry<String, BigDecimal> e : perGodown.entrySet()) {
            String godown = e.getKey().isEmpty() ? null : ImportValues.fit(e.getKey(), 100);
            BigDecimal qty = stockQuantity(e.getValue(), unit, where + (godown != null ? " in " + godown : ""), problems);
            if (qty != null && qty.signum() > 0) stock.add(new ImportStock(godown, qty));
        }
        return new ImportProduct(fitted, category, unit, selling, cost, null, stock, ImportValues.fit(where, 200));
    }

    /** Tally's "10-6 Box": 10 boxes and 6 loose ones, as Tally writes the stock of a compound unit. */
    private static final Pattern DASHED_STOCK = Pattern.compile("^(-?\\d[\\d,]*(?:\\.\\d+)?)\\s*-\\s*(\\d+(?:\\.\\d+)?)(?:\\s|$)");
    private static final String STOCK_NUMBER = "(-?\\d[\\d,]*(?:\\.\\d+)?)";

    /** The unit a compound-unit item is kept in, and why, for the notes ("its stock '30 Nos' is in Nos"). */
    record KeptUnit(String unit, String why) {
    }

    /** A rate as written ("4.50/Nos"), and what it is ("selling rate"). */
    record Rate(String what, String raw) {
    }

    /**
     * Which of a compound unit's two units ("Box of 12 Nos": Box or Nos) the product is kept and
     * billed in: the one its stock is written in, from the first of {@code stock} that names one
     * ("30 Nos" → Nos; "10 Box", "10-6 Box" and "10 Box 6 Nos" → Box; a bare "10" names none).
     * With no stock naming one, the unit of the first of {@code rates} per one of them ("4.50/Nos"
     * → Nos); else the main unit (Box).
     */
    static KeptUnit keptUnit(ImportValues.Compound unit, List<String> stock, List<Rate> rates) {
        for (String s : stock) {
            CompoundQuantity q = compoundQuantity(s, unit);
            if (q != null && q.unit() != null) return new KeptUnit(q.unit(), "its stock '" + s.trim() + "' is in " + q.unit());
        }
        for (Rate r : rates) {
            String per = unit.named(ImportValues.rateUnit(r.raw()));
            if (per != null && ImportValues.rate(r.raw()) != null) {
                return new KeptUnit(per, "its " + r.what() + " " + ImportValues.clean(r.raw()) + " is per " + per);
            }
        }
        return new KeptUnit(unit.main(), unit.main() + " is its main unit");
    }

    /**
     * A compound-unit item's stock as written: the number, the unit it's in ({@code null} for a bare
     * number or a unit that's neither of the item's), and the loose pieces of the other unit when
     * it's written in both, else 0.
     */
    record CompoundQuantity(BigDecimal quantity, String unit, BigDecimal loose) {
    }

    /**
     * Reads "10-6 Box" (Tally's 10 Box and 6 Nos; also "10-6 Box of 12 Nos") and "10 Box 6 Nos"
     * as 10 Box with 6 loose Nos, "10 Box" (or "10 Box of 12 Nos") as 10 Box, "30 Nos" as 30 Nos,
     * and a bare "10" as 10 in no unit. Null when there's no number.
     */
    static CompoundQuantity compoundQuantity(String raw, ImportValues.Compound unit) {
        if (raw == null) return null;
        String s = raw.trim();
        String main = Pattern.quote(unit.main()), sub = Pattern.quote(unit.sub());
        String inMain = main + "(?:\\s+of\\s+\\d+(?:\\.\\d+)?\\s+" + sub + ")?";
        Matcher dashed = DASHED_STOCK.matcher(s);
        if (dashed.find()) return quantity(dashed.group(1), unit.main(), dashed.group(2));
        Matcher both = Pattern.compile("(?i)^" + STOCK_NUMBER + "\\s*" + inMain + "\\s+(\\d+(?:\\.\\d+)?)\\s*" + sub + "$").matcher(s);
        if (both.find()) return quantity(both.group(1), unit.main(), both.group(2));
        Matcher whole = Pattern.compile("(?i)^" + STOCK_NUMBER + "\\s*" + inMain + "$").matcher(s);
        if (whole.find()) return quantity(whole.group(1), unit.main(), null);
        Matcher loose = Pattern.compile("(?i)^" + STOCK_NUMBER + "\\s*" + sub + "$").matcher(s);
        if (loose.find()) return quantity(loose.group(1), unit.sub(), null);
        BigDecimal n = ImportValues.number(s);
        return n == null ? null : new CompoundQuantity(n, null, BigDecimal.ZERO);
    }

    private static CompoundQuantity quantity(String number, String unit, String loose) {
        BigDecimal n = ImportValues.number(number);
        if (n == null) return null;
        BigDecimal l = loose == null ? null : ImportValues.number(loose);
        return new CompoundQuantity(n, unit, l == null ? BigDecimal.ZERO : l);
    }

    /**
     * An opening stock as written ("118 Bag"), in the product's unit; null when it has no number.
     * For a compound unit ("Box of 12 Nos") the product is kept in {@code kept} ({@link #keptUnit})
     * and nothing is converted between Box and Nos (30 Oct 2026):
     * <ul>
     *   <li>stock written in that unit is kept as it is: "30 Nos" is 30 for an item kept in Nos,
     *       "10 Box" is 10 for one kept in Box; a bare number is in that unit;</li>
     *   <li>stock written in both ("10-6 Box", Tally's 10 Box and 6 Nos, or "10 Box 6 Nos") keeps
     *       the 10 Box, and the 6 loose Nos are left out with a note (Tally's masters give the
     *       quantity in no other field, so they can't be had without converting);</li>
     *   <li>stock written in the other unit (one godown's "6 Nos" for an item kept in Box) is left
     *       out (0) with a note.</li>
     * </ul>
     */
    static BigDecimal openingStock(String raw, ImportValues.Compound unit, KeptUnit kept, String where,
                                   List<ImportProblem> problems) {
        if (unit == null || raw == null) return ImportValues.number(raw);
        CompoundQuantity q = compoundQuantity(raw, unit);
        if (q == null) return null;
        if (kept == null) kept = keptUnit(unit, List.of(raw), List.of());
        String s = raw.trim();
        if (q.unit() != null && !q.unit().equals(kept.unit())) {
            problems.add(new ImportProblem(where, "Opening stock '" + s + "' is in " + q.unit() + ", but the item is kept in "
                    + kept.unit() + " (" + kept.why() + "). Munim doesn't convert between units, so it's left out.", false));
            return BigDecimal.ZERO;
        }
        if (q.quantity().signum() >= 0 && q.loose().signum() > 0) {
            String box = unit.main(), nos = unit.sub(), w = Quantities.format(q.quantity()), l = Quantities.format(q.loose());
            problems.add(new ImportProblem(where, "Opening stock '" + s + "' is " + w + " " + box + " and " + l + " " + nos
                    + ". Munim keeps it in " + box + " only and doesn't convert between units, so the " + l + " loose "
                    + nos + " are left out.", false));
        }
        return q.quantity();
    }

    /** A rate per one of the item's unit ("120.00/Box"), as {@link #ratePer} keeps it. */
    private static BigDecimal rate(String raw, ImportValues.Compound unit, KeptUnit kept, String what, String where,
                                   List<ImportProblem> problems) {
        return ratePer(ImportValues.rate(raw), raw, unit, kept, what, where, problems);
    }

    /**
     * {@code rate}, read from {@code raw}, in the unit it's per: for a compound unit it's kept only
     * when it's per the unit the item is kept in, or names no unit ("4.00/Nos" is 4 a Nos for an
     * item kept in Nos, "48.00/Box" 48 a Box for one kept in Box). A rate per the other unit is left
     * out with a note, as nothing is converted. A simple unit's rate is kept as it is.
     */
    static BigDecimal ratePer(BigDecimal rate, String raw, ImportValues.Compound unit, KeptUnit kept, String what,
                              String where, List<ImportProblem> problems) {
        if (rate == null || unit == null || kept == null) return rate;
        String per = unit.named(ImportValues.rateUnit(raw));
        if (per == null || per.equals(kept.unit())) return rate;
        problems.add(new ImportProblem(where, "Its " + what + " " + ImportValues.clean(raw) + " is for one " + per
                + ", but the item is kept in " + kept.unit() + " (" + kept.why() + "). Munim doesn't convert between units, so the "
                + what + " is left out.", false));
        return null;
    }

    /**
     * Stock as Munim keeps it: parts of a unit as they are (50.5 kg stays 50.5), to 3 decimals;
     * a negative count starts at 0, an absurd one is left out.
     */
    static BigDecimal stockQuantity(BigDecimal qty, String unit, String where, List<ImportProblem> problems) {
        if (qty.signum() < 0) {
            problems.add(new ImportProblem(where, "Stock is negative (" + qty.stripTrailingZeros().toPlainString()
                    + "), so it starts at 0.", false));
            return BigDecimal.ZERO;
        }
        if (qty.compareTo(ImportValues.MAX_QUANTITY) > 0) {
            problems.add(new ImportProblem(where, "Stock of " + qty.toPlainString() + " is too large, so it's left out.", false));
            return null;
        }
        if (Quantities.decimals(qty) > Quantities.MAX_SCALE) {
            BigDecimal kept = qty.setScale(Quantities.MAX_SCALE, RoundingMode.HALF_UP);
            problems.add(new ImportProblem(where, "Stock of " + qty.stripTrailingZeros().toPlainString()
                    + (unit != null ? " " + unit : "") + " is rounded to " + Quantities.format(kept)
                    + " (Munim keeps 3 decimals).", false));
            return Quantities.plain(kept);
        }
        return Quantities.plain(qty);
    }

    private static String fitName(String name, int max, String where, List<ImportProblem> problems) {
        if (name.length() <= max) return name;
        problems.add(new ImportProblem(where, "The name is longer than " + max + " characters, so it's shortened.", false));
        return ImportValues.fit(name, max);
    }

    /** The entry of a dated list with the latest date ({@code dateTag}, yyyyMMdd), else the last one. */
    private static Node latest(List<Node> list, String dateTag) {
        Node best = null;
        String bestDate = null;
        for (Node n : list) {
            String d = ImportValues.clean(n.text(dateTag));
            if (best == null || (d != null && (bestDate == null || d.compareTo(bestDate) >= 0))) {
                best = n;
                bestDate = d;
            }
        }
        return best;
    }

    private static String latestText(List<Node> list, String dateTag, String valueTag) {
        Node n = latest(list, dateTag);
        return n != null ? n.text(valueTag) : null;
    }

    private static String nameOf(Node node) {
        String name = ImportValues.clean(node.attr("NAME"));
        if (name == null) name = ImportValues.clean(node.text("NAME"));
        if (name == null) {
            Node lang = node.child("LANGUAGENAME.LIST");
            Node names = lang != null ? lang.child("NAME.LIST") : null;
            if (names != null) name = ImportValues.clean(names.text("NAME"));
        }
        return name;
    }

    @SafeVarargs
    private static <T> T firstNonNull(T... values) {
        for (T v : values) if (v != null) return v;
        return null;
    }

    // ------------------------------------------------------------------ text

    /** The file's text: UTF-16 (by its byte-order mark, or by its zero bytes) or UTF-8. Never throws. */
    public static String decode(byte[] b) {
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) return new String(b, 2, b.length - 2, StandardCharsets.UTF_16LE);
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) return new String(b, 2, b.length - 2, StandardCharsets.UTF_16BE);
        if (b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) return utf8(b, 3);
        // No mark: ASCII text in UTF-16 has a zero in every other byte.
        int evenZeros = 0, oddZeros = 0, n = Math.min(b.length, 4096);
        for (int i = 0; i < n; i++) if (b[i] == 0) { if (i % 2 == 0) evenZeros++; else oddZeros++; }
        if (n >= 4 && oddZeros > n / 4) return new String(b, StandardCharsets.UTF_16LE);
        if (n >= 4 && evenZeros > n / 4) return new String(b, StandardCharsets.UTF_16BE);
        return utf8(b, 0);
    }

    private static String utf8(byte[] b, int offset) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE)
                    .decode(ByteBuffer.wrap(b, offset, b.length - offset)).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            return new String(b, offset, b.length - offset, StandardCharsets.ISO_8859_1);
        }
    }

    /** Makes Tally's text parseable: no forbidden characters (raw or as references), no bare {@code &}. */
    static String sanitize(String text) {
        String s = BAD_CHARS.matcher(text).replaceAll("");
        Matcher refs = CHAR_REF.matcher(s);
        StringBuilder out = new StringBuilder(s.length());
        while (refs.find()) {
            String ref = refs.group(1);
            int cp;
            try {
                cp = ref.startsWith("x") || ref.startsWith("X") ? Integer.parseInt(ref.substring(1), 16) : Integer.parseInt(ref);
            } catch (NumberFormatException e) {
                cp = -1;
            }
            refs.appendReplacement(out, validXmlChar(cp) ? Matcher.quoteReplacement(refs.group()) : "");
        }
        refs.appendTail(out);
        s = out.toString().replace("&tab;", "&#9;");
        return BARE_AMP.matcher(s).replaceAll("&amp;");
    }

    private static boolean validXmlChar(int cp) {
        return cp == 0x9 || cp == 0xA || cp == 0xD || (cp >= 0x20 && cp <= 0xD7FF)
                || (cp >= 0xE000 && cp <= 0xFFFD) || (cp >= 0x10000 && cp <= 0x10FFFF);
    }

    private static String label(String tag, String startTag) {
        Matcher n = NAME_ATTR.matcher(startTag);
        String kind = switch (tag) {
            case "LEDGER" -> "Ledger";
            case "STOCKITEM" -> "Stock item";
            case "GODOWN" -> "Godown";
            case "GROUP" -> "Group";
            case "STOCKGROUP" -> "Stock group";
            default -> "Unit";
        };
        return n.find() ? kind + " '" + ImportValues.clean(n.group(1).replace("&amp;", "&")) + "'" : kind;
    }

    /**
     * Why an entry couldn't be read, as the page says it: Munim's words only, never the XML
     * reader's own message (owner, 12 Nov 2026). The file is the trader's, so nothing is logged.
     */
    private static String shortReason(Exception e) {
        return "its XML is damaged";
    }

    private static ImportPreview empty(String fileName, List<ImportProblem> problems) {
        return new ImportPreview("Tally XML", fileName, List.of(), List.of(), List.of(), List.of(), List.of(), problems, 0);
    }

    /** The file refused as holding more than one import reads ({@code what}: "more than 100000 masters"). */
    private static ImportPreview tooLarge(String fileName, String what) {
        List<ImportProblem> problems = new ArrayList<>();
        problems.add(new ImportProblem("File", "The file holds more than one import can take (" + what + "). In Tally,"
                + " export fewer masters at a time, for example the ledgers and the stock items separately.", true));
        return empty(fileName, problems);
    }

    // ------------------------------------------------------------------ a small tree

    /** One master as a tree of elements: tag names in upper case, text and attributes. */
    static final class Node {
        final String name;
        final Map<String, String> attrs = new HashMap<>();
        final StringBuilder text = new StringBuilder();
        final List<Node> children = new ArrayList<>();

        Node(String name) {
            this.name = name;
        }

        String attr(String n) {
            return attrs.get(n.toUpperCase(Locale.ROOT));
        }

        Node child(String n) {
            for (Node c : children) if (c.name.equals(n)) return c;
            return null;
        }

        List<Node> children(String n) {
            List<Node> out = new ArrayList<>();
            for (Node c : children) if (c.name.equals(n)) out.add(c);
            return out;
        }

        String text(String n) {
            Node c = child(n);
            return c != null ? c.text.toString() : null;
        }
    }

    /**
     * One master as a tree, within limits: nested at most 64 deep, at most MAX_MASTER_NODES
     * elements and attributes (counted in {@code nodes} too, for the whole file), and at most
     * MAX_CELL characters kept of any one text or attribute (no field Munim reads is near it).
     */
    private Node parse(String chunk, int[] nodes) throws XMLStreamException {
        XMLStreamReader r = xml.createXMLStreamReader(new StringReader(chunk));
        Deque<Node> stack = new ArrayDeque<>();
        Node root = null;
        int depth = 0;
        int count = 0;
        try {
            while (r.hasNext()) {
                int ev = r.next();
                if (ev == XMLStreamConstants.START_ELEMENT) {
                    if (++depth > 64) throw new XMLStreamException("nested too deeply");
                    int attributes = r.getAttributeCount();
                    count += 1 + attributes;
                    nodes[0] += 1 + attributes;
                    if (count > MAX_MASTER_NODES || nodes[0] > MAX_NODES) {
                        throw new XMLStreamException("too large: over " + MAX_MASTER_NODES + " elements");
                    }
                    Node n = new Node(r.getLocalName().toUpperCase(Locale.ROOT));
                    for (int i = 0; i < attributes; i++) {
                        String value = r.getAttributeValue(i);
                        n.attrs.put(r.getAttributeLocalName(i).toUpperCase(Locale.ROOT),
                                value.length() > SpreadsheetRows.MAX_CELL ? value.substring(0, SpreadsheetRows.MAX_CELL) : value);
                    }
                    if (!stack.isEmpty()) stack.peek().children.add(n);
                    else root = n;
                    stack.push(n);
                } else if (ev == XMLStreamConstants.END_ELEMENT) {
                    depth--;
                    stack.pop();
                } else if ((ev == XMLStreamConstants.CHARACTERS || ev == XMLStreamConstants.CDATA) && !stack.isEmpty()) {
                    StringBuilder text = stack.peek().text;
                    String more = r.getText();
                    text.append(more, 0, Math.min(more.length(), Math.max(0, SpreadsheetRows.MAX_CELL - text.length())));
                }
            }
        } finally {
            r.close();
        }
        if (root == null) throw new XMLStreamException("empty");
        return root;
    }

    /** Line numbers for messages, counted forward as the file is read. */
    private static final class Lines {
        private final String text;
        private int pos = 0;
        private int line = 1;

        Lines(String text) {
            this.text = text;
        }

        int at(int index) {
            if (index < pos) { pos = 0; line = 1; }
            for (; pos < index && pos < text.length(); pos++) if (text.charAt(pos) == '\n') line++;
            return line;
        }
    }
}
