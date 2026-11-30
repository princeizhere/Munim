// C49 (22 Nov 2026): a firm's own columns filled from REAL bills and files, read by the REAL AI (owner: "test it
// end to end with real bills … each and every edge case"). Needs a server whose documents AI has a key
// (AI_DOCUMENTS_PROVIDER + its key, as C38's text reads); everything else is the normal local test server.
// STEPS=A,B,… runs some of it (default: all).
//
// The firm's own Products columns: Batch no. (text) · Expiry (date) · HSN (text) · Disc % (number) ·
// Grade (pick list A/B) · Fragile (yes/no) · Rack (text, never on a bill). Customers: Route (pick list
// North/South/East) · Credit days (number) · Last payment (date) · Oldest (days) (number).
// Correct behaviour asserted:
//   A. Update Inventory, a text PDF bill made here (batch, mfg and expiry dates in four spellings, HSN,
//      grade, fragile): the review shows each line's values by kind; a Mfg date is never taken as the
//      expiry; "N/A" expiry and grade "C" (not a choice) come empty; a line with no batch is empty and the
//      product keeps its own batch; Rack (not on the bill) keeps "R-9"; a batch typed over in the review is
//      what's saved; the latest bill replaces an old batch and expiry; the product's history shows it.
//   B. Update Inventory, a photo (PNG) of a bill with Hindi headings (बैच नं., एक्सपायरी): batch and expiry read.
//   C. The real Nestlé bill (SSD 1187, text PDF, an HSN column, no batch or expiry; its two Kit Kat lines at
//      ₹50 are one product by the owner's rule): HSN read on every line;
//      nothing else made up (batch, expiry, grade, fragile, disc all empty); saved, Cerelac's HSN is the
//      newer bill's and its batch from A stays.
//   D. The real DDS 2289 Tally invoice (Disc. % column): Disc % read (60.4 on the pipes, 50 on the rest);
//      nothing else made up.
//   E. Bulk Import of a products CSV with headings in other capitals and punctuation ("BATCH NO", "expiry",
//      "Fragile?", "HSN Code") and values in many spellings ("Aug 2027", "31.12.26", "12.5%", "1,250", Y/no/N):
//      each fills its column; a grade not in the list, "maybe" and a bad date are dropped; the rest saved.
//   F. Bulk Import of an Excel file (.xlsx) with Batch No and Expiry: saved.
//   G. Bulk Import of customers (a dues CSV like the one exported from Munim): "Last payment" and
//      "Oldest (days)" filled; Route (not in the file) empty.
//   H. Import Dues from a photo (PNG) with Route and Credit days: shown per customer, saved; "West" (not a
//      choice) dropped.
//   I. A firm with no own columns reads the bill of A: no own values come back.
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import {
  API, DIR, WEB, chooseImportFiles, createFirm, launch, newContext, run, shot, signIn, sleep, typeMissingMrps,
  typeMissingSalePrices, verdict,
} from './lib.mjs';

const ID = 'C49';
const STEPS = new Set((process.env.STEPS || 'A,B,C,D,E,F,G,H,I').split(',').map((s) => s.trim().toUpperCase()));
const RES = path.join(DIR, '../../server/src/test/resources/imports/universal');
const NESTLE = path.join(RES, 'nestle-ssd-1187.pdf');
const DDS = path.join(RES, 'tally-invoice-dds-2289.pdf');
const TMP = fs.mkdtempSync(path.join(os.tmpdir(), 'c49-'));

// ── Bills made here ──────────────────────────────────────────────────────────
const style = `<style>body{font-family:Arial,sans-serif;font-size:13px;margin:28px;color:#111}
h1{font-size:20px;margin:0}table{border-collapse:collapse;width:100%;margin-top:14px}
th,td{border:1px solid #444;padding:5px 6px;text-align:left}th{background:#eee}.r{text-align:right}</style>`;
const billHtml = (head, cols, rows, foot = '') => `<html><head><meta charset="utf-8">${style}</head><body>${head}
<table><tr>${cols.map((c) => `<th>${c}</th>`).join('')}</tr>
${rows.map((r) => `<tr>${r.map((v, i) => `<td class="${i > 3 ? 'r' : ''}">${v}</td>`).join('')}</tr>`).join('\n')}</table>${foot}</body></html>`;

