package com.server.service;

import com.server.model.*;
import com.server.util.BusinessZone;
import com.server.util.Quantities;
import com.server.util.Units;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

/**
 * What an activity entry says changed. A record is described as an ordered map of the
 * fields a person would recognise ("Selling price" → "Rs 30"); an edit is the fields whose
 * value differs between two such maps, a new record is every field that has a value, and a
 * deleted one is every field it had (so nothing about it is lost).
 */
public final class ActivityChanges {

    /** One field: before and after; {@code from} is null for a new record, {@code to} for a deleted one. */
    public record Change(String field, String from, String to) {}

    /** The one field an imported record's "added" entry has: where it came from ("a Tally XML import"). */
    public static final String FROM = "From";

    private static final int MAX_VALUE = 500;
    private static final int MAX_ITEMS = 60;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter WHEN =
            DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a", Locale.ENGLISH).withZone(BusinessZone.ZONE);

    private ActivityChanges() {
    }

    // ------------------------------------------------------------- the three kinds

    /** The fields whose value differs. */
    public static List<Change> diff(Map<String, String> before, Map<String, String> after) {
        List<Change> out = new ArrayList<>();
        Set<String> fields = new LinkedHashSet<>(before.keySet());
        fields.addAll(after.keySet());
        for (String field : fields) {
            String from = blankToNull(before.get(field));
            String to = blankToNull(after.get(field));
            if (!Objects.equals(from, to)) out.add(new Change(field, from, to));
        }
        return out;
    }

    /** Every field a new record was made with. */
    public static List<Change> created(Map<String, String> after) {
        return diff(Map.of(), after);
    }

    /** Every field a deleted record had. */
    public static List<Change> deleted(Map<String, String> before) {
        return diff(before, Map.of());
    }

    /**
     * A record added by an import, from {@code source} ("Tally XML", "Excel", "CSV", "PDF"): only
     * where it came from ("a Tally XML import"), so thousands of entries stay small.
     */
    public static List<Change> imported(String source) {
        String s = source == null || source.isBlank() ? "file" : source.trim();
        String article = "AEIOU".indexOf(Character.toUpperCase(s.charAt(0))) >= 0 ? "an " : "a ";
        return List.of(new Change(FROM, null, cut(article + s + " import")));
    }

    // ------------------------------------------------------------- what each record shows

