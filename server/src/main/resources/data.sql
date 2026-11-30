-- Runs at every start. ALTER TABLE and CREATE INDEX lock their table even when there's nothing to do
-- (IF EXISTS and IF NOT EXISTS are checked only once the lock is held), and every firm's billing waits
-- behind that lock while it waits for a long transaction. So each one is in a DO block that first
-- checks whether the change is still needed (to_regclass for an index, information_schema or
-- pg_constraint for the rest), and a start with nothing to change takes none of those locks.
-- schema.sql runs just before this file: every table and column the entities need is there already.
-- Statements that read whole tables to fix rows from before a change run until the end of this file
-- has run once (marker legacy_fixes_once, written at the end), not at every start.
-- pg_trgm only when it's missing: on Supabase every start spent 273 ms on an extension check, most
-- likely Supabase's own guard on CREATE EXTENSION, which ran even when pg_trgm was there.
DO '
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_extension WHERE extname = ''pg_trgm'') THEN CREATE EXTENSION pg_trgm; END IF;
END';

-- Products inserted outside JPA (bulk/SQL imports) can have a NULL optimistic-lock
-- version; Hibernate then fails with "current is null" the first time it updates
-- the row (e.g. stock deduction on billing). Runs every startup; no-op once fixed.
UPDATE products SET version = 0 WHERE version IS NULL;
-- Same rows: a NULL "incomplete" flag means complete (queries test is_incomplete = false).
UPDATE products SET is_incomplete = false WHERE is_incomplete IS NULL;