const M1 = billHtml(
  `<h1>MAHALAXMI TRADERS</h1><div>Wholesale Distributors, Itwari, Nagpur · Ph 0712-2765432 · GSTIN 27AAKFM1234Q1Z5</div>
   <div style="margin-top:8px"><b>TAX INVOICE</b> No: MT/4471/26-27 &nbsp; Date: 22-11-2026 &nbsp; Buyer: GM Sausar</div>`,
  ['Sr', 'Item', 'HSN', 'Batch', 'Mfg', 'Exp', 'Grade', 'Fragile', 'Qty', 'MRP', 'Rate', 'Amount'],
  [
    ['1', 'CERELAC WHEAT APPLE STG1 300G', '19019010', 'CW4521KX', '02/26', '08/27', 'A', 'No', '6 PC', '285.00', '248.00', '1,488.00'],
    ['2', 'LACTOGEN PRO1 400G BIB', '19011010', 'LP7781', '05/26', 'Aug-2027', 'B', 'No', '12 PC', '460.00', '401.00', '4,812.00'],
    ['3', 'NESCAFE CLASSIC JAR 50G', '21011110', '', '06/26', '31.12.2026', 'C', 'Yes', '12 PC', '210.00', '178.00', '2,136.00'],
    ['4', 'MILKMAID 400G TIN', '04029920', 'MM-09', '', 'N/A', 'A', 'Y', '24 PC', '150.00', '129.00', '3,096.00'],
    ['5', 'BOROSIL GLASS JAR 1L', '70109000', 'GJ-1', '', '', 'B', 'Yes', '10 PC', '120.00', '90.00', '900.00'],
  ],
  '<div style="margin-top:10px;text-align:right"><b>Total ₹12,432.00</b></div>',
);
const M2 = billHtml(
  `<h1>श्री गणेश एजेंसी (SHREE GANESH AGENCY)</h1><div>सौसर, म.प्र. · मो. 9425012345</div>
   <div style="margin-top:8px">बिल नं. SGA/118 &nbsp; दिनांक 21/11/2026</div>`,
  ['क्र.', 'माल का नाम', 'बैच नं.', 'एक्सपायरी', 'मात्रा', 'MRP', 'रेट', 'रकम'],
  [
    ['1', 'MAGGI 2MIN MASALA 70G', 'MG2201', '03/27', '96 PC', '14.00', '11.90', '1,142.40'],
    ['2', 'MUNCH 5/- 8.9G', 'MU88', '12/26', '120 PC', '5.00', '4.15', '498.00'],
    ['3', 'BAR ONE 10/- 18G', '', '', '80 PC', '10.00', '8.30', '664.00'],
  ],
  '<div style="margin-top:10px;text-align:right">कुल रकम ₹2,304.40</div>',
);
const DUES = billHtml(
  '<h1>Udhaar list — 20 Nov 2026</h1>',
  ['Customer', 'Bill no.', 'Date', 'Amount', 'Route', 'Credit days'],
  [
    ['Sharma Kirana Store', 'GM-101', '02/11/2026', '4,500', 'North', '30'],
    ['Gupta General Store', 'GM-117', '09/11/2026', '2,250', 'West', '15'],
  ],
);