    public static Map<String, String> product(Product p) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Name", p.getName());
        m.put("Category", p.getCategory() != null ? p.getCategory().getName() : null);
        m.put("Unit", p.getUnit());
        m.put("Selling price", rupees(p.getSellingPrice()));
        m.put("Wholesale price", rupees(p.getWholesalePrice()));
        m.put("Cost price", rupees(p.getCostPrice()));
        m.put("MRP", rupees(p.getMrp()));
        m.put("Big unit", p.getPackUnit() != null && p.getPackSize() != null
                ? "1 " + p.getPackUnit() + " = " + Quantities.format(p.getPackSize()) + " " + (p.getUnit() != null ? p.getUnit() : "PC") : null);
        m.put("Box price", p.getPackPrice() != null ? rupees(p.getPackPrice()) : null);
        m.put("Barcode", p.getBarcode());
        m.put("Company", p.getCompany());
        m.put("Low-stock alert", p.getLowStockThreshold() != null ? Quantities.format(p.getLowStockThreshold()) : null);
        m.put("Suppliers", p.getSuppliers() == null || p.getSuppliers().isEmpty() ? null
                : p.getSuppliers().stream().map(Supplier::getName).sorted().collect(Collectors.joining(", ")));
        return m;
    }

    public static Map<String, String> customer(Customer c) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Name", c.getName());
        m.put("Mobile", c.getPhone());
        m.put("City", c.getCity());
        m.put("Notes", c.getNotes());
        return m;
    }

    /** A bill line's quantity: "2", or "2 BOX" for a line billed by the box (its unit says which). */
    private static String lineQuantity(com.server.model.BillItem i) {
        return i.inPacks() ? Units.withQuantity(i.getQuantity(), i.getUnit()) : Quantities.format(i.getQuantity());
    }

    /**
     * A customer's opening due (a paper bill from Import Dues). An edit can change the date,
     * amount and what's still due (never Munim's number or the one written on the paper); a deleted
     * one keeps every field.
     */
    public static Map<String, String> openingDue(CustomerOpeningDue d) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Bill no.", d.getReference() != null ? d.getReference() : "No number");
        m.put("Written as", d.getWrittenRef());
        m.put("Date", d.getBillDate() != null ? day(d.getBillDate()) : "No date");
        m.put("Amount", rupees(d.getAmount()));
        m.put("Paid", rupees(d.getAmount().subtract(d.getDueAmount())));
        m.put("Still due", rupees(d.getDueAmount()));
        m.put("Added from", d.getSource() == CustomerOpeningDue.Source.TYPED ? "Typed by hand" : "A photo");
        m.put("Added by", d.getCreatedBy() != null ? d.getCreatedBy().getName() : null);
        m.put("Added on", when(d.getCreatedAt()));
        return m;
    }

    public static Map<String, String> supplier(Supplier s) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Name", s.getName());
        m.put("Mobile", s.getPhone());
        m.put("Company", s.getCompany());
        m.put("GSTIN", s.getGstin());
        return m;
    }

    public static Map<String, String> warehouse(Warehouse w) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Name", w.getName());
        m.put("Address", w.getAddress());
        m.put("Default", yesNo(w.getIsDefault()));
        m.put("In use", yesNo(w.getActive()));
        return m;
    }

    public static Map<String, String> category(Category c) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Name", c.getName());
        return m;
    }

    public static Map<String, String> firm(Shop s) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Name", s.getName());
        m.put("Phone", s.getPhone());
        m.put("Address", s.getAddress());
        m.put("GST number", s.getGstNumber());
        m.put("Bill terms", s.getBillTerms());
        m.put("Round off bills", Boolean.FALSE.equals(s.getRoundOffBills()) ? "Off" : "On");
        m.put("Bill without stock", Boolean.TRUE.equals(s.getBillWithoutStock()) ? "On" : "Off");
        return m;
    }

    public static Map<String, String> catalogue(Shop s) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Online catalogue", onOff(s.getCatalogueEnabled()));
        return m;
    }



    public static Map<String, String> bill(Bill b) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Bill", b.getBillNumber());
        m.put("Customer", b.getCustomer() != null ? b.getCustomer().getName() : "Walk-in");
        m.put("Godown", b.getWarehouse() != null ? b.getWarehouse().getName() : null);
        m.put("Items", items(b.getItems().stream()
                .map(i -> i.getProductName() + " × " + lineQuantity(i) + " @ " + rupees(i.getUnitPrice()))
                .toList()));
        // The lines packed at the shop (30 Oct 2026; none: left out).
        List<String> atShop = b.getItems().stream().filter(i -> StockService.isShop(i.getWarehouse()))
                .map(i -> i.getProductName() + " × " + lineQuantity(i)).toList();
        m.put("Packed at shop", atShop.isEmpty() ? null : items(atShop));
        // The amount taken off, in rupees, also for a percent discount (it's stored worked out). Before
        // 29 Oct 2026 a percent discount's amount was written with a % sign: "Rs 50" read as "50%".
        BigDecimal discount = b.getDiscountAmount();
        m.put("Discount", discount != null && discount.signum() > 0 ? rupees(discount) : null);
        // The extra charges (9 Nov 2026), each with its name and amount, so an edit shows them changed,
        // added or taken off ("Hamali Rs 200, Freight Rs 50"); none: left out.
        m.put("Extra charges", b.getCharges().isEmpty() ? null : items(b.getCharges().stream()
                .map(c -> BillService.chargeLabel(c.getNote()) + " " + rupees(c.getAmount())).toList()));
        BigDecimal roundOff = b.getRoundOff();
        m.put("Round off", roundOff != null && roundOff.signum() != 0 ? (roundOff.signum() > 0 ? "+ " : "- ") + rupees(roundOff.abs()) : null);
        m.put("Total", rupees(b.getTotalAmount()));
        m.put("Paid", rupees(b.getPaidAmount()));
        m.put("Due", rupees(b.getDueAmount()));
        m.put("Reminder", b.getRemindOn() != null ? day(b.getRemindOn()) : null);
        m.put("Status", b.getStatus() != null ? label(b.getStatus().name()) : null);
        m.put("Notes", b.getNotes());
        return m;
    }

    /** A bill's payments, with who took each: kept when the bill is deleted. */
    public static String payments(Bill b) {
        return items(b.getPayments().stream()
                .map(p -> rupees(p.getAmount()) + (p.getPaymentMode() != null ? " " + label(p.getPaymentMode().name()) : "")
                        + " on " + when(p.getPaidAt())
                        + (p.getReceivedBy() != null ? " by " + p.getReceivedBy().getName() : ""))
                .toList());
    }


    public static Map<String, String> purchase(Purchase p) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Purchase", p.getPurchaseNumber());
        m.put("Supplier", p.getSupplier() != null ? p.getSupplier().getName() : null);
        m.put("Supplier's bill no.", p.getSupplierReference());
        m.put("Godown", p.getWarehouse() != null ? p.getWarehouse().getName() : null);
        m.put("Items", items(p.getItems().stream()
                .map(i -> name(i.getProduct(), null) + " × " + Quantities.format(i.getQuantity()) + " @ " + rupees(i.getCostPrice()))
                .toList()));
        m.put("Total", rupees(p.getTotalAmount()));
        m.put("Paid", rupees(p.getPaidAmount()));
        m.put("Due", rupees(p.getDueAmount()));
        return m;
    }

    /**
     * {@code productName}: the plan's product's, passed in. A deleted product can't be read
     * through the plan (Product is restricted to active rows), and its plan can still be edited.
     */
    public static Map<String, String> purchasePlan(PurchasePlan p, String productName) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Product", productName);
        m.put("Supplier", p.getSupplier() != null ? p.getSupplier().getName() : null);
        m.put("Quantity", p.getQuantity() != null ? Quantities.format(p.getQuantity()) : null);
        m.put("Notes", p.getNotes());
        return m;
    }

    // ------------------------------------------------------------- formatting

    /** "Rs 1,25,000" or "Rs 12.50", Indian grouping; null for null. */
    public static String rupees(BigDecimal value) {
        if (value == null) return null;
        BigDecimal v = value.setScale(2, RoundingMode.HALF_UP);
        boolean negative = v.signum() < 0;
        v = v.abs();
        String whole = v.toBigInteger().toString();
        int paise = v.remainder(BigDecimal.ONE).movePointRight(2).intValue();
        StringBuilder grouped = new StringBuilder();
        if (whole.length() <= 3) {
            grouped.append(whole);
        } else {
            String head = whole.substring(0, whole.length() - 3);
            for (int i = 0; i < head.length(); i++) {
                if (i > 0 && (head.length() - i) % 2 == 0) grouped.append(',');
                grouped.append(head.charAt(i));
            }
            grouped.append(',').append(whole.substring(whole.length() - 3));
        }
        return (negative ? "-" : "") + "Rs " + grouped + (paise != 0 ? String.format(".%02d", paise) : "");
    }

    public static String day(LocalDate date) {
        return date != null ? DAY.format(date) : null;
    }

    public static String when(Instant at) {
        return at != null ? WHEN.format(at).replace("AM", "am").replace("PM", "pm") : null;
    }

    /** The moment {@link #when} wrote ("29 Oct 2026, 3:15 pm"), or null if the text isn't one. */
    public static Instant parseWhen(String text) {
        if (text == null || text.isBlank()) return null;
        try {
            return java.time.ZonedDateTime.parse(text.trim().replace("am", "AM").replace("pm", "PM"), WHEN).toInstant();
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    /** "CASH" → "Cash", "PAST_DUE" → "Past due"; a short code stays as it is ("UPI"). */

    public static String label(String name) {
        if (name == null || name.isEmpty() || name.length() <= 3) return name;
        String words = name.replace('_', ' ').toLowerCase(Locale.ROOT);
        return Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    /** At most {@value #MAX_VALUE} characters, so one huge value can't swell the log. */
    public static String cut(String value) {
        if (value == null || value.length() <= MAX_VALUE) return value;
        return value.substring(0, MAX_VALUE - 1) + "…";
    }

    private static String items(List<String> lines) {
        if (lines.isEmpty()) return null;
        String joined = lines.stream().limit(MAX_ITEMS).collect(Collectors.joining(", "));
        return lines.size() > MAX_ITEMS ? joined + " and " + (lines.size() - MAX_ITEMS) + " more" : joined;
    }

    private static String name(Product product, String customName) {
        if (product != null) return product.getName();
        return customName != null ? customName : "Item";
    }

    private static String yesNo(Boolean b) {
        return b == null ? null : (b ? "Yes" : "No");
    }

    private static String onOff(Boolean b) {
        return b == null ? null : (b ? "On" : "Off");
    }

    private static String blankToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : cut(t);
    }
}
