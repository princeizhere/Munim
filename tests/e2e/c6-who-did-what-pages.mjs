// C6: who did what on products, customers, suppliers and staff (27 Oct 2026).
//
// Like a bill, each of these says who added it and who changed it last, with every change, on the
// record itself (there's no Activity page). The owner adds a product and puts its price up; a
// manager adds a customer and the owner moves them to another city; the owner adds a supplier and
// gives it a company; the owner adds a cashier, makes them an Inventory Manager and disables them.
// Correct behaviour asserted:
// - as the manager (who can see products, customers and suppliers, and since 27 Oct 2026 edit
//   them too, so the product row has Edit):
//   (a) Products: the product's History panel says "Added by <owner>", "Last changed by <owner>"
//       and lists the price change; (b) Customers: the customer's panel says "Added by <manager>" and
//       "Last changed by <owner>", with no Changes list (taken off, owner 25 Nov 2026), and the server's
//       log has the city change; (c) Suppliers: the panel has no history (taken off in ff20519); the
//       server's log has who added the supplier and the company;
// - (d) as the owner, the cashier's "Manage access" dialog's Changes (folded, opened with its button)
//   lists who added them, the role change and the disabling, in order;
// - (e) the manager reads the history of staff in their own firm (Managers manage that firm's
//   staff, 27 Oct 2026), but never the owner's: that's "not found".
import crypto from 'node:crypto';
import { Api, createFirm, createProduct, launch, newContext, rand, run, shot, signIn, sleep, verdict, WEB } from './lib.mjs';

const ID = 'C6';

/** The open slide-over panel or dialog's text. */
async function overlayText(page) {
  await sleep(300);
  return page.locator('.fixed.inset-0').last().innerText();
}

/** Opens the row's panel with `button` (its accessible name) for the row showing `text`. */
async function openRow(page, text, button) {
  const row = page.locator('div', { hasText: text }).filter({ has: page.getByRole('button', { name: button }) }).last();
  await row.getByRole('button', { name: button }).click();
}

