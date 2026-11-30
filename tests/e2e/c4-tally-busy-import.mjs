// C4: importing from Tally and Busy with the import buttons on the Customers, Suppliers and
// Products pages (26 Oct 2026).
//
// Each file is read into "Check the columns" first (3 Nov 2026) and imported from there.
//
// Correct behaviour asserted, as the owner:
// - A Tally Master.xml (UTF-16 with a byte-order mark, with a broken and a cut-off record) goes in
//   page by page: 4 customers on Customers (details only, no due), 1 supplier on Suppliers (with
//   its balance), 4 products on Products (no stock: since 8 Nov 2026 the Products import takes no qty
//   or godown, Inventory alone changes stock). Each page names only its own bad record.
// - Tally's compound units ("Box of 12 Nos") go in the unit the stock is written in, with the
//   price in that unit and no conversion (30 Oct 2026): "30 Nos" at "4.00/Nos" is Nos at 4,
//   "10 Box" at "48.00/Box" is Box at 48 (no stock, as above).
// - The Busy CSV and the product list below are read by the AI (only a Tally XML has an exact reader
//   since 8 Nov 2026): with no AI key on the server those two parts are noted and the check is ERROR.
// - Each record the import added says who imported it, and from what: the Sharma Kirana Store
//   customer's Payment History panel reads "Added by Owner c4 · <date> · from a Tally XML import".
// - A Busy account list (CSV) whose accounts have no group goes in as customers on Customers,
//   again with no due.
// - A product list chosen on Customers is refused: its review reads no customer ("No rows were read from
//   this file") and keeps Import off, and nothing is saved.
import fs from 'node:fs';
import path from 'node:path';
import { createFirm, DIR, launch, newContext, shot, signIn, sleep, verdict, run, WEB, RESULTS, rand, chooseImportFiles, typeMissingSalePrices } from './lib.mjs';

const ID = 'C4';

/** Opens the row's panel with `button` (its accessible name) for the row showing `text`. */
async function openRow(page, text, button) {
  const row = page.locator('div', { hasText: text }).filter({ has: page.getByRole('button', { name: button }) }).last();
  await row.getByRole('button', { name: button }).click();
}

