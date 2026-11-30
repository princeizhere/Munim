package com.server.importing.rows;

import com.server.importing.ImportRow;
import com.server.importing.ImportTarget;
import com.server.importing.InterpretedRows;
import com.server.util.Quantities;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The Products import's rows: name, category, company, unit, opening qty, sale, wholesale and cost
 * prices, MRP, godown, barcode. HSN and a serial number are recognised columns that are never read.
 * MRP is kept as the product's MRP (6 Nov 2026), never taken as cost (owner, 3 Nov 2026).
 * <ul>
 *   <li>"60 PC" in the qty cell is 60 PC; a compound unit ("Box of 12 Nos") is kept as the Tally and
 *       Busy readers keep it (the unit its stock is written in; a rate per the other unit is left
 *       out);</li>
 *   <li>stock below 0 starts at 0 (CHECK); stock or a price that can't be read, or is too large, is
 *       UNREAD; a price of 0 is no price;</li>
 *   <li>a row with only its name in a list with a qty column is a group or godown heading
 *       (left out: which it is can't be told, so nothing is guessed from it);</li>
 *   <li>the same item again in another godown is its stock there (noted); in the same godown,
 *       CHECK.</li>
 * </ul>
 */
@Component
public class ProductRows extends TableRows {

    /** A godown name meaning the main one (the product's default godown). */
    private static final Set<String> MAIN_STORE = Set.of("main store", "main location", "main godown", "main", "default", "primary");

    @Override
    public Set<ImportTarget> targets() {
        return EnumSet.of(ImportTarget.PRODUCTS);
    }

    @Override
    void read(Context ctx, int row, Map<String, String> texts, String lineText, Read read) {
        if (texts.size() == 1 && texts.containsKey("name") && ctx.columns.containsKey("qty") && !ctx.vision && !ctx.fixing) {
            // A heading in a grouped stock list ("Sanitary", "Godown 2"): only a name, no stock.
            read.skip = true;
            read.note("Left out: a heading (only a name, no stock).");
            return;
        }
        String name = name(texts.get("name"), 200, ctx, read);
        if (name != null) read.values.put("name", name);
        put(read, "category", text(texts.get("category"), 100));
        put(read, "company", text(texts.get("company"), 100));
        String godown = text(texts.get("godown"), 100);
        if (godown != null && MAIN_STORE.contains(RowValues.key(godown))) godown = null;
        put(read, "godown", godown);
        String barcodeText = texts.get("barcode");
        if (barcodeText != null) {
            String barcode = RowValues.barcode(barcodeText);
            if (barcode == null) read.check("The barcode '" + RowValues.fit(barcodeText, 40) + "' isn't one, so it's left out.");
            put(read, "barcode", barcode);
        }

        String unitText = texts.get("unit");
        String qtyText = texts.get("qty");
        String saleText = texts.get("sale_price"), wholesaleText = texts.get("wholesale_price"), costText = texts.get("cost_price");
        CompoundUnits.Compound compound = CompoundUnits.of(unitText);
        String unit;
        BigDecimal qty = null;
        CompoundUnits.Kept kept = null;
        if (compound != null) {
            kept = CompoundUnits.kept(compound, qtyText, List.of(new String[]{"sale price", saleText},
                    new String[]{"wholesale price", wholesaleText}, new String[]{"cost price", costText}));
            unit = kept.unit();
            if (qtyText != null) {
                qty = CompoundUnits.openingStock(qtyText, compound, kept, read.notes);
                if (qty == null) read.unread("The stock '" + RowValues.fit(qtyText, 40) + "' couldn't be read.");
            }
            read.note("Kept in " + kept.unit() + " (" + kept.why() + ").");
        } else {
            unit = RowValues.unit(unitText);
            if (unit == null && unitText != null) {
                unit = RowValues.fit(unitText.toUpperCase(Locale.ROOT), 20);
                if (unitText.length() > 20) read.note("The unit '" + RowValues.fit(unitText, 40) + "' is cut to 20 characters.");
            }
            if (qtyText != null) {
                RowValues.Qty q = RowValues.quantity(qtyText);
                if (q == null) {
                    read.unread("The stock '" + RowValues.fit(qtyText, 40) + "' couldn't be read.");
                } else {
                    qty = q.value();
                    if (q.unit() != null) {
                        if (unit == null) unit = q.unit();
                        else if (!q.unit().equals(unit)) {
                            read.check("The stock says " + q.unit() + " but the unit column says " + unit + ": kept " + unit + ".");
                        }
                    }
                }
            }
            if (unit == null) unit = ctx.unitHint;
        }
        if (unit != null) read.values.put("unit", unit);

        if (qty != null) {
            if (qty.signum() < 0) {
                read.check("The stock is negative (" + Quantities.format(qty) + "), so it starts at 0.");
                qty = BigDecimal.ZERO;
            } else if (qty.compareTo(RowValues.MAX_STOCK) > 0) {
                read.unread("The stock " + qty.toPlainString() + " is too large.");
                qty = null;
            } else if (Quantities.decimals(qty) > Quantities.MAX_SCALE) {
                BigDecimal r = qty.setScale(Quantities.MAX_SCALE, RoundingMode.HALF_UP);
                read.note("The stock " + qty.toPlainString() + " is rounded to " + Quantities.format(r) + " (Munim keeps 3 decimals).");
                qty = r;
            }
            if (qty != null) read.values.put("qty", Quantities.plain(qty));
        }

        price(read, "sale_price", "sale price", saleText, compound, kept);
        price(read, "wholesale_price", "wholesale price", wholesaleText, compound, kept);
        price(read, "cost_price", "cost price", costText, compound, kept);
        price(read, "mrp", "MRP", texts.get("mrp"), compound, kept);

        if (ctx.vision && name != null && !read.unread
                && java.util.stream.Stream.of("qty", "sale_price", "wholesale_price", "cost_price").noneMatch(read.values::containsKey)) {
            read.check("No stock or price was read on this line.");
        }
    }

    /** A price: rupees to the paisa; 0 is none; below 0 or unreadable as said. */
    private static void price(Read read, String key, String what, String text, CompoundUnits.Compound compound,
                              CompoundUnits.Kept kept) {
        BigDecimal v = money(text, what, RowValues.MAX_LINE, read);
        if (v == null) return;
        if (v.signum() < 0) {
            read.check("The " + what + " is below 0, so it's left out.");
            return;
        }
        if (v.signum() == 0) return;
        if (compound != null) v = CompoundUnits.ratePer(v, text, compound, kept, what, read.notes);
        if (v != null) read.values.put(key, v);
    }

    private static void put(Read read, String key, String value) {
        if (value != null) read.values.put(key, value);
    }

    @Override
    InterpretedRows finish(Context ctx, List<ImportRow> rows) {
        Map<String, Integer> firstByName = new HashMap<>();
        Map<String, Integer> firstByGodown = new HashMap<>();
        List<ImportRow> out = new ArrayList<>(rows.size());
        for (ImportRow r : rows) {
            if ((r.status() == ImportRow.Status.OK || r.status() == ImportRow.Status.CHECK) && r.values().get("name") instanceof String n) {
                String key = RowValues.key(n);
                String godown = RowValues.key((String) r.values().get("godown"));
                Integer first = firstByName.putIfAbsent(key, r.row());
                Integer sameGodown = firstByGodown.putIfAbsent(key + "|" + godown, r.row());
                if (first != null) {
                    List<String> notes = new ArrayList<>(r.notes());
                    ImportRow.Status status = r.status();
                    if (sameGodown != null) {
                        notes.add("The same item as row " + (sameGodown + 1) + (godown.isEmpty() ? "" : ", in the same godown")
                                + ": check it isn't there twice.");
                        status = ImportRow.Status.CHECK;
                    } else {
                        notes.add("The same item as row " + (first + 1) + ": its stock in " + (godown.isEmpty() ? "the main godown" : "this godown")
                                + ".");
                    }
                    r = new ImportRow(r.row(), r.page(), status, r.values(), r.raw(), notes, r.match());
                }
            }
            out.add(r);
        }
        return new InterpretedRows(out, null, List.of());
    }
}