/** The bill made into a PDF and a PNG, by Chromium. */
async function makeFiles(browser) {
  const ctx = await browser.newContext({ viewport: { width: 1000, height: 700 } });
  const p = await ctx.newPage();
  const out = {};
  for (const [name, html, kinds] of [['m1', M1, ['pdf']], ['m2', M2, ['png']], ['dues', DUES, ['png']]]) {
    await p.setContent(html, { waitUntil: 'load' });
    if (kinds.includes('pdf')) { out[`${name}.pdf`] = path.join(TMP, `${name}.pdf`); await p.pdf({ path: out[`${name}.pdf`], format: 'A4', printBackground: true }); }
    if (kinds.includes('png')) { out[`${name}.png`] = path.join(TMP, `${name}.png`); await p.screenshot({ path: out[`${name}.png`], fullPage: true }); }
  }
  await ctx.close();
  // Products CSV: headings in other capitals and punctuation, values in many spellings.
  out['items.csv'] = path.join(TMP, 'items.csv');
  fs.writeFileSync(out['items.csv'], [
    'Name,Company,Unit,MRP,Sale Price,BATCH NO,expiry,HSN Code,Grade,Fragile?,Disc %',
    'Babool Paste 10/-,DABUR,PC,10,7.70,BB-11,2027-08-31,33061020,A,Y,5',
    'Hajmola 50 Tab,DABUR,PC,50,41,HJ-22,08/27,30049011,b,no,12.5%',
    'Odomos Cream 50g,DABUR,PC,105,92,OD-33,Aug 2027,33049990,Z,yes,7',
    'Real Juice 1L,DABUR,PC,120,104,RJ-44,31.12.26,22029920,B,maybe,"1,250"',
    'Vatika Oil 150ml,DABUR,PC,95,82,,not a date,33059011,A,N,',
  ].join('\n') + '\n');
  // A small .xlsx (inline strings), made with Python's zipfile.
  out['items.xlsx'] = path.join(TMP, 'items.xlsx');
  execFileSync('python3', ['-I', '-c', XLSX_PY, out['items.xlsx']]);
  return out;
}
const XLSX_PY = String.raw`
import sys, zipfile
rows = [["Item Name","MRP","Sale Price","Batch No","Expiry"],["Glucon-D 500g","199","172","GD-500","2027-05-31"],["Pudin Hara 10ml","30","25","PH-10","06/27"]]
def cell(r,c,v):
    ref = chr(65+c)+str(r+1)
    return '<c r="%s" t="inlineStr"><is><t>%s</t></is></c>' % (ref, v)
sheet = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>' + ''.join('<row r="%d">%s</row>' % (i+1, ''.join(cell(i,j,v) for j,v in enumerate(r))) for i,r in enumerate(rows)) + '</sheetData></worksheet>'
z = zipfile.ZipFile(sys.argv[1], 'w', zipfile.ZIP_DEFLATED)
z.writestr('[Content_Types].xml', '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>')
z.writestr('_rels/.rels', '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>')
z.writestr('xl/workbook.xml', '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Items" sheetId="1" r:id="rId1"/></sheets></workbook>')
z.writestr('xl/_rels/workbook.xml.rels', '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>')
z.writestr('xl/worksheets/sheet1.xml', sheet)
z.close()
`;

// ── Helpers ──────────────────────────────────────────────────────────────────
const list = (x) => (Array.isArray(x) ? x : x?.content ?? []);
const norm = (s) => String(s ?? '').replace(/\s+/g, ' ').trim();