-- 9 Nov 2026: a bill's one extra charge (bills.extra_charge / extra_charge_note, never on production)
-- became a list (bill_charges). Only where the old columns are there: each bill's charge moves to its
-- first row, then the two columns go. Elsewhere it reads one catalog and changes nothing.
DO '
BEGIN
  IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = current_schema()
              AND table_name = ''bills'' AND column_name = ''extra_charge'') THEN
    INSERT INTO bill_charges (bill_id, position, note, amount)
    SELECT b.id, 0, NULLIF(btrim(b.extra_charge_note), ''''), b.extra_charge
      FROM bills b
     WHERE b.extra_charge > 0
       AND NOT EXISTS (SELECT 1 FROM bill_charges c WHERE c.bill_id = b.id);
    ALTER TABLE bills DROP COLUMN extra_charge;
    ALTER TABLE bills DROP COLUMN IF EXISTS extra_charge_note;
  END IF;
END';

-- Stock is always tracked now (no per-shop switch); drop the retired flag column.
DO '
BEGIN
  IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = current_schema()
              AND table_name = ''shops'' AND column_name = ''stock_tracking_enabled'') THEN
    ALTER TABLE shops DROP COLUMN stock_tracking_enabled;
  END IF;
END';

-- Sale returns: backfill the new counters on existing rows, and drop Hibernate's
-- old CHECK on stock_history.change_type so the new SALE_RETURN value is accepted
-- (ddl-auto=update never refreshes an enum CHECK constraint).
DO '
BEGIN
  IF NOT EXISTS (SELECT 1 FROM app_migrations WHERE name = ''legacy_fixes_once'') THEN
    UPDATE bill_items SET returned_quantity = 0 WHERE returned_quantity IS NULL;
    UPDATE bills SET returned_amount = 0 WHERE returned_amount IS NULL;
    UPDATE bills SET refunded_amount = 0 WHERE refunded_amount IS NULL;
  END IF;
  IF EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = to_regclass(''stock_history'')
              AND conname = ''stock_history_change_type_check'') THEN
    ALTER TABLE stock_history DROP CONSTRAINT stock_history_change_type_check;
  END IF;
END';

-- Bill numbers are DD-MM-YY-NNNN and no longer expose the shop id:
-- "SHOP1-20261021-0003" (or "20261021-0003") -> "21-10-26-0003".
-- Rewrites old-format rows once (no-op afterwards); sequences are counted per shop.
DO '
BEGIN
  IF NOT EXISTS (SELECT 1 FROM app_migrations WHERE name = ''legacy_fixes_once'') THEN
    UPDATE bills SET bill_number = regexp_replace(bill_number, ''^(?:SHOP[0-9]+-)?[0-9]{2}([0-9]{2})([0-9]{2})([0-9]{2})-'', ''\3-\2-\1-'')
     WHERE bill_number ~ ''^(SHOP[0-9]+-)?[0-9]{8}-'';
    UPDATE sale_returns SET return_number = regexp_replace(return_number, ''^(?:SHOP[0-9]+-)?[0-9]{2}([0-9]{2})([0-9]{2})([0-9]{2})-'', ''\3-\2-\1-'')
     WHERE return_number ~ ''^(SHOP[0-9]+-)?[0-9]{8}-'';
  END IF;
END';

-- Warehouses: a shop with none yet gets its Shop as its default (owner, 4 Nov 2026; firms set up
-- before got a "Main Godown"), and stock that predates warehouses is placed in the default.
-- Idempotent: only shops/products not yet set up.
INSERT INTO warehouses (shop_id, name, is_default, is_shop, active, created_at)
SELECT s.id, 'Shop', true, true, true, now() FROM shops s
 WHERE NOT EXISTS (SELECT 1 FROM warehouses w WHERE w.shop_id = s.id);
INSERT INTO warehouse_stock (warehouse_id, product_id, quantity)
SELECT w.id, p.id, COALESCE(p.stock_quantity, 0)
  FROM products p JOIN warehouses w ON w.shop_id = p.shop_id AND w.is_default = true
 WHERE NOT EXISTS (SELECT 1 FROM warehouse_stock ws WHERE ws.product_id = p.id);

-- A bill number is unique within a shop. Any duplicates left over from before the
-- atomic counter keep the oldest bill's number; later copies get "-<id>" appended
-- (no-op when there are none). Then the database enforces it, and once it does there's nothing to look
-- for (the search read every bill twice: 0.6 s a start at 900,000 bills).
-- A retried bill save (same client request id) can only ever create one bill (uk_bills_shop_client_request).
DO '
BEGIN
  IF to_regclass(''uk_bills_shop_bill_number'') IS NULL THEN
    UPDATE bills b SET bill_number = b.bill_number || ''-'' || b.id
     WHERE EXISTS (SELECT 1 FROM bills o WHERE o.shop_id = b.shop_id AND o.bill_number = b.bill_number AND o.id < b.id);
    CREATE UNIQUE INDEX uk_bills_shop_bill_number ON bills (shop_id, bill_number);
  END IF;
  IF to_regclass(''uk_bills_shop_client_request'') IS NULL THEN CREATE UNIQUE INDEX uk_bills_shop_client_request ON bills (shop_id, client_request_id); END IF;
END';

-- ===== Multiple firms under one login (docs/MULTI_FIRM_PLAN.md) =====
-- Runs on every startup; every statement is safe to repeat.

-- Status rules: replace Hibernate's enum CHECKs (they only list the values that
-- existed when the table was made) with the full lists. Keep these lists in step
-- with Shop.Status and Subscription.Status. A rule is made again only when the values
-- it allows (the capitals before each '::' in its definition) differ from its list.
UPDATE shops SET status = 'ACTIVE' WHERE status IS NULL;
DO '
DECLARE
  r record;
BEGIN
  FOR r IN SELECT * FROM (VALUES
             (''shops'', ''shops_status_check'', ARRAY[''PENDING'', ''ACTIVE'', ''SUSPENDED'', ''CLOSED''])) v (tbl, rule, allowed)
  LOOP
    IF (SELECT array_agg(m[1] ORDER BY m[1]) FROM pg_constraint c,
               regexp_matches(pg_get_constraintdef(c.oid), ''([A-Z_]+)[^A-Z_]::'', ''g'') m
         WHERE c.conrelid = to_regclass(r.tbl) AND c.conname = r.rule)
       IS DISTINCT FROM (SELECT array_agg(a ORDER BY a) FROM unnest(r.allowed) a) THEN
      EXECUTE format(''ALTER TABLE %I DROP CONSTRAINT IF EXISTS %I'', r.tbl, r.rule);
      EXECUTE format(''ALTER TABLE %I ADD CONSTRAINT %I CHECK (status IN (%s))'', r.tbl, r.rule,
                     (SELECT string_agg(quote_literal(a), '', '') FROM unnest(r.allowed) a));
    END IF;
  END LOOP;
END';

-- The platform admin is never part of a firm.
UPDATE users SET owner_id = NULL WHERE role = 'SUPER_ADMIN' AND owner_id IS NOT NULL;

-- One-time jobs are recorded in app_migrations, which schema.sql makes.

-- Databases made before this table had done_at named the column applied_at; give them done_at
-- (copied from applied_at) so the code can read when a one-time job ran.
DO '
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                  WHERE table_schema = current_schema() AND table_name = ''app_migrations'' AND column_name = ''done_at'') THEN
    ALTER TABLE app_migrations ADD COLUMN done_at timestamptz;
    IF EXISTS (SELECT 1 FROM information_schema.columns
                WHERE table_schema = current_schema() AND table_name = ''app_migrations'' AND column_name = ''applied_at'') THEN
      EXECUTE ''UPDATE app_migrations SET done_at = applied_at'';
    END IF;
    UPDATE app_migrations SET done_at = now() WHERE done_at IS NULL;
    ALTER TABLE app_migrations ALTER COLUMN done_at SET DEFAULT now();
    ALTER TABLE app_migrations ALTER COLUMN done_at SET NOT NULL;
  END IF;
END';

-- The move to multiple firms, finished (step 7 of docs/MULTI_FIRM_PLAN.md, 31 Oct 2026). Before it, a
-- firm's people were the users whose old single-firm column users.shop_id named it; now its owner is
-- shops.owner_user_id and everyone else is in shop_members, and nothing reads users.shop_id. While that
-- column is still there, anything only it records is moved first, as the one-time move did (marker
-- multi_firm_v1, 24 Oct 2026):
--  - a firm with no owner gets its earliest active owner account;
--  - someone linked to a firm by that column only (working for no owner, in no firm, owning none) becomes
--    a member with their old role (another owner account as Manager) and works for its owner. Anyone the
--    app has given or taken access since works for an owner, so access taken away never comes back.
-- Then, once every firm has an owner, the column is dropped and shops.owner_user_id is made NOT NULL.
-- While a firm still has none, both wait (the admin Overview lists it; set its owner, and the next start
-- finishes). Each change runs only while it's still needed.
DO '
BEGIN
  IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = current_schema()
              AND table_name = ''users'' AND column_name = ''shop_id'') THEN
    UPDATE shops s SET owner_user_id = (
             SELECT u.id FROM users u
              WHERE u.shop_id = s.id AND u.role = ''OWNER'' AND u.is_active IS TRUE
              ORDER BY u.id LIMIT 1)
     WHERE s.owner_user_id IS NULL;
    WITH linked AS (
      UPDATE users u SET owner_id = s.owner_user_id
        FROM shops s
       WHERE s.id = u.shop_id AND s.owner_user_id IS NOT NULL AND u.role <> ''SUPER_ADMIN'' AND u.owner_id IS NULL
         AND NOT EXISTS (SELECT 1 FROM shops o WHERE o.owner_user_id = u.id)
         AND NOT EXISTS (SELECT 1 FROM shop_members m WHERE m.user_id = u.id)
      RETURNING u.id, u.shop_id, u.role)
    INSERT INTO shop_members (shop_id, user_id, role, created_at)
    SELECT shop_id, id, CASE WHEN role = ''OWNER'' THEN ''MANAGER'' ELSE role END, now() FROM linked;
    IF EXISTS (SELECT 1 FROM shops WHERE owner_user_id IS NULL) THEN
      RAISE NOTICE ''users.shop_id kept: some firms have no owner'';
      RETURN;
    END IF;
    ALTER TABLE users DROP COLUMN shop_id;
  END IF;
  IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = current_schema()
              AND table_name = ''shops'' AND column_name = ''owner_user_id'' AND is_nullable = ''YES'')
     AND NOT EXISTS (SELECT 1 FROM shops WHERE owner_user_id IS NULL) THEN
    ALTER TABLE shops ALTER COLUMN owner_user_id SET NOT NULL;
  END IF;
END';

DO '
BEGIN
  IF to_regclass(''uk_shop_members_shop_user'') IS NULL THEN CREATE UNIQUE INDEX uk_shop_members_shop_user ON shop_members (shop_id, user_id); END IF;
  IF to_regclass(''ix_shop_members_user'') IS NULL THEN CREATE INDEX ix_shop_members_user ON shop_members (user_id); END IF;
  IF to_regclass(''ix_shops_owner'') IS NULL THEN CREATE INDEX ix_shops_owner ON shops (owner_user_id); END IF;
  IF to_regclass(''ix_users_owner'') IS NULL THEN CREATE INDEX ix_users_owner ON users (owner_id); END IF;
END';

-- The Viewer role is gone (owner, 31 Oct 2026: "Remove the viewer role, not needed"). A Viewer's
-- access is taken away, never turned into a role that may do more: each Viewer membership is
-- deleted, with a line in that firm's activity log as Staff writes one, and someone left with no
-- firm can't sign in, like anyone taken off every firm. A Viewer's users.role (read by nothing) becomes
-- their first remaining firm's role, or CASHIER, so the rule below holds. Then the role rules stop
-- allowing VIEWER. Runs only while a rule differs from its list (after the multi-firm move above,
-- which could still make Viewers); afterwards it only reads. 16 Nov 2026: a firm can have more owners
-- (OWNER as a membership) and the owner's own roles (CUSTOM), so the lists gained both.
DO '
DECLARE
  members text[] := ARRAY[''OWNER'', ''MANAGER'', ''CASHIER'', ''INVENTORY_MANAGER'', ''ACCOUNTANT'', ''CUSTOM''];
  everyone text[] := ARRAY[''SUPER_ADMIN''] || members;
BEGIN
  IF (SELECT array_agg(m[1] ORDER BY m[1]) FROM pg_constraint c,
             regexp_matches(pg_get_constraintdef(c.oid), ''([A-Z_]+)[^A-Z_]::'', ''g'') m
       WHERE c.conrelid = to_regclass(''shop_members'') AND c.conname = ''shop_members_role_check'')
       IS NOT DISTINCT FROM (SELECT array_agg(a ORDER BY a) FROM unnest(members) a)
     AND (SELECT array_agg(m[1] ORDER BY m[1]) FROM pg_constraint c,
             regexp_matches(pg_get_constraintdef(c.oid), ''([A-Z_]+)[^A-Z_]::'', ''g'') m
       WHERE c.conrelid = to_regclass(''users'') AND c.conname = ''users_role_check'')
       IS NOT DISTINCT FROM (SELECT array_agg(a ORDER BY a) FROM unnest(everyone) a) THEN
    RETURN;
  END IF;
  INSERT INTO audit_log (user_id, shop_id, actor_name, actor_role, area, action, entity_type, entity_id,
                         details, changes, performed_at)
  SELECT NULL, m.shop_id, ''Munim'', NULL, ''STAFF'', ''STAFF_ACCESS_CHANGED'', ''USER'', m.user_id,
         left(u.name || '' can no longer open this firm'', 500), ''[{"field":"Role","from":"Viewer","to":null}]'', now()
    FROM shop_members m JOIN users u ON u.id = m.user_id
   WHERE m.role = ''VIEWER'';
  DELETE FROM shop_members WHERE role = ''VIEWER'';
  UPDATE users u SET role = COALESCE(f.role, ''CASHIER'')
    FROM users v LEFT JOIN LATERAL (SELECT m.role FROM shop_members m JOIN shops s ON s.id = m.shop_id
                                     WHERE m.user_id = v.id AND s.status <> ''CLOSED'' ORDER BY m.shop_id LIMIT 1) f ON true
   WHERE v.id = u.id AND u.role = ''VIEWER'';
  ALTER TABLE shop_members DROP CONSTRAINT IF EXISTS shop_members_role_check;
  EXECUTE format(''ALTER TABLE shop_members ADD CONSTRAINT shop_members_role_check CHECK (role IN (%s))'',
                 (SELECT string_agg(quote_literal(a), '', '') FROM unnest(members) a));
  ALTER TABLE users DROP CONSTRAINT IF EXISTS users_role_check;
  EXECUTE format(''ALTER TABLE users ADD CONSTRAINT users_role_check CHECK (role IN (%s))'',
                 (SELECT string_agg(quote_literal(a), '', '') FROM unnest(everyone) a));
END';

-- ===== Reports =====
-- (One-time jobs are recorded in app_migrations, created above.)

-- Bills made before costs were saved on bill lines: freeze each line's cost once, as the
-- latest purchase price on or before the bill date, else the product's cost price at the
-- time of this backfill. After this, past profit never changes with later cost edits.
UPDATE bill_items bi SET cost_price = COALESCE(
    (SELECT pi.cost_price FROM purchase_items pi JOIN purchases pu ON pu.id = pi.purchase_id JOIN bills b ON b.id = bi.bill_id
      WHERE pi.product_id = bi.product_id AND pu.status <> 'CANCELLED' AND pi.cost_price > 0 AND pu.purchased_at <= b.created_at
      ORDER BY pu.purchased_at DESC, pi.id DESC LIMIT 1),
    (SELECT NULLIF(p.cost_price, 0) FROM products p WHERE p.id = bi.product_id))
 WHERE bi.cost_price IS NULL AND bi.product_id IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM app_migrations WHERE name = 'bill_items_cost_backfill');
INSERT INTO app_migrations (name) SELECT 'bill_items_cost_backfill'
 WHERE NOT EXISTS (SELECT 1 FROM app_migrations WHERE name = 'bill_items_cost_backfill');

-- Purchases: what was paid at purchase is kept apart from later supplier payments
-- (which now pay off the oldest purchases). Until now nothing else changed paid_amount.
UPDATE purchases SET paid_at_purchase = paid_amount WHERE paid_at_purchase IS NULL;
DO '
BEGIN
  IF EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = to_regclass(''purchases'') AND conname = ''purchases_payment_mode_check'') THEN
    ALTER TABLE purchases DROP CONSTRAINT purchases_payment_mode_check;
  END IF;
END';

-- Indexes. Postgres doesn't index foreign keys on its own; without these, reports and
-- lists scan whole tables once a shop has a lot of bills. Each matches a query shape.
DO '
BEGIN
  IF to_regclass(''ix_bills_shop_created'') IS NULL THEN CREATE INDEX ix_bills_shop_created ON bills (shop_id, created_at); END IF;
  IF to_regclass(''ix_bills_customer_open'') IS NULL THEN
    CREATE INDEX ix_bills_customer_open ON bills (customer_id, created_at) WHERE status = ''ACTIVE'' AND due_amount > 0;
  END IF;
  IF to_regclass(''ix_bills_customer'') IS NULL THEN CREATE INDEX ix_bills_customer ON bills (customer_id); END IF;
  -- Billing "Remind me" (6 Nov 2026): each day the reminders are found by their day (BillReminders).
  IF to_regclass(''ix_bills_remind_on'') IS NULL THEN
    CREATE INDEX ix_bills_remind_on ON bills (remind_on) WHERE remind_on IS NOT NULL AND status = ''ACTIVE'' AND due_amount > 0;
  END IF;
  IF to_regclass(''ix_bill_items_bill'') IS NULL THEN CREATE INDEX ix_bill_items_bill ON bill_items (bill_id); END IF;
  IF to_regclass(''ix_bill_charges_bill'') IS NULL THEN CREATE INDEX ix_bill_charges_bill ON bill_charges (bill_id, position); END IF;
  IF to_regclass(''ix_bill_items_product'') IS NULL THEN CREATE INDEX ix_bill_items_product ON bill_items (product_id); END IF;
  IF to_regclass(''ix_payments_bill_paid'') IS NULL THEN CREATE INDEX ix_payments_bill_paid ON payments (bill_id, paid_at); END IF;
  IF to_regclass(''ix_payments_paid_at'') IS NULL THEN CREATE INDEX ix_payments_paid_at ON payments (paid_at); END IF;
  IF to_regclass(''ix_customer_payments_customer'') IS NULL THEN
    CREATE INDEX ix_customer_payments_customer ON customer_payments (customer_id, paid_at);
  END IF;
  IF to_regclass(''ix_customer_payments_paid_at'') IS NULL THEN CREATE INDEX ix_customer_payments_paid_at ON customer_payments (paid_at); END IF;
  IF to_regclass(''ix_sale_returns_shop_created'') IS NULL THEN CREATE INDEX ix_sale_returns_shop_created ON sale_returns (shop_id, created_at); END IF;
  IF to_regclass(''ix_sale_returns_bill'') IS NULL THEN CREATE INDEX ix_sale_returns_bill ON sale_returns (bill_id); END IF;
  IF to_regclass(''ix_purchases_shop_purchased'') IS NULL THEN CREATE INDEX ix_purchases_shop_purchased ON purchases (shop_id, purchased_at); END IF;
  IF to_regclass(''ix_purchases_supplier_open'') IS NULL THEN
    CREATE INDEX ix_purchases_supplier_open ON purchases (supplier_id, purchased_at) WHERE status <> ''CANCELLED'' AND due_amount > 0;
  END IF;
  IF to_regclass(''ix_purchase_items_purchase'') IS NULL THEN CREATE INDEX ix_purchase_items_purchase ON purchase_items (purchase_id); END IF;
  IF to_regclass(''ix_purchase_items_product'') IS NULL THEN CREATE INDEX ix_purchase_items_product ON purchase_items (product_id); END IF;
  IF to_regclass(''ix_supplier_payments_supplier'') IS NULL THEN
    CREATE INDEX ix_supplier_payments_supplier ON supplier_payments (supplier_id, paid_at);
  END IF;
  IF to_regclass(''ix_supplier_payments_paid_at'') IS NULL THEN CREATE INDEX ix_supplier_payments_paid_at ON supplier_payments (paid_at); END IF;
  IF to_regclass(''ix_customers_shop'') IS NULL THEN CREATE INDEX ix_customers_shop ON customers (shop_id); END IF;
  IF to_regclass(''ix_suppliers_shop'') IS NULL THEN CREATE INDEX ix_suppliers_shop ON suppliers (shop_id); END IF;
  IF to_regclass(''ix_products_shop'') IS NULL THEN CREATE INDEX ix_products_shop ON products (shop_id); END IF;
  IF to_regclass(''ix_stock_history_product'') IS NULL THEN CREATE INDEX ix_stock_history_product ON stock_history (product_id); END IF;
  IF to_regclass(''ix_warehouse_stock_product'') IS NULL THEN CREATE INDEX ix_warehouse_stock_product ON warehouse_stock (product_id); END IF;
END';

-- ===== Firm web addresses (docs/FIRM_SUBDOMAINS_SPEC.md) =====
-- The address rule is added once (to change it, drop it here first).
DO '
BEGIN
  IF to_regclass(''uk_shops_subdomain'') IS NULL THEN CREATE UNIQUE INDEX uk_shops_subdomain ON shops (subdomain); END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = to_regclass(''shops'') AND conname = ''shops_subdomain_check'') THEN
    ALTER TABLE shops ADD CONSTRAINT shops_subdomain_check
      CHECK (subdomain IS NULL OR (length(subdomain) BETWEEN 3 AND 40 AND subdomain ~ ''^[a-z0-9]+(-[a-z0-9]+)*$''));
  END IF;
END';
-- Owners can't change a firm's web address any more (29 Oct 2026), so there's no
-- 30-day wait to time: drop the column that held the last change.
DO '
BEGIN
  IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = current_schema()
              AND table_name = ''shops'' AND column_name = ''subdomain_changed_at'') THEN
    ALTER TABLE shops DROP COLUMN subdomain_changed_at;
  END IF;
END';
-- Nobody can change a running firm's web address (30 Oct 2026): no old addresses to
-- redirect or keep from other firms for 90 days. Drops their table (and its index).
DROP TABLE IF EXISTS shop_subdomain_history;

-- ===== Sign-in hand-over between addresses (docs/SIGN_IN_HANDOFF_SPEC.md) =====
-- Expired rows are deleted whenever a new one is added; these keep that cheap.
DO '
BEGIN
  IF to_regclass(''ix_revoked_sessions_expires'') IS NULL THEN CREATE INDEX ix_revoked_sessions_expires ON revoked_sessions (expires_at); END IF;
  IF to_regclass(''ix_sign_in_handoffs_expires'') IS NULL THEN CREATE INDEX ix_sign_in_handoffs_expires ON sign_in_handoffs (expires_at); END IF;
END';

-- ===== Emails and subscription payments =====
-- Guarded steps are DO blocks quoted with '...' (not $$, which Spring's script splitter
-- doesn't understand): they skip with a NOTICE instead of stopping the start, and are
-- tried again on the next one. SetupChecks tells the admin what is blocking them.

-- Emails are saved trimmed and lowercase now (Emails.normalize) and found whatever their
-- capitals. Once: the same for older accounts, except one whose lowercase email another
-- account already has (both stay as they are, for the admin to sort out).
UPDATE users u SET email = lower(btrim(u.email))
 WHERE u.email <> lower(btrim(u.email))
   AND NOT EXISTS (SELECT 1 FROM users o WHERE o.id <> u.id AND lower(btrim(o.email)) = lower(btrim(u.email)))
   AND NOT EXISTS (SELECT 1 FROM app_migrations WHERE name = 'users_email_lower');
INSERT INTO app_migrations (name) SELECT 'users_email_lower'
 WHERE NOT EXISTS (SELECT 1 FROM app_migrations WHERE name = 'users_email_lower');

-- One account per email whatever its capitals; waits while two accounts still differ only in capitals.
DO '
BEGIN
  IF to_regclass(''uk_users_email_lower'') IS NULL THEN
    IF EXISTS (SELECT 1 FROM users GROUP BY lower(email) HAVING count(*) > 1) THEN
      RAISE NOTICE ''uk_users_email_lower skipped: some accounts differ only in capitals'';
    ELSE
      CREATE UNIQUE INDEX uk_users_email_lower ON users (lower(email));
    END IF;
  END IF;
EXCEPTION WHEN OTHERS THEN
  RAISE NOTICE ''uk_users_email_lower skipped: %'', SQLERRM;
END';

-- ===== Online catalogue (at the firm's web address, shops.subdomain) =====
-- Off until the Owner turns it on. (A catalogue_slug column from a test build of the
-- catalogue may be in the table; nothing uses it, and it's left alone.)
UPDATE shops SET catalogue_enabled = false WHERE catalogue_enabled IS NULL;
-- The catalogue always shows prices (29 Oct 2026): drop the retired show/hide flag.
DO '
BEGIN
  IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = current_schema()
              AND table_name = ''shops'' AND column_name = ''catalogue_show_prices'') THEN
    ALTER TABLE shops DROP COLUMN catalogue_show_prices;
  END IF;
END';

-- ===== Purchases and warehouses (25 Oct review) =====

-- A retried purchase save (same client request id) can only ever record one purchase, as for
-- bills. Waits while one shop has a request id on two purchases.
DO '
BEGIN
  IF to_regclass(''uk_purchases_shop_client_request'') IS NULL THEN
    IF EXISTS (SELECT 1 FROM purchases WHERE client_request_id IS NOT NULL
                GROUP BY shop_id, client_request_id HAVING count(*) > 1) THEN
      RAISE NOTICE ''uk_purchases_shop_client_request skipped: a request id is on two purchases of one shop'';
    ELSE
      CREATE UNIQUE INDEX uk_purchases_shop_client_request
          ON purchases (shop_id, client_request_id) WHERE client_request_id IS NOT NULL;
    END IF;
  END IF;
EXCEPTION WHEN OTHERS THEN
  RAISE NOTICE ''uk_purchases_shop_client_request skipped: %'', SQLERRM;
END';

-- One default warehouse per shop (WarehouseService changes it under a lock on the shop).
-- Waits while a shop still has two defaults; SetupChecks names them.
DO '
BEGIN
  IF to_regclass(''uk_warehouses_one_default'') IS NULL THEN
    IF EXISTS (SELECT 1 FROM warehouses WHERE is_default GROUP BY shop_id HAVING count(*) > 1) THEN
      RAISE NOTICE ''uk_warehouses_one_default skipped: a shop has more than one default warehouse'';
    ELSE
      CREATE UNIQUE INDEX uk_warehouses_one_default ON warehouses (shop_id) WHERE is_default;
    END IF;
  END IF;
EXCEPTION WHEN OTHERS THEN
  RAISE NOTICE ''uk_warehouses_one_default skipped: %'', SQLERRM;
END';

-- ===== Payments, references and customers (25 Oct review, round 2) =====

-- A retried payment (same client request id) is recorded once: per bill (a bill's payment),
-- per customer (Customers page) and per supplier (Suppliers page), each of them in one firm;
-- the payment tables have no firm column of their own. Each waits while an id is on two
-- payments already.
DO '
BEGIN
  IF to_regclass(''uk_payments_bill_client_request'') IS NULL THEN
    IF EXISTS (SELECT 1 FROM payments WHERE client_request_id IS NOT NULL
                GROUP BY bill_id, client_request_id HAVING count(*) > 1) THEN
      RAISE NOTICE ''uk_payments_bill_client_request skipped: a request id is on two payments of one bill'';
    ELSE
      CREATE UNIQUE INDEX uk_payments_bill_client_request
          ON payments (bill_id, client_request_id) WHERE client_request_id IS NOT NULL;
    END IF;
  END IF;
EXCEPTION WHEN OTHERS THEN
  RAISE NOTICE ''uk_payments_bill_client_request skipped: %'', SQLERRM;
END';
DO '
BEGIN
  IF to_regclass(''uk_customer_payments_client_request'') IS NULL THEN
    IF EXISTS (SELECT 1 FROM customer_payments WHERE client_request_id IS NOT NULL
                GROUP BY customer_id, client_request_id HAVING count(*) > 1) THEN
      RAISE NOTICE ''uk_customer_payments_client_request skipped: a request id is on two payments of one customer'';
    ELSE
      CREATE UNIQUE INDEX uk_customer_payments_client_request
          ON customer_payments (customer_id, client_request_id) WHERE client_request_id IS NOT NULL;
    END IF;
  END IF;
EXCEPTION WHEN OTHERS THEN
  RAISE NOTICE ''uk_customer_payments_client_request skipped: %'', SQLERRM;
END';
-- 4 Nov 2026: a bill payment moved to its customer's lump sum keeps its request id there; a retry of it
-- (PaymentService.addPayment) finds it by that id alone, as the bill it was on may be someone else's now.
DO '
BEGIN
  IF to_regclass(''ix_customer_payments_client_request'') IS NULL THEN
    CREATE INDEX ix_customer_payments_client_request ON customer_payments (client_request_id) WHERE client_request_id IS NOT NULL;
  END IF;
END';
DO '
BEGIN
  IF to_regclass(''uk_supplier_payments_client_request'') IS NULL THEN
    IF EXISTS (SELECT 1 FROM supplier_payments WHERE client_request_id IS NOT NULL
                GROUP BY supplier_id, client_request_id HAVING count(*) > 1) THEN
      RAISE NOTICE ''uk_supplier_payments_client_request skipped: a request id is on two payments to one supplier'';
    ELSE
      CREATE UNIQUE INDEX uk_supplier_payments_client_request
          ON supplier_payments (supplier_id, client_request_id) WHERE client_request_id IS NOT NULL;
    END IF;
  END IF;
EXCEPTION WHEN OTHERS THEN
  RAISE NOTICE ''uk_supplier_payments_client_request skipped: %'', SQLERRM;
END';

-- One customer per phone number in a firm (the Customers page finds a customer by it, and
-- Pending Orders suggests one for an online order, CustomerRepository.findByShopIdAndMobileIn). Compared as CustomerService does: digits only, a 91 or 0 in front of ten
-- digits dropped; no digits is no phone. Only made when no firm has a number twice already:
-- otherwise skipped, and SetupChecks names those customers.
DO '
BEGIN
  IF to_regclass(''uk_customers_shop_phone'') IS NULL THEN
    IF EXISTS (SELECT 1 FROM customers WHERE regexp_replace(phone, ''[^0-9]'', '''', ''g'') <> ''''
                GROUP BY shop_id,
                         CASE WHEN regexp_replace(phone, ''[^0-9]'', '''', ''g'') ~ ''^91[0-9]{10}$''
                              THEN substr(regexp_replace(phone, ''[^0-9]'', '''', ''g''), 3)
                              WHEN regexp_replace(phone, ''[^0-9]'', '''', ''g'') ~ ''^0[0-9]{10}$''
                              THEN substr(regexp_replace(phone, ''[^0-9]'', '''', ''g''), 2)
                              ELSE regexp_replace(phone, ''[^0-9]'', '''', ''g'') END
               HAVING count(*) > 1) THEN
      RAISE NOTICE ''uk_customers_shop_phone skipped: a firm has two customers with one phone number'';
    ELSE
      CREATE UNIQUE INDEX uk_customers_shop_phone ON customers (shop_id,
          (CASE WHEN regexp_replace(phone, ''[^0-9]'', '''', ''g'') ~ ''^91[0-9]{10}$''
                THEN substr(regexp_replace(phone, ''[^0-9]'', '''', ''g''), 3)
                WHEN regexp_replace(phone, ''[^0-9]'', '''', ''g'') ~ ''^0[0-9]{10}$''
                THEN substr(regexp_replace(phone, ''[^0-9]'', '''', ''g''), 2)
                ELSE regexp_replace(phone, ''[^0-9]'', '''', ''g'') END))
       WHERE regexp_replace(phone, ''[^0-9]'', '''', ''g'') <> '''';
    END IF;
  END IF;
EXCEPTION WHEN OTHERS THEN
  RAISE NOTICE ''uk_customers_shop_phone skipped: %'', SQLERRM;
END';
INSERT INTO app_migrations (name) SELECT 'subscriptions_end_dates'
 WHERE NOT EXISTS (SELECT 1 FROM app_migrations WHERE name = 'subscriptions_end_dates');

-- ===== Activity log: who did what (25 Oct 2026) =====
-- audit_log becomes the activity log: an entry may have no person (an online catalogue order)
-- or no firm (the Munim team's own actions), so both columns may be empty now. Entries written
-- before this get their area and the person's name once.
DO '
DECLARE
  c record;
BEGIN
  FOR c IN SELECT column_name FROM information_schema.columns WHERE table_schema = current_schema()
            AND table_name = ''audit_log'' AND column_name IN (''user_id'', ''shop_id'') AND is_nullable = ''NO''
  LOOP
    EXECUTE format(''ALTER TABLE audit_log ALTER COLUMN %I DROP NOT NULL'', c.column_name);
  END LOOP;
END';
UPDATE audit_log a
   SET area = CASE WHEN a.action = 'STOCK_TRANSFER' THEN 'STOCK' ELSE 'BILLS' END,
       actor_name = COALESCE(a.actor_name, (SELECT u.name FROM users u WHERE u.id = a.user_id))
 WHERE a.area IS NULL
   AND NOT EXISTS (SELECT 1 FROM app_migrations WHERE name = 'legacy_fixes_once');
DO '
BEGIN
  IF to_regclass(''ix_audit_log_shop_at'') IS NULL THEN CREATE INDEX ix_audit_log_shop_at ON audit_log (shop_id, performed_at DESC, id DESC); END IF;
  IF to_regclass(''ix_audit_log_shop_user_at'') IS NULL THEN
    CREATE INDEX ix_audit_log_shop_user_at ON audit_log (shop_id, user_id, performed_at DESC);
  END IF;
  IF to_regclass(''ix_audit_log_shop_area_at'') IS NULL THEN
    CREATE INDEX ix_audit_log_shop_area_at ON audit_log (shop_id, area, performed_at DESC);
  END IF;
  IF to_regclass(''ix_audit_log_entity'') IS NULL THEN
    CREATE INDEX ix_audit_log_entity ON audit_log (shop_id, entity_type, entity_id, performed_at DESC);
  END IF;
  IF to_regclass(''ix_audit_log_actor_role_at'') IS NULL THEN
    CREATE INDEX ix_audit_log_actor_role_at ON audit_log (actor_role, performed_at DESC);
  END IF;
END';

-- ===== Opening dues: paper bills from Import Dues (27 Oct 2026) =====
-- A customer's paper bills read from photos of the dues register, and which Customers-page
-- payments paid them. Payments taken on the Customers page before this were all lump sums.
DO '
BEGIN
  IF to_regclass(''ix_opening_dues_customer_open'') IS NULL THEN
    CREATE INDEX ix_opening_dues_customer_open ON customer_opening_dues (customer_id, bill_date) WHERE due_amount > 0;
  END IF;
  IF to_regclass(''ix_opening_dues_customer'') IS NULL THEN CREATE INDEX ix_opening_dues_customer ON customer_opening_dues (customer_id); END IF;
  IF to_regclass(''ix_opening_dues_shop_open'') IS NULL THEN
    CREATE INDEX ix_opening_dues_shop_open ON customer_opening_dues (shop_id) WHERE due_amount > 0;
  END IF;
  IF to_regclass(''ix_opening_due_payments_due'') IS NULL THEN
    CREATE INDEX ix_opening_due_payments_due ON opening_due_payments (opening_due_id, paid_at);
  END IF;
  IF to_regclass(''ix_opening_due_payments_customer_payment'') IS NULL THEN
    CREATE INDEX ix_opening_due_payments_customer_payment ON opening_due_payments (customer_payment_id);
  END IF;
  IF to_regclass(''ix_payments_customer_payment'') IS NULL THEN
    CREATE INDEX ix_payments_customer_payment ON payments (customer_payment_id) WHERE customer_payment_id IS NOT NULL;
  END IF;
END';
UPDATE customer_payments SET allocation = 'LUMP_SUM' WHERE allocation IS NULL;

-- ===== Decimal quantities (27 Oct 2026) =====
-- Goods are sold in parts of a unit (2.5 kg haldi, 1.5 litres oil), so every quantity column
-- becomes numeric(12,3) (Quantities). ddl-auto=update never changes a column's type, so they are
-- changed here: only the ones not numeric(12,3) yet, so a restart changes nothing. Whole numbers
-- keep their value (7 is 7.000); each table is rewritten once. All or none: on any error, or when
-- a table stays locked for 10 seconds, nothing changes and the start stops with Postgres's reason
-- (the app never runs with a whole-number column: SetupChecks.requireDecimalQuantities); the next
-- start tries again.
DO '
DECLARE
  t record;
BEGIN
  SET LOCAL lock_timeout = ''10s'';
  FOR t IN SELECT table_name,
                  string_agg(format(''ALTER COLUMN %I TYPE numeric(12,3)'', column_name), '', '' ORDER BY column_name) AS changes
             FROM information_schema.columns
            WHERE table_schema = current_schema()
              AND (table_name, column_name) IN (
                    (''products'', ''stock_quantity''), (''products'', ''low_stock_threshold''),
                    (''warehouse_stock'', ''quantity''), (''stock_history'', ''quantity_change''),
                    (''stock_history'', ''stock_before''), (''stock_history'', ''stock_after''),
                    (''bill_items'', ''quantity''), (''bill_items'', ''returned_quantity''),
                    (''sale_return_items'', ''quantity''), (''purchase_items'', ''quantity''),
                    (''purchase_plans'', ''quantity''))
              AND NOT (data_type = ''numeric'' AND numeric_precision = 12 AND numeric_scale = 3)
            GROUP BY table_name
            ORDER BY table_name
  LOOP
    EXECUTE format(''ALTER TABLE %I '', t.table_name) || t.changes;
  END LOOP;
END';

-- ===== Opening due numbers (28 Oct 2026) =====
-- Munim numbers each new opening due itself (OD-02-09-26-0001: its date, then a counter per firm
-- and day in opening_due_sequences) and keeps the number written on the paper in written_ref,
-- which "Already in Munim" compares. Opening dues saved before had the number as written in
-- reference; once, it's copied to written_ref as well, so importing the same photo again still
-- adds nothing. Munim's own numbers are never copied. Then (30 Oct 2026, the owner) those older
-- ones get Munim numbers too, once, right after this file runs: OpeningDueRenumbering, in Java,
-- each firm in its own transaction, marker opening_dues_renumbered.
UPDATE customer_opening_dues
   SET written_ref = reference
 WHERE written_ref IS NULL AND reference IS NOT NULL
   AND reference !~ '^OD-[0-9]{2}-[0-9]{2}-[0-9]{2}-[0-9]{4,}$'
   AND NOT EXISTS (SELECT 1 FROM app_migrations WHERE name = 'opening_dues_written_ref');
INSERT INTO app_migrations (name) SELECT 'opening_dues_written_ref'
 WHERE NOT EXISTS (SELECT 1 FROM app_migrations WHERE name = 'opening_dues_written_ref');
-- One opening due per Munim number in a firm, as bills have (the counter already hands each
-- number out once). Skipped with a NOTICE if older rows somehow clash.
DO '
BEGIN
  IF to_regclass(''uk_opening_dues_shop_number'') IS NULL THEN
    CREATE UNIQUE INDEX uk_opening_dues_shop_number ON customer_opening_dues (shop_id, reference)
     WHERE reference ~ ''^OD-[0-9]{2}-[0-9]{2}-[0-9]{2}-[0-9]{4,}$'';
  END IF;
EXCEPTION WHEN OTHERS THEN
  RAISE NOTICE ''uk_opening_dues_shop_number skipped: %'', SQLERRM;
END';

-- ===== Numbers never repeat (30 Oct 2026) =====
-- Bill numbers (uk_bills_shop_bill_number) and Munim's opening-due numbers (uk_opening_dues_shop_number)
-- are unique within a firm already. A return's number (its bill's number, then -R1, -R2, ...) is
-- too: given under the bill's lock, and a bill's number is never given twice. The database now
-- refuses a repeat as well. Skipped with a NOTICE while older rows clash (returns of bills whose
-- numbers were made unique by the "-<id>" step above keep their old return numbers).
DO '
BEGIN
  IF to_regclass(''uk_sale_returns_shop_number'') IS NULL THEN
    CREATE UNIQUE INDEX uk_sale_returns_shop_number ON sale_returns (shop_id, return_number);
  END IF;
EXCEPTION WHEN OTHERS THEN
  RAISE NOTICE ''uk_sale_returns_shop_number skipped: %'', SQLERRM;
END';

-- ===== Deleted bills (29 Oct 2026) =====
-- The Bills page lists a firm's deleted bills, newest first, from their BILL_DELETED entries; each
-- keeps a full copy of the bill in audit_log.snapshot (added by ddl-auto). An index for that list.
DO '
BEGIN
  IF to_regclass(''ix_audit_log_shop_deleted_bills'') IS NULL THEN
    CREATE INDEX ix_audit_log_shop_deleted_bills ON audit_log (shop_id, performed_at DESC, id DESC)
     WHERE action = ''BILL_DELETED'';
  END IF;
END';

-- ===== Lines keep their unit (29 Oct 2026) =====
-- A product is billed in its own unit (piece, box, bag, kg...), and each bill, purchase and order
-- line keeps the unit it was made in (bill_items.unit, purchase_items.unit and
-- customer_order_items.unit, added by ddl-auto), so changing a product's unit later never changes
-- an old bill. Lines saved before take their product's unit, once; custom lines (no product) stay
-- without one. A restart changes nothing.
UPDATE bill_items bi SET unit = p.unit FROM products p
 WHERE p.id = bi.product_id AND bi.unit IS NULL
   AND NOT EXISTS (SELECT 1 FROM app_migrations WHERE name = 'line_units');
UPDATE purchase_items pi SET unit = p.unit FROM products p
 WHERE p.id = pi.product_id AND pi.unit IS NULL
   AND NOT EXISTS (SELECT 1 FROM app_migrations WHERE name = 'line_units');
INSERT INTO app_migrations (name) SELECT 'line_units'
 WHERE NOT EXISTS (SELECT 1 FROM app_migrations WHERE name = 'line_units');

-- ===== Loading & Delivery (29 Oct 2026) =====
-- Bills for named customers are loaded into vehicles and marked delivered on one page; each load is a
-- row in bill_loads (added by ddl-auto). Only bills made from the day this first starts are on the
-- page (BillLoads.trackedFrom: the start of that day, from this marker's time); older bills count as
-- delivered. Written once, so a restart changes nothing.
INSERT INTO app_migrations (name) SELECT 'delivery_tracking'
 WHERE NOT EXISTS (SELECT 1 FROM app_migrations WHERE name = 'delivery_tracking');
DO '
BEGIN
  IF to_regclass(''ix_bill_loads_bill'') IS NULL THEN CREATE INDEX ix_bill_loads_bill ON bill_loads (bill_id); END IF;
  IF to_regclass(''ix_bill_loads_item'') IS NULL THEN CREATE INDEX ix_bill_loads_item ON bill_loads (bill_item_id); END IF;
  IF to_regclass(''ix_bill_loads_shop_vehicle'') IS NULL THEN
    CREATE INDEX ix_bill_loads_shop_vehicle ON bill_loads (shop_id, vehicle, loaded_at DESC);
  END IF;
  IF to_regclass(''ix_bill_loads_shop_request'') IS NULL THEN
    CREATE INDEX ix_bill_loads_shop_request ON bill_loads (shop_id, client_request_id) WHERE client_request_id IS NOT NULL;
  END IF;
END';
-- 30 Oct 2026: a load no longer needs a vehicle number (ddl-auto never drops NOT NULL); older loads keep theirs.
DO '
BEGIN
  IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = current_schema()
              AND table_name = ''bill_loads'' AND column_name = ''vehicle'' AND is_nullable = ''NO'') THEN
    ALTER TABLE bill_loads ALTER COLUMN vehicle DROP NOT NULL;
  END IF;
END';

-- ===== WhatsApp bills from the firm's own number (30 Oct 2026) =====
-- whatsapp_connections, whatsapp_messages, whatsapp_contacts, whatsapp_events and the customers'
-- whatsapp_* columns are added by ddl-auto. A number is connected to one firm at a time; a bill is
-- sent automatically at most once (one automatic row per bill that hasn't failed); each customer
-- who messages a firm's number is one contact per number. Skipped with a NOTICE if older rows clash.
DO '
BEGIN
  IF to_regclass(''uk_whatsapp_connections_number'') IS NULL THEN
    CREATE UNIQUE INDEX uk_whatsapp_connections_number ON whatsapp_connections (phone_number_id) WHERE status <> ''DISCONNECTED'';
  END IF;
EXCEPTION WHEN OTHERS THEN
  RAISE NOTICE ''uk_whatsapp_connections_number skipped: %'', SQLERRM;
END';
DO '
BEGIN
  IF to_regclass(''uk_whatsapp_messages_auto'') IS NULL THEN
    CREATE UNIQUE INDEX uk_whatsapp_messages_auto ON whatsapp_messages (bill_id) WHERE auto AND status <> ''FAILED'';
  END IF;
EXCEPTION WHEN OTHERS THEN
  RAISE NOTICE ''uk_whatsapp_messages_auto skipped: %'', SQLERRM;
END';
DO '
BEGIN
  IF to_regclass(''uk_whatsapp_contacts_key'') IS NULL THEN
    CREATE UNIQUE INDEX uk_whatsapp_contacts_key ON whatsapp_contacts (phone_number_id, contact_key);
  END IF;
EXCEPTION WHEN OTHERS THEN
  RAISE NOTICE ''uk_whatsapp_contacts_key skipped: %'', SQLERRM;
END';
DO '
BEGIN
  IF to_regclass(''ix_whatsapp_messages_bill'') IS NULL THEN
    CREATE INDEX ix_whatsapp_messages_bill ON whatsapp_messages (bill_id, created_at DESC);
  END IF;
  IF to_regclass(''ix_whatsapp_messages_shop_at'') IS NULL THEN
    CREATE INDEX ix_whatsapp_messages_shop_at ON whatsapp_messages (shop_id, created_at DESC);
  END IF;
  IF to_regclass(''ix_whatsapp_messages_queued'') IS NULL THEN
    CREATE INDEX ix_whatsapp_messages_queued ON whatsapp_messages (next_attempt_at) WHERE status = ''QUEUED'';
  END IF;
  IF to_regclass(''ix_whatsapp_contacts_user'') IS NULL THEN
    CREATE INDEX ix_whatsapp_contacts_user ON whatsapp_contacts (phone_number_id, user_id) WHERE user_id IS NOT NULL;
  END IF;
  IF to_regclass(''ix_customers_whatsapp_user'') IS NULL THEN
    CREATE INDEX ix_customers_whatsapp_user ON customers (shop_id, whatsapp_user_id) WHERE whatsapp_user_id IS NOT NULL;
  END IF;
END';
-- No per-customer WhatsApp opt-in any more (owner, 30 Oct 2026): bills go to every customer with a
-- 10-digit mobile, and a customer's STOP is kept in customers.whatsapp_stopped_at (and by number, below). A STOP
-- noted the old way carries over first (skipped once those columns are gone); then they're dropped,
-- with the contacts' stopped_at that only the opt-in read.
DO '
BEGIN
  UPDATE customers SET whatsapp_stopped_at = COALESCE(whatsapp_opt_in_at, now())
   WHERE whatsapp_opt_in_how = ''STOPPED'' AND whatsapp_stopped_at IS NULL;
EXCEPTION WHEN undefined_column THEN
  NULL;
END';
DO '
DECLARE
  c record;
BEGIN
  FOR c IN SELECT table_name, column_name FROM information_schema.columns
            WHERE table_schema = current_schema()
              AND (table_name, column_name) IN (
                    (''customers'', ''whatsapp_opt_in''), (''customers'', ''whatsapp_opt_in_at''),
                    (''customers'', ''whatsapp_opt_in_by''), (''customers'', ''whatsapp_opt_in_how''),
                    (''whatsapp_contacts'', ''stopped_at''))
  LOOP
    EXECUTE format(''ALTER TABLE %I DROP COLUMN %I'', c.table_name, c.column_name);
  END LOOP;
END';
-- A STOP is kept by number too (whatsapp_opt_outs, added by ddl-auto: one row per firm and number), so
-- it covers a customer added with that number later. STOPs noted before carry over from the customers'
-- 10-digit mobiles, as WhatsApp sends them ("91" and the 10 digits). Skipped with a NOTICE if it fails.
DO '
BEGIN
  IF to_regclass(''uk_whatsapp_opt_outs_number'') IS NULL THEN
    CREATE UNIQUE INDEX uk_whatsapp_opt_outs_number ON whatsapp_opt_outs (shop_id, wa_number);
  END IF;
  INSERT INTO whatsapp_opt_outs (shop_id, wa_number, stopped_at)
  SELECT DISTINCT ON (c.shop_id, right(d.digits, 10)) c.shop_id, ''91'' || right(d.digits, 10), c.whatsapp_stopped_at
    FROM customers c CROSS JOIN LATERAL (SELECT regexp_replace(c.phone, ''\D'', '''', ''g'') AS digits) d
   WHERE c.whatsapp_stopped_at IS NOT NULL
     AND (length(d.digits) = 10 OR (length(d.digits) = 12 AND d.digits LIKE ''91%'') OR (length(d.digits) = 11 AND d.digits LIKE ''0%''))
     AND substr(right(d.digits, 10), 1, 1) BETWEEN ''6'' AND ''9''
   ORDER BY c.shop_id, right(d.digits, 10), c.whatsapp_stopped_at
  ON CONFLICT (shop_id, wa_number) DO NOTHING;
EXCEPTION WHEN OTHERS THEN
  RAISE NOTICE ''whatsapp_opt_outs skipped: %'', SQLERRM;
END';
-- Handled webhook updates are purged after 10 days (WhatsAppSender), by when they were received.
DO '
BEGIN
  IF to_regclass(''ix_whatsapp_events_received'') IS NULL THEN CREATE INDEX ix_whatsapp_events_received ON whatsapp_events (received_at); END IF;
END';

-- ===== Packed at the shop (30 Oct 2026) =====
-- Every firm has one built-in "Shop" (warehouses.is_shop, added by ddl-auto): the loose stock at the
-- counter. Bill lines ticked "packed at shop" take their stock from it and count as loaded at billing.
-- It's never switched off, and picked for a bill's other lines only when it is the default. Rows from
-- before aren't the Shop. A firm already with a godown called "Shop" gets "Shop counter". A new firm
-- starts with its Shop alone, as its default (owner, 4 Nov 2026; StockService.defaultWarehouse).
UPDATE warehouses SET is_shop = false WHERE is_shop IS NULL;
DO '
BEGIN
  IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = current_schema()
              AND table_name = ''warehouses'' AND column_name = ''is_shop'' AND column_default IS DISTINCT FROM ''false'') THEN
    ALTER TABLE warehouses ALTER COLUMN is_shop SET DEFAULT false;
  END IF;
END';
INSERT INTO warehouses (shop_id, name, is_default, is_shop, active, created_at)
SELECT s.id,
       CASE WHEN EXISTS (SELECT 1 FROM warehouses o WHERE o.shop_id = s.id AND lower(o.name) = 'shop')
            THEN 'Shop counter' ELSE 'Shop' END,
       false, true, true, now()
  FROM shops s
 WHERE NOT EXISTS (SELECT 1 FROM warehouses w WHERE w.shop_id = s.id AND w.is_shop);
-- One Shop per firm (StockService.shopWarehouse makes one under a lock on the firm's row).
DO '
BEGIN
  IF to_regclass(''uk_warehouses_one_shop'') IS NULL THEN
    CREATE UNIQUE INDEX uk_warehouses_one_shop ON warehouses (shop_id) WHERE is_shop;
  END IF;
EXCEPTION WHEN OTHERS THEN
  RAISE NOTICE ''uk_warehouses_one_shop skipped: %'', SQLERRM;
END';
-- Each bill line keeps the godown its stock went out from (bill_items.warehouse_id, added by ddl-auto),
-- so edits, cancelling, deleting and returns put it back there. Lines saved before take their bill's
-- godown, else the firm's default, once; custom lines (no product) stay without one.
UPDATE bill_items bi SET warehouse_id = COALESCE(b.warehouse_id,
       (SELECT w.id FROM warehouses w WHERE w.shop_id = b.shop_id AND w.is_default LIMIT 1))
  FROM bills b
 WHERE b.id = bi.bill_id AND bi.warehouse_id IS NULL AND bi.product_id IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM app_migrations WHERE name = 'bill_items_warehouse_v1');
INSERT INTO app_migrations (name) SELECT 'bill_items_warehouse_v1'
 WHERE NOT EXISTS (SELECT 1 FROM app_migrations WHERE name = 'bill_items_warehouse_v1');

-- ===== Safe retries for returns and transfers (security review, 30 Oct 2026) =====
-- A retried save (same client request id) records once, as bills and payments do: a sale return per
-- bill (sale_returns.client_request_id is added by ddl-auto). A stock transfer has no row of its own, so each one saved with an id is noted in
-- stock_transfer_requests, in the transfer's own transaction. Skipped with a NOTICE if older rows clash.
DO '
BEGIN
  IF to_regclass(''uk_sale_returns_bill_client_request'') IS NULL THEN
    CREATE UNIQUE INDEX uk_sale_returns_bill_client_request
        ON sale_returns (bill_id, client_request_id) WHERE client_request_id IS NOT NULL;
  END IF;
EXCEPTION WHEN OTHERS THEN
  RAISE NOTICE ''uk_sale_returns_bill_client_request skipped: %'', SQLERRM;
END';
CREATE TABLE IF NOT EXISTS stock_transfer_requests (
  shop_id           bigint      NOT NULL,
  client_request_id varchar(64) NOT NULL,
  created_at        timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (shop_id, client_request_id)
);

-- ===== Removed firms: restored within 90 days, else deleted for good (owner, 30 and 31 Oct 2026) =====
-- A firm the Munim team removes (Plan Expired) gets shops.removed_at; 90 days later FirmClearing deletes
-- it, its row included, keeping only Munim's revenue, anonymised. Firms it removed before this start
-- their days at this start: those whose removal is logged against the firm itself. (The old payment
-- gate's removals of firms that never started were logged against their request: those, like every
-- firm closed before it started, are never cleared.) A firm that has its date keeps it, so a restart
-- changes nothing. shops.cleared_at (the tombstone's date until 31 Oct 2026) is no longer used.
UPDATE shops s SET removed_at = now()
 WHERE s.status = 'CLOSED' AND s.removed_at IS NULL
   AND EXISTS (SELECT 1 FROM audit_log a
                WHERE a.shop_id = s.id AND a.action = 'UNPAID_FIRM_REMOVED' AND a.entity_type = 'SHOP');

-- ===== Indexes for lists that grow with every firm (performance scan, 30 Oct 2026) =====
-- Each one is built once, on tables that are small today (milliseconds); afterwards the check finds it
-- and takes no lock. Orders: their lines, a firm's list by status, a customer's open orders, the order
-- a bill came from. Returns: a bill's returns and their lines. Purchase plans: a firm's list. WhatsApp:
-- the free messages a number sent this month.
DO '
BEGIN
  IF to_regclass(''ix_sale_return_items_return'') IS NULL THEN
    CREATE INDEX ix_sale_return_items_return ON sale_return_items (sale_return_id);
  END IF;
  IF to_regclass(''ix_sale_return_items_bill_item'') IS NULL THEN
    CREATE INDEX ix_sale_return_items_bill_item ON sale_return_items (bill_item_id);
  END IF;
  IF to_regclass(''ix_purchase_plans_shop'') IS NULL THEN
    CREATE INDEX ix_purchase_plans_shop ON purchase_plans (shop_id, status, created_at DESC);
  END IF;
  IF to_regclass(''ix_whatsapp_messages_number_at'') IS NULL THEN
    CREATE INDEX ix_whatsapp_messages_number_at ON whatsapp_messages (phone_number_id, created_at)
        WHERE kind = ''DOCUMENT'';
  END IF;
END';

-- ===== Voice billing: product names spelt loosely, kept by Postgres (performance scan, 30 Oct 2026) =====
-- The spelling util/Hinglish#loose gives what was said (ProductRepository's voice queries match the
-- two): lower case, "ee" as i, "oo" as u, w as v, ph as f, a doubled letter once, anything but a-z and
-- 0-9 a space. Worked out on every product for every utterance it cost 160 ms at 5,000 products;
-- stored, 17 ms. Added once (rewriting products, milliseconds at today's sizes); afterwards the check
-- finds it and takes no lock.
DO '
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = current_schema()
                  AND table_name = ''products'' AND column_name = ''loose_name'') THEN
    ALTER TABLE products ADD COLUMN loose_name text GENERATED ALWAYS AS (
        regexp_replace(regexp_replace(replace(replace(replace(replace(LOWER(name), ''ee'', ''i''), ''oo'', ''u''),
            ''w'', ''v''), ''ph'', ''f''), ''([a-z])\1+'', ''\1'', ''g''), ''[^a-z0-9]+'', '' '', ''g'')) STORED;
  END IF;
END';

-- ===== Customers and suppliers a page at a time, searched on the server (31 Oct 2026) =====
-- The Customers and Suppliers pages, Take Order and every picker read one page, A to Z, never a firm's
-- whole list. The A to Z order is an index (a page is read in under a millisecond at 20,000 customers,
-- instead of sorting all of them); a customer search (name, city or phone anywhere in it) uses the
-- trigram indexes (pg_trgm, created at the top of this file). Built once, milliseconds on today's
-- tables; afterwards the check finds them and takes no lock.
DO '
BEGIN
  IF to_regclass(''ix_customers_shop_name'') IS NULL THEN
    CREATE INDEX ix_customers_shop_name ON customers (shop_id, lower(name), id);
  END IF;
  IF to_regclass(''ix_customers_name_trgm'') IS NULL THEN
    CREATE INDEX ix_customers_name_trgm ON customers USING gin (lower(name) gin_trgm_ops);
  END IF;
  IF to_regclass(''ix_customers_city_trgm'') IS NULL THEN
    CREATE INDEX ix_customers_city_trgm ON customers USING gin (lower(city) gin_trgm_ops);
  END IF;
  IF to_regclass(''ix_customers_phone_trgm'') IS NULL THEN
    CREATE INDEX ix_customers_phone_trgm ON customers USING gin (phone gin_trgm_ops);
  END IF;
  IF to_regclass(''ix_suppliers_shop_name'') IS NULL THEN
    CREATE INDEX ix_suppliers_shop_name ON suppliers (shop_id, lower(name), id);
  END IF;
END';

-- ===== Imports in the background (long-term speed pass, 31 Oct 2026) =====
-- One row per import run as a job (ImportJobs): whose, in which firm, how far it got, and its answer
-- once done, so the import button can follow it from any server and after a refresh. Rows older than
-- a day are deleted as new imports start; a firm's are cleared with its data (FirmClearing).
CREATE TABLE IF NOT EXISTS import_jobs (
  id           varchar(36) PRIMARY KEY,
  shop_id      bigint      NOT NULL,
  user_id      bigint      NOT NULL,
  kind         varchar(20) NOT NULL,
  status       varchar(10) NOT NULL,
  done         integer     NOT NULL DEFAULT 0,
  total        integer     NOT NULL DEFAULT 0,
  result       text,
  error        text,
  error_status integer,
  created_at   timestamptz NOT NULL DEFAULT now(),
  updated_at   timestamptz NOT NULL DEFAULT now()
);

-- ===== Universal import's files (3 Nov 2026) =====
-- import_uploads (schema.sql) keeps a file 30 minutes for its preview and start (ImportUploads): a firm's
-- newest two are kept (read by firm, newest first), and the sweep deletes by age.
DO '
BEGIN
  IF to_regclass(''ix_import_uploads_shop_created'') IS NULL THEN
    CREATE INDEX ix_import_uploads_shop_created ON import_uploads (shop_id, created_at DESC);
  END IF;
  IF to_regclass(''ix_import_uploads_created'') IS NULL THEN
    CREATE INDEX ix_import_uploads_created ON import_uploads (created_at);
  END IF;
END';

-- ===== Imports that ran (3 Nov 2026) =====
-- import_history (schema.sql): a bill imported again is found by its file's fingerprint, or by its
-- number, before it's imported twice (ImportHistoryService).
DO '
BEGIN
  IF to_regclass(''ix_import_history_shop_file'') IS NULL THEN
    CREATE INDEX ix_import_history_shop_file ON import_history (shop_id, file_hash);
  END IF;
  IF to_regclass(''ix_import_history_shop_content'') IS NULL THEN
    CREATE INDEX ix_import_history_shop_content ON import_history (shop_id, content_hash);
  END IF;
  IF to_regclass(''ix_import_history_shop_number'') IS NULL THEN
    CREATE INDEX ix_import_history_shop_number ON import_history (shop_id, lower(invoice_number));
  END IF;
END';

-- ===== Payments know their firm (long-term speed pass, 31 Oct 2026) =====
-- payments.shop_id (schema.sql adds it; Payment takes it from its bill) lets the day book read a firm's
-- payments in a period through one index. Through bills it read every firm's payments in the period: a
-- month on a server of 35 busy firms, 57,000 rows for one firm's 3,900 (177 ms of the day book's 199).
-- A payment saved without it (by a server from before this, still running during a deploy, or by SQL
-- typed by hand) gets it from its bill, through a trigger. Older payments get it 50,000 at a time, each
-- batch committed on its own so no row stays locked for long, for at most 30 s a start (half the
-- statement timeout when that's shorter: the whole block is one statement); a start that runs out of
-- time leaves the rest to the next one, and the day book also reads a payment that has none yet through
-- its bill (ReportService). A test server's 860,000 payments took under 20 s. The marker
-- payments_shop_id says they're all done.
DO '
BEGIN
  IF to_regprocedure(''payments_fill_shop_id()'') IS NULL THEN
    CREATE FUNCTION payments_fill_shop_id() RETURNS trigger LANGUAGE plpgsql AS ''
    BEGIN
      IF NEW.shop_id IS NULL THEN
        SELECT b.shop_id INTO NEW.shop_id FROM bills b WHERE b.id = NEW.bill_id;
      END IF;
      RETURN NEW;
    END'';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_trigger WHERE tgrelid = to_regclass(''payments'') AND tgname = ''payments_fill_shop_id'') THEN
    CREATE TRIGGER payments_fill_shop_id BEFORE INSERT ON payments
      FOR EACH ROW EXECUTE FUNCTION payments_fill_shop_id();
  END IF;
  IF to_regclass(''ix_payments_shop_paid'') IS NULL THEN
    CREATE INDEX ix_payments_shop_paid ON payments (shop_id, paid_at);
  END IF;
END';
DO '
DECLARE
  upto bigint;
  low bigint := 0;
  started timestamptz := clock_timestamp();
  budget interval := interval ''30 seconds'';
BEGIN
  IF EXISTS (SELECT 1 FROM app_migrations WHERE name = ''payments_shop_id'') THEN RETURN; END IF;
  IF current_setting(''statement_timeout'') <> ''0'' THEN
    budget := least(budget, current_setting(''statement_timeout'')::interval / 2);
  END IF;
  SELECT max(id) INTO upto FROM payments;
  WHILE low < COALESCE(upto, 0) LOOP
    IF clock_timestamp() - started > budget THEN
      RAISE NOTICE ''payments.shop_id filled up to payment %; the rest at the next start'', low;
      RETURN;
    END IF;
    UPDATE payments p SET shop_id = b.shop_id FROM bills b
     WHERE b.id = p.bill_id AND p.id > low AND p.id <= low + 50000 AND p.shop_id IS NULL;
    low := low + 50000;
    COMMIT;
  END LOOP;
  INSERT INTO app_migrations (name) VALUES (''payments_shop_id'');
END';

-- ===== Indexes for a busy firm on a busy server (long-term speed pass, 31 Oct 2026) =====
-- Measured at 10,000 products: the Products page in name order (page 100 sorted the whole catalogue on
-- disk, 28 ms; now 1 ms) and a product name search (lower(name) LIKE, as the search box, the complete-
-- products search and the voice parser ask: 6 ms each, now 0.2 ms). A firm's plan requests (its own,
-- newest first). Categories are found through uk_categories_shop_name (schema.sql). Built once,
-- milliseconds on today's tables; afterwards the check finds them and takes no lock.
-- Unique rules another one already holds, dropped once that one is there (each is one more write per
-- row): uk_firm_requests_open (one PENDING request a firm) is part of uk_firm_requests_waiting (one
-- PENDING or UNPAID); a purchase number is made from the purchase's id, so it can't repeat; categories'
-- (name, shop_id) is uk_categories_shop_name the other way round.
DO '
DECLARE
  c record;
BEGIN
  IF to_regclass(''ix_products_shop_name'') IS NULL THEN
    CREATE INDEX ix_products_shop_name ON products (shop_id, name, id) WHERE is_active;
  END IF;
  IF to_regclass(''ix_products_name_trgm'') IS NULL THEN
    CREATE INDEX ix_products_name_trgm ON products USING gin (lower(name) gin_trgm_ops);
  END IF;
  FOR c IN SELECT k.conrelid::regclass AS tbl, k.conname FROM pg_constraint k
            WHERE k.contype = ''u''
              AND ((k.conrelid = to_regclass(''purchases'')
                    AND k.conkey = ARRAY[(SELECT a.attnum FROM pg_attribute a WHERE a.attrelid = k.conrelid AND a.attname = ''purchase_number'')])
                OR (k.conrelid = to_regclass(''categories'') AND to_regclass(''uk_categories_shop_name'') IS NOT NULL
                    AND k.conkey = ARRAY[(SELECT a.attnum FROM pg_attribute a WHERE a.attrelid = k.conrelid AND a.attname = ''name''),
                                         (SELECT a.attnum FROM pg_attribute a WHERE a.attrelid = k.conrelid AND a.attname = ''shop_id'')]))
  LOOP
    EXECUTE format(''ALTER TABLE %s DROP CONSTRAINT %I'', c.tbl, c.conname);
  END LOOP;
END';

-- ===== Loading & Delivery reads only the bills it can show (heavy queries, 31 Oct 2026) =====
-- bills.delivery_open (schema.sql adds it, false for the bills already there): the bill has goods still
-- to load or on a vehicle, by DeliveryService's figures (to_load > 0 or on_way > 0). The page's counts
-- and its To load and On the way views read only those bills (ix_bills_delivery_open), and Delivered
-- only the bills with a load delivered in its window (ix_bill_loads_shop_delivered); they read every
-- bill since the page went live before: 0.8 s at a year of a busy firm's bills, more every day.
-- Postgres keeps it: after every statement that adds, changes or deletes a bill's lines or loads, it's
-- worked out again for those bills from their lines and loads (bills_delivery_refresh), whichever code
-- or SQL made the change. A new bill starts as open. Bills of a removed firm (CLOSED) are left as they
-- are: nothing changes them but the clearing that deletes them, which would otherwise write each bill
-- twice on its way out. Built once; afterwards each check finds its object and takes no lock.
DO '
DECLARE
  t text;
  e text;
BEGIN
  IF (SELECT column_default FROM information_schema.columns WHERE table_schema = current_schema()
       AND table_name = ''bills'' AND column_name = ''delivery_open'') IS DISTINCT FROM ''true'' THEN
    ALTER TABLE bills ALTER COLUMN delivery_open SET DEFAULT true;
  END IF;
  IF to_regprocedure(''bills_delivery_refresh(bigint[])'') IS NULL THEN
    CREATE FUNCTION bills_delivery_refresh(ids bigint[]) RETURNS void LANGUAGE sql AS ''
      UPDATE bills b SET delivery_open = o.open
        FROM (SELECT x.id,
                     (SELECT COALESCE(SUM(i.quantity - COALESCE(i.returned_quantity, 0)), 0) FROM bill_items i WHERE i.bill_id = x.id)
                   - (SELECT COALESCE(SUM(l.quantity - l.returned_quantity), 0) FROM bill_loads l WHERE l.bill_id = x.id) > 0
                  OR (SELECT COALESCE(SUM(l.quantity - l.returned_quantity), 0) FROM bill_loads l
                       WHERE l.bill_id = x.id AND l.delivered_at IS NULL) > 0 AS open
                FROM unnest(ids) AS x (id)
               WHERE NOT EXISTS (SELECT 1 FROM bills y JOIN shops s ON s.id = y.shop_id
                                  WHERE y.id = x.id AND s.status = ''''CLOSED'''')) o
       WHERE b.id = o.id AND b.delivery_open IS DISTINCT FROM o.open'';
  END IF;
  IF to_regprocedure(''bills_delivery_changed()'') IS NULL THEN
    CREATE FUNCTION bills_delivery_changed() RETURNS trigger LANGUAGE plpgsql AS ''
    BEGIN
      IF TG_OP = ''''INSERT'''' THEN
        PERFORM bills_delivery_refresh(ARRAY(SELECT DISTINCT n.bill_id FROM new_rows n));
      ELSIF TG_OP = ''''DELETE'''' THEN
        PERFORM bills_delivery_refresh(ARRAY(SELECT DISTINCT o.bill_id FROM old_rows o));
      ELSIF TG_TABLE_NAME = ''''bill_items'''' THEN
        -- Only rows whose bill, quantity or returned quantity changed (a price or cost change is no change here).
        PERFORM bills_delivery_refresh(ARRAY(SELECT DISTINCT c.bill_id FROM (
            (SELECT n.id, n.bill_id, n.quantity, n.returned_quantity FROM new_rows n
             EXCEPT SELECT o.id, o.bill_id, o.quantity, o.returned_quantity FROM old_rows o)
            UNION ALL
            (SELECT o.id, o.bill_id, o.quantity, o.returned_quantity FROM old_rows o
             EXCEPT SELECT n.id, n.bill_id, n.quantity, n.returned_quantity FROM new_rows n)) c));
      ELSE
        PERFORM bills_delivery_refresh(ARRAY(SELECT DISTINCT c.bill_id FROM (
            (SELECT n.id, n.bill_id, n.quantity, n.returned_quantity, n.delivered_at FROM new_rows n
             EXCEPT SELECT o.id, o.bill_id, o.quantity, o.returned_quantity, o.delivered_at FROM old_rows o)
            UNION ALL
            (SELECT o.id, o.bill_id, o.quantity, o.returned_quantity, o.delivered_at FROM old_rows o
             EXCEPT SELECT n.id, n.bill_id, n.quantity, n.returned_quantity, n.delivered_at FROM new_rows n)) c));
      END IF;
      RETURN NULL;
    END'';
  END IF;
  FOREACH t IN ARRAY ARRAY[''bill_items'', ''bill_loads''] LOOP
    FOREACH e IN ARRAY ARRAY[''insert'', ''update'', ''delete''] LOOP
      IF NOT EXISTS (SELECT 1 FROM pg_trigger WHERE tgrelid = to_regclass(t) AND tgname = t || ''_delivery_'' || e) THEN
        EXECUTE format(''CREATE TRIGGER %I AFTER %s ON %I REFERENCING %s FOR EACH STATEMENT EXECUTE FUNCTION bills_delivery_changed()'',
                       t || ''_delivery_'' || e, upper(e), t,
                       CASE e WHEN ''insert'' THEN ''NEW TABLE AS new_rows'' WHEN ''delete'' THEN ''OLD TABLE AS old_rows''
                              ELSE ''OLD TABLE AS old_rows NEW TABLE AS new_rows'' END);
      END IF;
    END LOOP;
  END LOOP;
  IF to_regclass(''ix_bills_delivery_open'') IS NULL THEN
    CREATE INDEX ix_bills_delivery_open ON bills (shop_id, created_at)
      WHERE delivery_open AND status = ''ACTIVE'' AND customer_id IS NOT NULL;
  END IF;
  IF to_regclass(''ix_bill_loads_shop_delivered'') IS NULL THEN
    CREATE INDEX ix_bill_loads_shop_delivered ON bill_loads (shop_id, delivered_at) WHERE delivered_at IS NOT NULL;
  END IF;
  IF to_regclass(''ix_bill_loads_shop_open'') IS NULL THEN
    CREATE INDEX ix_bill_loads_shop_open ON bill_loads (shop_id) WHERE delivered_at IS NULL;
  END IF;
END';
-- The bills made before the flag (and since the page went live, a day early to be safe) get theirs once:
-- set where their goods are still to load or on a vehicle (it's never cleared here, so a delivery saved
-- meanwhile can't be undone by it). 50,000 bills at a time, each batch committed on its own, for at most
-- 30 s a start (half the statement timeout when that's shorter); a start that runs out of time leaves the
-- rest to the next one. Until the marker bills_delivery_open is written, DeliveryService reads every bill
-- since the page went live, as it did before.
DO '
DECLARE
  since timestamptz;
  low bigint;
  upto bigint;
  started timestamptz := clock_timestamp();
  budget interval := interval ''30 seconds'';
BEGIN
  IF EXISTS (SELECT 1 FROM app_migrations WHERE name = ''bills_delivery_open'') THEN RETURN; END IF;
  IF current_setting(''statement_timeout'') <> ''0'' THEN
    budget := least(budget, current_setting(''statement_timeout'')::interval / 2);
  END IF;
  SELECT done_at - interval ''1 day'' INTO since FROM app_migrations WHERE name = ''delivery_tracking'';
  SELECT min(id) - 1, max(id) INTO low, upto FROM bills WHERE created_at >= since;
  WHILE low < COALESCE(upto, 0) LOOP
    IF clock_timestamp() - started > budget THEN
      RAISE NOTICE ''bills.delivery_open set up to bill %; the rest at the next start'', low;
      RETURN;
    END IF;
    UPDATE bills b SET delivery_open = true
     WHERE b.id > low AND b.id <= low + 50000 AND b.created_at >= since AND NOT b.delivery_open
       AND ((SELECT COALESCE(SUM(i.quantity - COALESCE(i.returned_quantity, 0)), 0) FROM bill_items i WHERE i.bill_id = b.id)
          - (SELECT COALESCE(SUM(l.quantity - l.returned_quantity), 0) FROM bill_loads l WHERE l.bill_id = b.id) > 0
         OR (SELECT COALESCE(SUM(l.quantity - l.returned_quantity), 0) FROM bill_loads l
              WHERE l.bill_id = b.id AND l.delivered_at IS NULL) > 0);
    low := low + 50000;
    COMMIT;
  END LOOP;
  INSERT INTO app_migrations (name) VALUES (''bills_delivery_open'');
END';

-- ===== Searches and figures that read only what they need (heavy queries, 31 Oct 2026) =====
-- Measured on a server with 920,000 bills, a firm with 300,000 of them:
-- - a bill search (number or customer name, 3 letters or more) through a trigram index on the number,
--   ORed with the customers found by name: a search that matches nothing read every bill of the firm
--   (106 ms a call); now 3 ms;
-- - the firm's open bills (active, something due), read without the table: the Bill Ledger's
--   receivables and the Dues report read these alone, not every bill;
-- - the customers who owe, and the firm's unpaid purchases (the Dues report);
-- - a firm's purchase plans newest first, any status ("All Plans", a page at a time).
-- Built once; afterwards each check finds its index and takes no lock.
DO '
BEGIN
  IF to_regclass(''ix_bills_number_trgm'') IS NULL THEN
    CREATE INDEX ix_bills_number_trgm ON bills USING gin (lower(bill_number) gin_trgm_ops);
  END IF;
  IF to_regclass(''ix_bills_shop_open'') IS NULL THEN
    CREATE INDEX ix_bills_shop_open ON bills (shop_id, customer_id) INCLUDE (created_at, due_amount)
      WHERE status = ''ACTIVE'' AND due_amount <> 0;
  END IF;
  IF to_regclass(''ix_customers_shop_owing'') IS NULL THEN
    CREATE INDEX ix_customers_shop_owing ON customers (shop_id) INCLUDE (total_due) WHERE total_due > 0;
  END IF;
  IF to_regclass(''ix_purchases_shop_open'') IS NULL THEN
    CREATE INDEX ix_purchases_shop_open ON purchases (shop_id, supplier_id) INCLUDE (purchased_at, due_amount)
      WHERE status <> ''CANCELLED'' AND due_amount > 0;
  END IF;
  IF to_regclass(''ix_purchase_plans_shop_created'') IS NULL THEN
    CREATE INDEX ix_purchase_plans_shop_created ON purchase_plans (shop_id, created_at DESC, id DESC);
  END IF;
END';
-- A bill shows only its own due (owner, 1 Nov 2026): the customer's balance before the bill
-- (bills.previous_balance, added the same day and never shipped) goes, only while it's still there.
DO '
BEGIN
  IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = current_schema()
              AND table_name = ''bills'' AND column_name = ''previous_balance'') THEN
    ALTER TABLE bills DROP COLUMN IF EXISTS previous_balance;
  END IF;
END';

-- ===== Done once: the fixes for rows from before a change (long-term speed pass, 31 Oct 2026) =====
-- The Munim apps are free on every plan (owner, 5 Nov 2026): their unlocks, their prices and the app an
-- order unlocked go. None was ever bought on the live site.
DROP TABLE IF EXISTS firm_app_unlocks;
DROP TABLE IF EXISTS app_prices;
-- Every import is read by the AI into fixed fields since 8 Nov 2026: the saved column mappings of the old
-- column mapper are never read again (owner, 12 Nov 2026: drop it).
DROP TABLE IF EXISTS import_mappings;

-- The statements above marked legacy_fixes_once read whole tables (bills, bill lines, the activity log)
-- for rows no save makes any more: 1.1 s a start at 900,000 bills. From the next start on they skip.
INSERT INTO app_migrations (name) SELECT 'legacy_fixes_once'
 WHERE NOT EXISTS (SELECT 1 FROM app_migrations WHERE name = 'legacy_fixes_once');

-- ===== Supabase's API roles get nothing in public (security checklist, 1 Nov 2026) =====
-- On Supabase, anon and authenticated (the roles its REST and GraphQL APIs run visitors as) are granted
-- every table, sequence and function in public, and so is each one made later (default privileges): only
-- row level security stands between them and the data. Munim uses neither API (the server signs in as
-- its own database user and owns everything here; photos and logos go through Supabase Storage with the
-- service-role key, in the storage schema), so what they hold on objects this user owns is revoked, and
-- its default privileges stop granting them new tables, sequences and functions. Only where the roles
-- exist (a local Postgres has neither), and only while there's something to revoke, so a normal start
-- changes nothing. pg_trgm's functions belong to Supabase's own admin and keep their grants (text
-- helpers). A failure is a warning, never a failed start: Supabase's Data API switched off is the
-- outer wall (docs/DEPLOY.md, Supabase).
DO '
DECLARE
  roles text;
  o record;
BEGIN
  SELECT string_agg(quote_ident(rolname), '', '' ORDER BY rolname) INTO roles
    FROM pg_roles WHERE rolname IN (''anon'', ''authenticated'');
  IF roles IS NULL THEN
    RETURN;
  END IF;
  BEGIN
    FOR o IN
      SELECT CASE c.relkind WHEN ''S'' THEN ''SEQUENCE'' ELSE ''TABLE'' END AS kind, c.oid::regclass::text AS name
        FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
       WHERE n.nspname = ''public'' AND c.relkind IN (''r'', ''p'', ''v'', ''m'', ''f'', ''S'')
         AND pg_has_role(c.relowner, ''USAGE'')
         AND EXISTS (SELECT 1 FROM aclexplode(c.relacl) a JOIN pg_roles r ON r.oid = a.grantee
                      WHERE r.rolname IN (''anon'', ''authenticated''))
      UNION ALL
      SELECT ''ROUTINE'', p.oid::regprocedure::text
        FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
       WHERE n.nspname = ''public'' AND pg_has_role(p.proowner, ''USAGE'')
         AND EXISTS (SELECT 1 FROM aclexplode(p.proacl) a JOIN pg_roles r ON r.oid = a.grantee
                      WHERE r.rolname IN (''anon'', ''authenticated''))
    LOOP
      EXECUTE format(''REVOKE ALL ON %s %s FROM %s'', o.kind, o.name, roles);
    END LOOP;
    -- This user''s default privileges, in public (Supabase''s) and for every schema (none on Supabase today).
    IF EXISTS (SELECT 1 FROM pg_default_acl d, aclexplode(d.defaclacl) a, pg_roles r
                WHERE d.defaclrole = (SELECT oid FROM pg_roles WHERE rolname = current_user)
                  AND d.defaclnamespace = ''public''::regnamespace
                  AND r.oid = a.grantee AND r.rolname IN (''anon'', ''authenticated'')) THEN
      EXECUTE format(''ALTER DEFAULT PRIVILEGES IN SCHEMA public REVOKE ALL ON TABLES FROM %s'', roles);
      EXECUTE format(''ALTER DEFAULT PRIVILEGES IN SCHEMA public REVOKE ALL ON SEQUENCES FROM %s'', roles);
      EXECUTE format(''ALTER DEFAULT PRIVILEGES IN SCHEMA public REVOKE ALL ON ROUTINES FROM %s'', roles);
    END IF;
    IF EXISTS (SELECT 1 FROM pg_default_acl d, aclexplode(d.defaclacl) a, pg_roles r
                WHERE d.defaclrole = (SELECT oid FROM pg_roles WHERE rolname = current_user)
                  AND d.defaclnamespace = 0
                  AND r.oid = a.grantee AND r.rolname IN (''anon'', ''authenticated'')) THEN
      EXECUTE format(''ALTER DEFAULT PRIVILEGES REVOKE ALL ON TABLES FROM %s'', roles);
      EXECUTE format(''ALTER DEFAULT PRIVILEGES REVOKE ALL ON SEQUENCES FROM %s'', roles);
      EXECUTE format(''ALTER DEFAULT PRIVILEGES REVOKE ALL ON ROUTINES FROM %s'', roles);
    END IF;
  EXCEPTION WHEN OTHERS THEN
    RAISE WARNING ''Revoking the Supabase API roles in public: %'', SQLERRM;
  END;
END';

-- The Contact us form's email codes (EmailChecks, 22 Nov 2026) are looked up by address, newest first.
DO '
BEGIN
  IF to_regclass(''ix_email_checks_email'') IS NULL THEN CREATE INDEX ix_email_checks_email ON email_checks (email, created_at); END IF;
END';

-- A supplier's companies (SupplierService.companiesOf, 22 Nov 2026) read the products linked to each supplier.
DO '
BEGIN
  IF to_regclass(''ix_product_suppliers_supplier'') IS NULL THEN CREATE INDEX ix_product_suppliers_supplier ON product_suppliers (supplier_id); END IF;
END';