await run(ID, async () => {
  const f = await createFirm('c6');
  const r = rand();
  const ownerName = 'Owner c6';
  const phone = () => '9' + String(Math.floor(Math.random() * 1e9)).padStart(9, '0');

  // People: a manager (signs in below) and a cashier the owner changes.
  const managerName = `Meena ${r}`;
  const managerEmail = `manager-c6-${r}@verify.test`;
  const managerPassword = 'Mgr-' + crypto.randomBytes(5).toString('hex');
  await f.owner.post('/people', {
    name: managerName, email: managerEmail, password: managerPassword, firms: [{ shopId: f.shopId, role: 'MANAGER' }],
  });
  const manager = new Api(f.shopId);
  await manager.login(managerEmail, managerPassword);
  const cashierName = `Imran ${r}`;
  const cashier = await f.owner.post('/people', {
    name: cashierName, email: `cashier-c6-${r}@verify.test`, password: 'Cash-' + crypto.randomBytes(5).toString('hex'),
    firms: [{ shopId: f.shopId, role: 'CASHIER' }],
  });
  await f.owner.put(`/people/${cashier.id}/firms`, { firms: [{ shopId: f.shopId, role: 'INVENTORY_MANAGER' }] });
  await f.owner.patch(`/people/${cashier.id}/status`, { active: false });

  // A product, a customer and a supplier, each added and then changed.
  const productName = `Maggi ${r}`;
  const product = await createProduct(f.owner, productName, 55, 50);
  await f.owner.put(`/products/${product.id}`, { name: productName, sellingPrice: 60 });
  const customerName = `Ram Traders ${r}`;
  const customerPhone = phone();
  const customer = await manager.post('/customers', { name: customerName, phone: customerPhone, city: 'Indore' });
  await f.owner.put(`/customers/${customer.id}`, { name: customerName, phone: customerPhone, city: 'Ujjain' });
  const supplierName = `Salt Co ${r}`;
  const supplier = await f.owner.post('/suppliers', { name: supplierName });
  await f.owner.put(`/suppliers/${supplier.id}`, { name: supplierName, company: 'Tata' });

  // (e) The manager reads the history of their firm's staff, never the owner's.
  let managerSeesStaff = null;
  let managerSeesOwner = null;
  try {
    const h = await manager.get(`/people/${cashier.id}/history`);
    managerSeesStaff = Array.isArray(h?.history) && h.history.length > 0;
  } catch {
    managerSeesStaff = false;
  }
  try {
    await manager.get(`/people/${f.ownerId}/history`, { okStatuses: [404] });
    managerSeesOwner = false;
  } catch {
    managerSeesOwner = true;
  }

  const browser = await launch();
  try {
    // ── As the manager ──
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, managerEmail, managerPassword);
    await page.locator('nav a').first().waitFor({ timeout: 15000 });

    // (a) Products.
    await page.goto(`${WEB}/products`);
    await page.getByRole('button', { name: `History of ${productName}` }).click();
    await page.getByText('Last changed by', { exact: false }).first().waitFor({ timeout: 15000 });
    await page.getByText('Changes', { exact: true }).waitFor({ timeout: 15000 });
    const productText = await overlayText(page);
    const canEditProduct = await page.getByRole('button', { name: `Edit ${productName}` }).count() > 0;
    const productOk = productText.includes(`Added by ${ownerName}`) && productText.includes(`Last changed by ${ownerName}`)
      && productText.includes('added the product') && productText.includes('edited the product')
      && /Selling price:\s*Rs 55\s*→\s*Rs 60/.test(productText);
    await shot(page, 'c6-product-history');

    // (b) Customers.
    await page.goto(`${WEB}/customers`);
    await openRow(page, customerName, 'Payment History');
    await page.getByText(`Last changed by ${ownerName}`).first().waitFor({ timeout: 15000 });
    await sleep(1200);
    const customerText = await overlayText(page);
    const customerLog = (await f.owner.get(`/customers/${customer.id}/history`)).history ?? [];
    const customerOk = customerText.includes(`Added by ${managerName}`) && customerText.includes(`Last changed by ${ownerName}`)
      && !/\bchanges\b/i.test(customerText)
      && customerLog.some((e) => e.action === 'CUSTOMER_EDITED' && (e.changes ?? []).some((c) => c.field === 'City' && c.from === 'Indore' && c.to === 'Ujjain'));
    await shot(page, 'c6-customer-history');

    // (c) Suppliers.
    await page.goto(`${WEB}/suppliers`);
    // The supplier's panel shows no Added by or Changes since ff20519 (the owner took them off): the
    // server's log keeps who added the supplier and the company change.
    await openRow(page, supplierName, 'Payment History');
    await page.getByRole('heading', { name: 'Payment History' }).first().waitFor({ timeout: 15000 });
    const supplierText = await overlayText(page);
    const supplierLog = (await f.owner.get(`/suppliers/${supplier.id}/history`)).history ?? [];
    const supplierOk = supplierLog.some((e) => e.action === 'SUPPLIER_CREATED' && e.actorName === ownerName)
      && supplierLog.some((e) => (e.changes ?? []).some((c) => c.field === 'Company' && c.to === 'Tata'));
    await shot(page, 'c6-supplier-history');
    await ctx.close();

    // ── (d) As the owner: Staff ──
    const ownerCtx = await newContext(browser);
    const ownerPage = await ownerCtx.newPage();
    await signIn(ownerPage, f.email, f.password);
    await ownerPage.locator('nav a').first().waitFor({ timeout: 15000 });
    await ownerPage.goto(`${WEB}/staff`);
    await openRow(ownerPage, cashierName, 'Manage access');
    // Changes folds open from a button ("Changes · 3", the last change under it).
    const changesButton = ownerPage.getByRole('button', { name: /^Changes\b/ });
    await changesButton.waitFor({ timeout: 15000 });
    await changesButton.click();
    const staffText = await overlayText(ownerPage);
    const steps = ['added them', 'changed their access', 'disabled them'].map((s) => staffText.indexOf(s));
    const staffOk = staffText.includes(ownerName)
      && steps.every((i) => i >= 0) && steps.slice(1).every((i, k) => i > steps[k])
      && /Role:\s*Cashier\s*→\s*Inventory manager/.test(staffText) && /Can sign in:\s*Yes\s*→\s*No/.test(staffText);
    await shot(ownerPage, 'c6-staff-history');

    const details = {
      productOk, canEditProduct, customerOk, supplierOk, staffOk, managerSeesStaff, managerSeesOwner,
      productText, customerText, supplierText, staffText,
    };
    const correct = productOk && canEditProduct && customerOk && supplierOk && staffOk
      && managerSeesStaff === true && managerSeesOwner === false;
    verdict(ID, correct,
      correct
        ? 'The product showed who added and last changed it, with each change; the customer showed who added and last changed them, with no Changes list, and the server log had the city change; the server log had who added the supplier and its company; the cashier\'s Changes listed who added them, the role change and the disabling, in order; the manager read their firm\'s staff history, not the owner\'s.'
        : 'A record did not show who did what as expected.',
      details);
  } finally {
    await browser.close();
  }
});