await run(ID, async () => {
  const problems = [];
  const details = {};
  const expect = (ok, what) => { if (!ok) problems.push(what); };
  const f = await createFirm('c49');
  const cols = await f.owner.put('/columns/products', [
    { name: 'Batch no.', kind: 'text' }, { name: 'Expiry', kind: 'date' }, { name: 'HSN', kind: 'text' },
    { name: 'Disc %', kind: 'number' }, { name: 'Grade', kind: 'choice', choices: ['A', 'B'] },
    { name: 'Fragile', kind: 'yesno' }, { name: 'Rack', kind: 'text' },
  ]);
  const K = Object.fromEntries(list(cols).filter((c) => /^c\d+$/.test(c.key ?? '')).map((c) => [c.name, c.key]));
  details.keys = K;
  const ccols = await f.owner.put('/columns/customers', [
    { name: 'Route', kind: 'choice', choices: ['North', 'South', 'East'] }, { name: 'Credit days', kind: 'number' },
    { name: 'Last payment', kind: 'date' }, { name: 'Oldest (days)', kind: 'number' },
  ]);
  const CK = Object.fromEntries(list(ccols).filter((c) => /^c\d+$/.test(c.key ?? '')).map((c) => [c.name, c.key]));
  details.customerKeys = CK;

  // Products the firm already has, with values of their own.
  const cerelac = await f.owner.post('/products', { name: 'Cerelac 1', mrp: 285, sellingPrice: 270, costPrice: 240, unit: 'PC',
    stockQuantity: 0, extra: { [K['Batch no.']]: 'OLD-1', [K.Expiry]: '2026-01-31', [K.Rack]: 'R-9' } });
  const nescafe = await f.owner.post('/products', { name: 'Nescafe Classic 50g', mrp: 210, sellingPrice: 200, costPrice: 170, unit: 'PC',
    stockQuantity: 0, extra: { [K['Batch no.']]: 'NB-1', [K.Rack]: 'R-2' } });
  const products = async () => list(await f.owner.get('/products?page=0&size=100'));
  const byName = async (re) => (await products()).find((p) => re.test(p.name));
  const extraOf = async (id) => (await f.owner.get(`/products/${id}`))?.extra ?? {};

  const browser = await launch();
  try {
    const files = await makeFiles(browser);
    const ctx = await newContext(browser, { viewport: { width: 1600, height: 1000 } });
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    const dialog = page.locator('[role="dialog"]', { hasText: 'Update Inventory from Bill' });

    /** Update Inventory reads `file`; returns each review line's name and own-column values. */
    const readBill = async (file, tag) => {
      await page.goto(`${WEB}/inventory`);
      await chooseImportFiles(page, file);
      const again = page.getByTestId('bulk-import-already-continue');
      await Promise.race([
        again.waitFor({ timeout: 120000 }).then(() => again.click()),
        dialog.getByText(/Review \d+ items?/).first().waitFor({ timeout: 120000 }),
      ]);
      await dialog.getByText(/Review \d+ items?/).first().waitFor({ timeout: 120000 });
      await sleep(500);
      const lines = await dialog.locator('tr').evaluateAll((trs, keys) => trs.map((tr) => {
        const name = tr.querySelector('[data-testid^="inventory-line-name-"]')?.value
          ?? tr.querySelector('td')?.innerText ?? '';
        const own = {};
        for (const k of keys) {
          const cell = tr.querySelector(`[data-testid^="inventory-line-own-${k}-"]`);
          if (!cell) continue;
          const el = cell.querySelector('input,select');
          own[k] = el ? { value: el.value, placeholder: el.getAttribute('placeholder') ?? '' } : null;
        }
        return Object.keys(own).length ? { name: name.replace(/\s+/g, ' ').trim(), own } : null;
      }).filter(Boolean), Object.values(K));
      await shot(page, `c49-${tag}-review`);
      return lines;
    };
    const saveBill = async (tag) => {
      await typeMissingMrps(dialog);
      await typeMissingSalePrices(dialog);
      const save = dialog.getByTestId('inventory-bill-save');
      await sleep(300);
      if (!(await save.isEnabled())) {
        await shot(page, `c49-${tag}-cant-save`);
        throw new Error(`${tag}: Save purchase is disabled: ${norm(await dialog.innerText()).slice(-400)}`);
      }
      await save.click();
      await dialog.waitFor({ state: 'hidden', timeout: 30000 });
      await sleep(800);
    };
    const v = (line, col) => line?.own?.[K[col]]?.value ?? null;
    const lineOf = (lines, re) => lines.find((l) => re.test(l.name)) ?? null;

    if (STEPS.has('A')) {
      const lines = await readBill(files['m1.pdf'], 'a');
      details.A = lines.map((l) => ({ name: l.name, ...Object.fromEntries(Object.entries(K).map(([n, k]) => [n, l.own[k]?.value ?? null])) }));
      // In the bill's order (a product already in Munim shows its row number, not a name box).
      const [cer, lac, nes, mm, jar] = lines;
      expect(lines.length === 5, `A: 5 lines in the review (${lines.length})`);
      expect(v(cer, 'Batch no.') === 'CW4521KX' && v(cer, 'HSN') === '19019010' && v(cer, 'Grade') === 'A',
        `A: Cerelac batch/HSN/grade (${JSON.stringify(cer?.own)})`);
      expect((v(cer, 'Expiry') ?? '').startsWith('2027-08'), `A: Cerelac expiry 08/27, not its Mfg 02/26 (${v(cer, 'Expiry')})`);
      expect((v(lac, 'Expiry') ?? '').startsWith('2027-08'), `A: Lactogen expiry Aug-2027 (${v(lac, 'Expiry')})`);
      expect(v(nes, 'Expiry') === '2026-12-31', `A: Nescafe expiry 31.12.2026 (${v(nes, 'Expiry')})`);
      expect(!v(nes, 'Batch no.'), `A: Nescafe has no batch on the bill, so none read (${v(nes, 'Batch no.')})`);
      expect(!v(nes, 'Grade'), `A: Nescafe grade "C" isn't a choice: empty (${v(nes, 'Grade')})`);
      expect(v(nes, 'Fragile') === 'yes' && v(mm, 'Fragile') === 'yes' && v(cer, 'Fragile') === 'no', `A: Fragile Yes/Y/No (${v(nes, 'Fragile')}, ${v(mm, 'Fragile')}, ${v(cer, 'Fragile')})`);
      expect(!v(mm, 'Expiry'), `A: Milkmaid expiry "N/A": empty (${v(mm, 'Expiry')})`);
      expect(lines.every((l) => !v(l, 'Rack') && !v(l, 'Disc %')), 'A: Rack and Disc % (not on the bill) empty on every line');
      expect(v(jar, 'Batch no.') === 'GJ-1' && v(jar, 'Grade') === 'B', `A: the glass jar's batch and grade (${JSON.stringify(jar?.own)})`);
      // Typed over in the review: Milkmaid's batch.
      const mmIdx = lines.indexOf(mm);
      if (mmIdx >= 0) await dialog.getByLabel(`Batch no., row ${mmIdx + 1}`).fill('MM-EDIT');
      await saveBill('a');
      const ec = await extraOf(cerelac.id);
      const en = await extraOf(nescafe.id);
      const pm = await byName(/milkmaid/i);
      const em = pm ? await extraOf(pm.id) : {};
      details.A_saved = { cerelac: ec, nescafe: en, milkmaid: em };
      expect(ec[K['Batch no.']] === 'CW4521KX' && (ec[K.Expiry] ?? '').startsWith('2027-08') && ec[K.Rack] === 'R-9',
        `A: Cerelac saved with the new batch and expiry, Rack R-9 kept (${JSON.stringify(ec)})`);
      expect(en[K['Batch no.']] === 'NB-1' && en[K.Expiry] === '2026-12-31' && en[K.Rack] === 'R-2' && !en[K.Grade],
        `A: Nescafe keeps its batch NB-1 and rack, gets the expiry, no grade (${JSON.stringify(en)})`);
      expect(em[K['Batch no.']] === 'MM-EDIT' && !em[K.Expiry] && em[K.Fragile] === 'yes', `A: Milkmaid saved as typed (${JSON.stringify(em)})`);
      const hist = await f.owner.get(`/products/${cerelac.id}/history`).catch(() => null);
      const histText = JSON.stringify(hist ?? {});
      details.A_history = histText.slice(0, 600);
      expect(/OLD-1/.test(histText) && /CW4521KX/.test(histText), 'A: Cerelac\'s history shows Batch no. OLD-1 → CW4521KX');
    }

    if (STEPS.has('B')) {
      const lines = await readBill(files['m2.png'], 'b');
      details.B = lines.map((l) => ({ name: l.name, batch: v(l, 'Batch no.'), expiry: v(l, 'Expiry'), hsn: v(l, 'HSN') }));
      const mg = lineOf(lines, /maggi/i), mu = lineOf(lines, /munch/i), bo = lineOf(lines, /bar ?one/i);
      expect(lines.length === 3, `B: 3 lines (${lines.length})`);
      expect(v(mg, 'Batch no.') === 'MG2201' && (v(mg, 'Expiry') ?? '').startsWith('2027-03'), `B: Maggi batch/expiry from Hindi headings (${JSON.stringify(mg?.own)})`);
      expect(v(mu, 'Batch no.') === 'MU88' && (v(mu, 'Expiry') ?? '').startsWith('2026-12'), `B: Munch batch/expiry (${JSON.stringify(mu?.own)})`);
      expect(!v(bo, 'Batch no.') && !v(bo, 'Expiry'), `B: Bar One has none: nothing made up (${JSON.stringify(bo?.own)})`);
      expect(lines.every((l) => !v(l, 'HSN') && !v(l, 'Grade') && !v(l, 'Rack')), 'B: columns not on the bill empty');
      await saveBill('b');
      const pmg = await byName(/maggi/i);
      details.B_saved = pmg ? await extraOf(pmg.id) : null;
      expect(details.B_saved?.[K['Batch no.']] === 'MG2201', `B: Maggi saved with its batch (${JSON.stringify(details.B_saved)})`);
    }

    if (STEPS.has('C')) {
      const lines = await readBill(NESTLE, 'c');
      details.C = lines.map((l) => ({ name: l.name, hsn: v(l, 'HSN'), batch: v(l, 'Batch no.'), expiry: v(l, 'Expiry'), disc: v(l, 'Disc %'), grade: v(l, 'Grade'), fragile: v(l, 'Fragile') }));
      // 16 bill lines; the two Kit Kat lines at ₹50 are one product (owner, 22 Nov 2026: one short name at one MRP).
      expect(lines.length === 15, `C: 15 review lines from the 16 (${lines.length})`);
      expect(lines.every((l) => v(l, 'HSN') === '19053100'), `C: HSN 19053100 read on every line (${lines.filter((l) => v(l, 'HSN') === '19053100').length}/${lines.length})`);
      const madeUp = lines.filter((l) => ['Batch no.', 'Expiry', 'Disc %', 'Grade', 'Fragile', 'Rack'].some((c) => v(l, c)));
      expect(madeUp.length === 0, `C: nothing made up on a bill without them (${JSON.stringify(madeUp.slice(0, 3))})`);
      if (STEPS.has('A')) {
        await saveBill('c');
        const ec = await extraOf(cerelac.id);
        details.C_saved = ec;
        expect(ec[K.HSN] === '19053100' && ec[K['Batch no.']] === 'CW4521KX', `C: Cerelac's HSN is the newer bill's, its batch from A stays (${JSON.stringify(ec)})`);
      }
    }

    if (STEPS.has('D')) {
      const lines = await readBill(DDS, 'd');
      details.D = lines.map((l) => ({ name: l.name, disc: v(l, 'Disc %'), batch: v(l, 'Batch no.'), hsn: v(l, 'HSN') }));
      // 13 bill lines under fewer short names (the owner left the PLASTO naming as it is, 22 Nov 2026).
      expect(lines.length >= 1, `D: lines read (${lines.length})`);
      const discs = lines.map((l) => [l.name, v(l, 'Disc %')]);
      expect(discs.every(([n, d]) => (/pipe/i.test(n) ? d === '60.4' : d === '50')), `D: Disc % 60.4 on the pipes, 50 on the rest (${JSON.stringify(discs)})`);
      const madeUp = lines.filter((l) => ['Batch no.', 'Expiry', 'HSN', 'Grade', 'Fragile', 'Rack'].some((c) => v(l, c)));
      expect(madeUp.length === 0, `D: nothing else made up (${JSON.stringify(madeUp.slice(0, 2))})`);
    }

    // ── Bulk Import ──
    /** Bulk Import on `where` reads `file`; returns the review's own headings and cells by row. */
    const bulkRead = async (where, file, keys, tag) => {
      await page.goto(`${WEB}/${where}`);
      const bulk = page.getByRole('button', { name: 'Bulk Import' });
      await bulk.waitFor({ timeout: 20000 });
      await bulk.click();
      const sheet = page.getByTestId('bulk-import-sheet');
      await sheet.waitFor({ timeout: 10000 });
      await page.locator('input[type="file"][accept*=".xml"]').first().setInputFiles(file);
      const readBtn = sheet.getByTestId('bulk-import-read');
      if (await readBtn.isVisible().catch(() => false)) await readBtn.click({ timeout: 10000 });
      const again = page.getByTestId('bulk-import-already-continue');
      const firstOwn = page.getByTestId(`import-col-own-${keys[0]}`);
      await Promise.race([
        again.waitFor({ timeout: 120000 }).then(() => again.click()),
        firstOwn.waitFor({ timeout: 120000 }),
        page.getByRole('button', { name: /^Import \d+/ }).waitFor({ timeout: 120000 }),
      ]);
      await page.getByRole('button', { name: /^Import \d+/ }).waitFor({ timeout: 120000 });
      await sleep(600);
      const headings = {};
      for (const k of keys) headings[k] = norm(await page.getByTestId(`import-col-own-${k}`).innerText().catch(() => ''));
      const cells = await page.locator('[data-testid^="import-row-own."]').evaluateAll((els) => els.map((e) => ({ id: e.getAttribute('data-testid'), value: e.value ?? e.querySelector?.('input,select')?.value ?? '' })));
      await shot(page, `c49-${tag}-review`);
      return { headings, cells };
    };
    const bulkImport = async (tag, waitFor) => {
      await page.getByRole('button', { name: /^Import \d+/ }).click({ timeout: 10000 });
      const t0 = Date.now();
      while (Date.now() - t0 < 120000) {
        if (await waitFor()) return true;
        await sleep(1500);
      }
      await shot(page, `c49-${tag}-not-imported`);
      return false;
    };
    const cell = (cells, key, row) => cells.find((c) => c.id === `import-row-own.${key}-${row}`)?.value ?? null;

    if (STEPS.has('E')) {
      const r = await bulkRead('products', files['items.csv'], [K['Batch no.'], K.Expiry, K.Grade, K.Fragile, K['Disc %'], K.HSN], 'e');
      details.E_review = r;
      expect(r.headings[K['Batch no.']] && r.headings[K.Expiry] && r.headings[K.Fragile], `E: the review shows Batch no., Expiry and Fragile (${JSON.stringify(r.headings)})`);
      const done = await bulkImport('e', async () => !!(await byName(/vatika/i)));
      expect(done, 'E: the import finished (Vatika Oil made)');
      const get = async (re) => { const p = await byName(re); return p ? extraOf(p.id) : null; };
      const babool = await get(/babool/i), hajmola = await get(/hajmola/i), odomos = await get(/odomos/i), real = await get(/real juice/i), vatika = await get(/vatika/i);
      details.E_saved = { babool, hajmola, odomos, real, vatika };
      expect(babool?.[K['Batch no.']] === 'BB-11' && babool?.[K.Expiry] === '2027-08-31' && babool?.[K.Grade] === 'A' && babool?.[K.Fragile] === 'yes' && babool?.[K['Disc %']] === '5',
        `E: Babool's values (${JSON.stringify(babool)})`);
      expect(hajmola?.[K.Expiry] === '2027-08-31' && hajmola?.[K.Grade] === 'B' && hajmola?.[K.Fragile] === 'no', `E: Hajmola 08/27, grade "b", "no" (${JSON.stringify(hajmola)})`);
      expect(odomos?.[K.Expiry] === '2027-08-31', `E: Odomos "Aug 2027" read as Aug 2027 (${JSON.stringify(odomos)})`);
      expect(!odomos?.[K.Grade], `E: Odomos grade "Z" (not a choice) dropped (${JSON.stringify(odomos)})`);
      expect(real?.[K.Expiry] === '2026-12-31' && !real?.[K.Fragile], `E: Real Juice 31.12.26, "maybe" dropped (${JSON.stringify(real)})`);
      expect(!vatika?.[K['Batch no.']] && !vatika?.[K.Expiry] && vatika?.[K.Fragile] === 'no', `E: Vatika: no batch, a bad date dropped, N = no (${JSON.stringify(vatika)})`);
      // "HSN Code" is the same column by another name: the AI maps it (owner: every column the file has).
      expect(babool?.[K.HSN] === '33061020' && vatika?.[K.HSN] === '33059011', `E: "HSN Code" fills HSN (${JSON.stringify(babool)})`);
      expect(hajmola?.[K['Disc %']] === '12.5' && real?.[K['Disc %']] === '1250', `E: "12.5%" and "1,250" as numbers (${hajmola?.[K['Disc %']]}, ${real?.[K['Disc %']]})`);
      details.E_hajmolaDisc = hajmola?.[K['Disc %']] ?? null;
    }

    if (STEPS.has('F')) {
      const r = await bulkRead('products', files['items.xlsx'], [K['Batch no.'], K.Expiry], 'f');
      details.F_review = r;
      const done = await bulkImport('f', async () => !!(await byName(/pudin/i)));
      expect(done, 'F: the Excel import finished');
      const gd = await byName(/glucon/i), ph = await byName(/pudin/i);
      const eg = gd ? await extraOf(gd.id) : null, ep = ph ? await extraOf(ph.id) : null;
      details.F_saved = { glucon: eg, pudin: ep };
      expect(eg?.[K['Batch no.']] === 'GD-500' && eg?.[K.Expiry] === '2027-05-31' && ep?.[K['Batch no.']] === 'PH-10' && ep?.[K.Expiry] === '2027-06-30',
        `F: Excel values saved (${JSON.stringify(details.F_saved)})`);
    }

    if (STEPS.has('G')) {
      const dues = path.join(TMP, 'customer-dues.csv');
      const real = path.join(os.homedir(), 'Downloads/customer-dues-2026-10-24.csv');
      if (fs.existsSync(real)) fs.copyFileSync(real, dues);
      else fs.writeFileSync(dues, '﻿Customer,City,Phone,Total due,0–7 days,8–15 days,16–30 days,31–60 days,60+ days,Oldest (days),Last payment\n'
        + 'New Krishna Stores,Dudu,9000000107,545748,55150,62860,115790,174170,137778,87,2026-08-20\n'
        + 'Shree Balaji Traders,Phagi,9000000108,12000,0,0,12000,0,0,22,2026-10-02\n');
      details.G_file = fs.existsSync(real) ? 'the real export from Downloads' : 'a copy made here';
      const r = await bulkRead('customers', dues, [CK['Last payment'], CK['Oldest (days)'], CK.Route], 'g');
      details.G_review = { headings: r.headings, cells: r.cells.slice(0, 6) };
      const firstName = fs.readFileSync(dues, 'utf8').split('\n')[1].split(',')[0];
      const done = await bulkImport('g', async () => list(await f.owner.get(`/customers?page=0&size=50&q=${encodeURIComponent(firstName)}`)).length > 0);
      expect(done, `G: the customers import finished (${firstName})`);
      const c = list(await f.owner.get(`/customers?page=0&size=50&q=${encodeURIComponent(firstName)}`))[0];
      const ce = c ? (await f.owner.get(`/customers/${c.id}`))?.extra ?? c.extra ?? {} : {};
      details.G_saved = { name: c?.name, extra: ce };
      expect(/^\d{4}-\d{2}-\d{2}$/.test(ce[CK['Last payment']] ?? '') && /^\d+$/.test(ce[CK['Oldest (days)']] ?? '') && !ce[CK.Route],
        `G: Last payment and Oldest (days) filled, Route empty (${JSON.stringify(ce)})`);
    }

    if (STEPS.has('H')) {
      const sharma = await f.owner.post('/customers', { name: 'Sharma Kirana Store', phone: '9876500111', city: 'Sausar' });
      const gupta = await f.owner.post('/customers', { name: 'Gupta General Store', phone: '9876500222', city: 'Sausar' });
      await page.goto(`${WEB}/customers`);
      await page.getByRole('button', { name: 'Import Dues' }).click({ timeout: 20000 });
      const dd = page.getByRole('dialog', { name: 'Import Dues' });
      await dd.locator('input[type="file"]').setInputFiles(files['dues.png']);
      await dd.getByRole('button', { name: /^Read 1 photo/ }).click({ timeout: 15000 });
      await dd.getByText('Read and matched', { exact: true }).waitFor({ timeout: 120000 });
      await sleep(600);
      const routeS = await dd.getByTestId(`dues-own-${CK.Route}-${sharma.id}`).inputValue().catch(() => null);
      const daysS = await dd.getByTestId(`dues-own-${CK['Credit days']}-${sharma.id}`).inputValue().catch(() => null);
      const routeG = await dd.getByTestId(`dues-own-${CK.Route}-${gupta.id}`).inputValue().catch(() => null);
      const daysG = await dd.getByTestId(`dues-own-${CK['Credit days']}-${gupta.id}`).inputValue().catch(() => null);
      details.H_review = { routeS, daysS, routeG, daysG };
      await shot(page, 'c49-h-review');
      expect(routeS === 'North' && daysS === '30', `H: Sharma's Route North and 30 credit days in the review (${routeS}, ${daysS})`);
      expect(!routeG && daysG === '15', `H: Gupta's "West" isn't a choice: empty; 15 days (${routeG}, ${daysG})`);
      await dd.getByRole('button', { name: /^Save \d+ bills?/ }).click({ timeout: 10000 });
      await dd.waitFor({ state: 'hidden', timeout: 30000 }).catch(() => {});
      await sleep(800);
      const es = (await f.owner.get(`/customers/${sharma.id}`))?.extra ?? {};
      const eg = (await f.owner.get(`/customers/${gupta.id}`))?.extra ?? {};
      details.H_saved = { sharma: es, gupta: eg };
      expect(es[CK.Route] === 'North' && es[CK['Credit days']] === '30' && !eg[CK.Route] && eg[CK['Credit days']] === '15',
        `H: saved (${JSON.stringify(details.H_saved)})`);
    }

    if (STEPS.has('I')) {
      const g = await createFirm('c49i');
      const form = new FormData();
      form.append('file', new Blob([fs.readFileSync(files['m1.pdf'])], { type: 'application/pdf' }), 'm1.pdf');
      let res = await fetch(`${API}/api/v1/imports/read?target=PURCHASE_LINES&wait=50`, { method: 'POST', body: form,
        headers: { Cookie: g.owner.cookie, 'X-Shop-Id': String(g.owner.shopId) } });
      let body = await res.json();
      for (let i = 0; res.status === 202 && i < 60; i++) {
        await sleep(2000);
        res = await fetch(`${API}/api/v1/imports/reads/${encodeURIComponent(body.readId)}`, { headers: { Cookie: g.owner.cookie, 'X-Shop-Id': String(g.owner.shopId) } });
        body = await res.json();
      }
      const rows = body?.preview?.rows ?? [];
      details.I = { status: res.status, rows: rows.length, withExtra: rows.filter((r) => r.values?.extra && Object.keys(r.values.extra).length).length };
      expect(res.status === 200 && rows.length === 5 && details.I.withExtra === 0, `I: a firm with no own columns gets no own values (${JSON.stringify(details.I)})`);
    }
    await ctx.close();
  } finally {
    await browser.close();
    fs.rmSync(TMP, { recursive: true, force: true });
  }
  verdict(ID, problems.length === 0,
    problems.length === 0 ? `Own columns from real bills and files, real AI: steps ${[...STEPS].join(', ')} all as expected.` : problems.join(' | '),
    details);
});