/** Chooses `file` with the import button on `page`, imports it from the review and returns the message that comes up. */
async function importOn(page, list, file, message) {
  await page.goto(`${WEB}/${list}`);
  await chooseImportFiles(page, file); // the import sheet opens first since 11 Nov 2026
  // The file is read first and shown in "Check the columns"; Import saves it.
  const importBtn = page.getByTestId('import-review-import');
  // The same file on another page asks first ("already imported"); go on.
  const again = page.getByTestId('bulk-import-already-continue');
  // Since 8 Nov 2026 only a Tally XML has an exact reader: a CSV is read by the AI, so a server with no
  // AI key answers at once (400, "…isn't working right now"); say so instead of waiting.
  const aiOff = page.getByText(/isn't working right now/).first();
  await Promise.race([again.waitFor({ timeout: 30000 }).then(() => again.click()), importBtn.waitFor({ timeout: 30000 }),
    aiOff.waitFor({ timeout: 30000 }).then(async () => {
      throw new Error(`${path.basename(file)}: the AI read is off on this server (no AI key for AI_PROVIDER): "${(await aiOff.innerText()).trim()}"`);
    })]).catch((e) => { if (/AI read is off/.test(e.message)) throw e; });
  await importBtn.waitFor({ timeout: 30000 });
  // A row read with no sale price gets one (since 14 Nov 2026 a products import needs it); none for a Tally list.
  await typeMissingSalePrices(page);
  await page.waitForFunction(() => !document.querySelector('[data-testid="import-review-import"]')?.disabled, null, { timeout: 15000 })
    .catch(async () => { throw new Error(`Import stayed off for ${path.basename(file)}: ${(await page.getByTestId('import-review').innerText()).slice(0, 600)}`); });
  await importBtn.click();
  const shown = page.getByText(message).first();
  await shown.waitFor({ timeout: 30000 });
  return shown.innerText();
}

await run(ID, async () => {
  const f = await createFirm('c4');
  const r = rand();
  const xml = fs.readFileSync(path.join(DIR, '../../server/src/test/resources/imports/tally-masters.xml'), 'utf8');
  const tallyFile = path.join(RESULTS, `Master-${r}.xml`);
  fs.writeFileSync(tallyFile, Buffer.concat([Buffer.from([0xff, 0xfe]), Buffer.from(xml, 'utf16le')]));
  const unitsXml = fs.readFileSync(path.join(DIR, '../../server/src/test/resources/imports/tally-compound-units.xml'), 'utf8');
  const unitsFile = path.join(RESULTS, `Units-${r}.xml`);
  fs.writeFileSync(unitsFile, Buffer.concat([Buffer.from([0xff, 0xfe]), Buffer.from(unitsXml, 'utf16le')]));
  const busyFile = path.join(RESULTS, `accounts-${r}.csv`);
  // Plain names (the firm is the check's own): a random tag on them reads as noise to the AI, which may
  // leave it out, and the server then marks the row unread (its name isn't the file's).
  fs.writeFileSync(busyFile, 'Account List\nAccount Name,Mobile No.,Op. Bal.,Dr/Cr\n'
    + 'Kumar Stores,98260 11111,"2,500.00",Dr\nPatel Oils,,"1,200.00",Dr\nTotal,,"3,700.00",\n');
  const itemsFile = path.join(RESULTS, `items-${r}.csv`);
  fs.writeFileSync(itemsFile, 'Item Name,Unit,Sale Price\nTata Salt 1kg,Pkt,28\n');

  const browser = await launch();
  try {
    const page = await (await newContext(browser)).newPage();
    await signIn(page, f.email, f.password);

    // ── Tally, page by page
    const onCustomers = await importOn(page, 'customers', tallyFile, /Imported 4 customers/);
    await shot(page, 'c4-customers');
    const onSuppliers = await importOn(page, 'suppliers', tallyFile, /Imported 1 supplier\b/);
    const onProducts = await importOn(page, 'products', tallyFile, /Imported 4 products/);
    await shot(page, 'c4-products');
    const tallyOk = onCustomers.includes('Broken Ledger') && !onCustomers.includes('Cut Off Item')
      && onProducts.includes('Cut Off Item') && !onProducts.includes('Broken Ledger');

    const customers = await f.owner.get('/customers');
    const list = Array.isArray(customers) ? customers : customers.content;
    const sharma = list.find((c) => c.name === 'Sharma Kirana Store');
    const suppliers = await f.owner.get('/suppliers');
    const mahesh = (Array.isArray(suppliers) ? suppliers : suppliers.content).find((s) => s.name === 'Mahesh Salt Co');
    const products = await f.owner.get('/products?size=50');
    const atta = (products.content ?? products).find((p) => p.name === 'Aashirvaad Atta 10kg');
    const warehouses = await f.owner.get('/warehouses');
    // Since 8 Nov 2026 the Products page's import takes no qty or godown (Inventory alone changes stock):
    // the products go in with no stock, whatever the file says.
    const dataOk = !!sharma && Number(sharma.totalDue) === 0 && sharma.phone === '9876543210'
      && !!mahesh && Number(mahesh.totalDue) === 125000
      && !!atta && Number(atta.stockQuantity) === 0;

    // ── Tally's compound units, in the unit the stock is written in
    const onUnits = await importOn(page, 'products', unitsFile, /Imported 9 products/);
    await shot(page, 'c4-compound-units');
    const withUnits = await f.owner.get('/products?size=50');
    const named = (name) => (withUnits.content ?? withUnits).find((p) => p.name === name);
    const bourbon = named('Bourbon');
    const monaco = named('Monaco');
    const parle = named('Parle-G Biscuit');
    const unitsOk = !!onUnits && bourbon?.unit === 'Nos' && Number(bourbon.stockQuantity) === 0
      && Number(bourbon.sellingPrice) === 4 && monaco?.unit === 'Box' && Number(monaco.stockQuantity) === 0
      && Number(monaco.sellingPrice) === 48 && parle?.unit === 'Box' && Number(parle.stockQuantity) === 0;

    // ── Who added an imported customer, and from what
    await page.goto(`${WEB}/customers`);
    await openRow(page, 'Sharma Kirana Store', 'Payment History');
    await page.getByText('Added by', { exact: false }).first().waitFor({ timeout: 15000 });
    await sleep(300);
    const addedBy = await page.locator('.fixed.inset-0').last().innerText();
    const addedOk = /Added by Owner c4 · .+ · from a Tally XML import/.test(addedBy) && addedBy.includes('From: a Tally XML import');
    await shot(page, 'c4-imported-added-by');

    // Since 8 Nov 2026 only a Tally XML has an exact reader: the two CSVs below are read by the AI. On a
    // server with no AI key each part is noted (aiOff) and the check ends in ERROR, not FAIL.
    const aiOff = [];
    const aiPart = async (name, fn) => {
      try { return await fn(); } catch (e) {
        if (!/AI read is off/.test(e.message)) throw e;
        aiOff.push(`${name}: ${e.message}`);
        return null;
      }
    };

    // ── Busy: accounts with no group, on the Customers page
    const busy = await aiPart('Busy CSV', () => importOn(page, 'customers', busyFile, /Imported 2 customers/));
    const after = await f.owner.get('/customers');
    const all = Array.isArray(after) ? after : after.content;
    const kumar = all.find((c) => c.name === 'Kumar Stores');
    const busyOk = !!busy && !!kumar && Number(kumar.totalDue) === 0 && kumar.phone === '9826011111'
      && all.some((c) => c.name === 'Patel Oils');

    // ── A product list on the Customers page
    // It is read into "Check the columns": its headings aren't a customer's, so Import stays off, saying why.
    const wrongRead = await aiPart('product list on Customers', async () => {
      await page.goto(`${WEB}/customers`);
      await chooseImportFiles(page, itemsFile); // the import sheet opens first since 11 Nov 2026
      const aiOffText = page.getByText(/isn't working right now/).first();
      await Promise.race([page.getByTestId('import-review').waitFor({ timeout: 30000 }),
        aiOffText.waitFor({ timeout: 30000 }).then(async () => {
          throw new Error(`the AI read is off on this server (no AI key for AI_PROVIDER): "${(await aiOffText.innerText()).trim()}"`);
        })]);
      const text = (await page.getByTestId('import-review').innerText()).replace(/\s+/g, ' ');
      const off = await page.getByTestId('import-review-import').isDisabled();
      await page.getByTestId('import-review-cancel').click();
      return { text, off };
    });
    const wrong = wrongRead?.text ?? null;
    const wrongOff = wrongRead?.off ?? false;
    const listed = await f.owner.get('/customers');
    const stillTwo = (Array.isArray(listed) ? listed : listed.content).every((c) => c.name !== 'Tata Salt 1kg');
    // Since 9 Nov 2026 the AI reads the file straight into the customer fields (the column chips and their
    // "Pick the column with the Name" / "heading … isn't imported here" texts were cut): a product list
    // reads no customer, so the review says nothing was read and keeps Import off.
    const wrongOk = !!wrong && wrongOff && stillTwo && /^0 customers/.test(wrong) && wrong.includes('No rows were read from this file');
    await shot(page, 'c4-wrong-page');

    const details = { onCustomers, onSuppliers, onProducts, tallyOk, dataOk, sharmaDue: sharma?.totalDue,
      maheshDue: mahesh?.totalDue, attaStock: atta?.stockQuantity, onUnits, unitsOk,
      bourbon: bourbon && { unit: bourbon.unit, stock: bourbon.stockQuantity, price: bourbon.sellingPrice },
      monaco: monaco && { unit: monaco.unit, stock: monaco.stockQuantity, price: monaco.sellingPrice },
      parle: parle && { unit: parle.unit, stock: parle.stockQuantity },
      addedOk, addedBy, busy, busyOk, wrong, wrongOff, wrongOk, aiOff,
      godown2: warehouses.some((w) => w.name === 'Godown 2') };
    const tallyAllOk = tallyOk && dataOk && unitsOk && addedOk;
    if (aiOff.length && tallyAllOk) {
      verdict(ID, null, `The Tally parts pass (no stock from the Products import, by design since 8 Nov 2026); the AI-read parts couldn't run: ${aiOff.join('; ')}`, details);
      return;
    }
    const correct = tallyAllOk && busyOk && wrongOk;
    verdict(ID, correct,
      correct
        ? 'Tally Master.xml (UTF-16) imported page by page (4 customers with details only, 1 supplier with its balance, 4 products with no stock: the Products import takes none since 8 Nov 2026), each page naming its own bad record; compound units went in the unit their stock is written in (Bourbon Nos at 4, Monaco Box at 48, Parle-G Box); an imported customer says who imported it and from what; a Busy CSV with no groups went in as customers with no due; a product list on Customers was refused.'
        : 'Importing from Tally or Busy with the page buttons did not behave as expected.',
      details);
  } finally {
    await browser.close();
    for (const file of [tallyFile, unitsFile, busyFile, itemsFile]) fs.rmSync(file, { force: true });
  }
});
