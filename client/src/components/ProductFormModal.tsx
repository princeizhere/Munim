import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { X } from 'lucide-react';
import { productApi, type ProductRequest } from '../services/productApi';
import { inventoryApi, type ProductStock } from '../services/inventoryApi';
import { warehouseApi } from '../services/warehouseApi';
import type { ColumnDef, ExtraValues } from '../services/columnsApi';
import type { Category, Product } from '../types';
import QtyInput from './QtyInput';
import Switch from './Switch';
import { SupplierMultiSelect } from './SupplierMultiPickerModal';
import { CategoryField, LowStockField, UnitField } from './ProductFormFields';
import { OwnColumnFields } from './ListColumns';
import { errorMessage, savePrintLook } from './OrderShared';
import { useToast } from '../context/ToastContext';
import { useAuth } from '../context/AuthContext';
import { PERMISSIONS } from '../lib/permissions';
import { BOX_UNITS, cleanUnit, formatQty, roundQty } from '../lib/quantity';
import { formValues, valuesChanged } from '../lib/columns';

/*
 * The one Add / Edit Product form (owner, 19 Nov 2026), shared by Products and Inventory so a product
 * reads the same wherever it's opened: name, company, MRP and prices, unit and box, stock, low-stock
 * level, category, suppliers and the firm's own columns.
 *
 * Stock: those who may adjust stock (INVENTORY_MANAGE) type a new product's opening stock, and change
 * an existing one's here; the change is saved as an adjustment in the default godown, as Quick Adjust
 * saves one, so it's in the stock history. Others see it only, and a new product of theirs starts at 0.
 */

const label = 'text-xs font-semibold text-outline uppercase tracking-wider';
const box = 'w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20';

/** A field's label row, the height of the rows with "+ New", so the boxes of a row line up. */
function Label({ children }: { children: ReactNode }) {
  return <div className="flex items-center h-6"><label className={label}>{children}</label></div>;
}

const paise = (n: number) => Math.round(n * 100) / 100;

/** The form's big unit as sent (null clears it): one typed without the other is sent so the server says what's missing. */
const bigUnit = (f: ProductRequest): { packUnit: string | null; packSize: number | null; packPrice: number | null } => ({
  packUnit: (f.packUnit ?? '').trim().toUpperCase() || null,
  packSize: f.packSize && f.packSize > 0 ? f.packSize : null,
  packPrice: f.packSize && f.packSize > 0 && f.packPrice && f.packPrice > 0 ? f.packPrice : null,
});

const fromProduct = (p: Product | null): ProductRequest => (p ? {
  name: p.name,
  company: p.company ?? '',
  sellingPrice: p.sellingPrice,
  costPrice: p.costPrice ?? 0,
  mrp: p.mrp ?? 0,
  packUnit: p.packUnit ?? '',
  packSize: p.packSize ?? null,
  packPrice: p.packPrice ?? null,
  stockQuantity: p.stockQuantity,
  unit: p.unit,
  categoryId: p.categoryId ?? undefined,
  lowStockThreshold: p.lowStockThreshold,
  supplierIds: (p.suppliers ?? []).map((s) => s.id),
} : {
  name: '', company: '', sellingPrice: 0, costPrice: 0, mrp: 0, packUnit: '', packSize: null, packPrice: null,
  stockQuantity: 0, unit: 'PC', categoryId: undefined, lowStockThreshold: 10, supplierIds: [],
});

export default function ProductFormModal({ product, categories, onCategoryCreated, ownColumns, onClose, onSaved }: {
  /** The product to edit; null adds one. */
  product: Product | null;
  categories: Category[];
  /** A category just made in the form: add it to the page's list. */
  onCategoryCreated: (category: Category) => void;
  /** The firm's own product columns. */
  ownColumns: ColumnDef[];
  onClose: () => void;
  /**
   * After a save: the saved product, and its stock when the form changed it (else null). Called
   * before the form closes; also when the product saved but its stock change didn't (the form
   * then stays open to try again).
   */
  onSaved: (saved: Product, stock: ProductStock | null, isNew: boolean) => void;
}) {
  const { showToast } = useToast();
  const canAdjust = useAuth().hasPermission(PERMISSIONS.INVENTORY_MANAGE);
  const [form, setForm] = useState<ProductRequest>(() => fromProduct(product));
  const [extra, setExtra] = useState<ExtraValues>(() => formValues(ownColumns, product?.extra));
  // The stock the change is worked out from: the product's, or as it is now after a refused change.
  const [baseStock, setBaseStock] = useState(product?.stockQuantity ?? 0);
  const [godown, setGodown] = useState<string | null>(null);
  const [multiGodown, setMultiGodown] = useState(false);
  const [saving, setSaving] = useState(false);

  // Escape closes; the page behind doesn't scroll.
  const closeRef = useRef(onClose);
  useLayoutEffect(() => { closeRef.current = onClose; });
  useEffect(() => {
    const prev = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') closeRef.current(); };
    window.addEventListener('keydown', onKey);
    return () => { document.body.style.overflow = prev; window.removeEventListener('keydown', onKey); };
  }, []);

  // With several godowns, say which one a changed count goes to.
  useEffect(() => {
    if (!canAdjust || !product) return;
    let live = true;
    warehouseApi.getAll()
      .then((res) => {
        if (!live) return;
        const active = res.data.filter((w) => w.active !== false);
        setMultiGodown(active.length > 1);
        setGodown(res.data.find((w) => w.isDefault)?.name ?? null);
      })
      .catch((err) => console.error('Failed to load godowns:', err));
    return () => { live = false; };
  }, [canAdjust, product]);

  const set = (patch: Partial<ProductRequest>) => setForm((f) => ({ ...f, ...patch }));
  const stockLocked = !!product && !canAdjust;
  const stockChanged = !!product && roundQty((form.stockQuantity ?? 0) - baseStock) !== 0;
  const packUnit = (form.packUnit ?? '').trim().toUpperCase();
  // "Also sold as box" (owner, 19 Nov 2026): on for a product that has a box; off clears it, so Save removes it.
  const [boxOn, setBoxOn] = useState(() => !!(product?.packUnit || product?.packSize));
  const toggleBox = (on: boolean) => {
    setBoxOn(on);
    if (on) { if (!packUnit) set({ packUnit: 'BOX' }); } else set({ packUnit: '', packSize: null, packPrice: null });
  };
  const baseUnit = cleanUnit(form.unit) || 'PC';
  const boxName = packUnit || 'BOX';
  const packSize = form.packSize != null && form.packSize > 1 ? form.packSize : null;
  const autoBoxPrice = packSize && form.sellingPrice > 0 ? Math.round(form.sellingPrice * packSize * 100) / 100 : null;

  // "Also sold as piece" (owner, 19 Nov 2026): a product whose unit is a box (BOX, CASE, BAG…) and has no
  // big unit yet. On, Save keeps it the other way round: the piece is its unit and the box its big unit
  // (1 BOX = 24 PC), and its stock, cost and low-stock level become pieces'.
  const pieceMode = BOX_UNITS.has(baseUnit.toUpperCase()) && !(product?.packUnit || product?.packSize);
  const [pieceOn, setPieceOn] = useState(false);
  const [piece, setPiece] = useState<{ unit: string; size: number | null; price: number | null }>({ unit: 'PC', size: null, price: null });
  const opening = pieceMode && pieceOn;
  const pieceUnit = piece.unit.trim().toUpperCase() || 'PC';
  const pieceSize = piece.size != null && piece.size >= 2 ? Math.floor(piece.size) : null;
  const autoPiecePrice = pieceSize && form.sellingPrice > 0 ? paise(form.sellingPrice / pieceSize) : null;
  const shownStock = canAdjust || product ? (form.stockQuantity ?? 0) : 0;

  const save = async () => {
    // One request per save: the button stays disabled until the answer is back.
    if (saving) return;
    if (opening && !pieceSize) {
      showToast(`Type how many ${pieceUnit} are in one ${baseUnit.toUpperCase()}`, 'error');
      return;
    }
    setSaving(true);
    try {
      if (!product && opening && pieceSize) {
        const box = baseUnit.toUpperCase();
        const res = await productApi.create({
          ...form,
          unit: pieceUnit,
          packUnit: box,
          packSize: pieceSize,
          packPrice: form.sellingPrice > 0 ? form.sellingPrice : null,
          sellingPrice: piece.price && piece.price > 0 ? piece.price : form.sellingPrice > 0 ? paise(form.sellingPrice / pieceSize) : 0,
          costPrice: form.costPrice && form.costPrice > 0 ? paise(form.costPrice / pieceSize) : form.costPrice,
          lowStockThreshold: roundQty((form.lowStockThreshold ?? 0) * pieceSize),
          stockQuantity: canAdjust ? roundQty((form.stockQuantity ?? 0) * pieceSize) : 0,
          mrp: form.mrp || undefined,
          extra,
        });
        showToast(`${res.data.name} added`, 'success');
        onSaved(res.data, null, true);
        onClose();
        return;
      }
      if (!product) {
        const res = await productApi.create({
          ...form,
          // Opening stock for those who may set stock; 0 for the rest.
          stockQuantity: canAdjust ? (form.stockQuantity ?? 0) : 0,
          mrp: form.mrp || undefined,
          ...bigUnit(form),
          unit: cleanUnit(form.unit),
          extra,
        });
        showToast(`${res.data.name} added`, 'success');
        onSaved(res.data, null, true);
        onClose();
        return;
      }

      // Only what this form shows: barcode and wholesale price aren't here, so they keep their saved
      // values. An emptied company or MRP is cleared. Stock isn't sent with the product.
      const res = await productApi.update(product.id, {
        name: form.name,
        company: form.company?.trim() ? form.company : null,
        sellingPrice: form.sellingPrice,
        costPrice: form.costPrice ?? 0,
        mrp: form.mrp ? form.mrp : null,
        ...bigUnit(form),
        unit: cleanUnit(form.unit),
        categoryId: form.categoryId ?? null,
        lowStockThreshold: form.lowStockThreshold,
        supplierIds: form.supplierIds,
        ...(valuesChanged(extra, product.extra) ? { extra } : {}),
      });

      // Opened into pieces: converted on the server in one go (unit, prices, stock); the count below is
      // then in pieces, from the stock as converted.
      let saved = res.data;
      let fromStock = baseStock;
      let wanted = form.stockQuantity ?? 0;
      if (opening && pieceSize) {
        try {
          saved = (await productApi.openBox(product.id, {
            pieceUnit, piecesPerBox: pieceSize, ...(piece.price && piece.price > 0 ? { piecePrice: piece.price } : {}),
          })).data;
        } catch (err) {
          console.error('Failed to open into pieces:', err);
          onSaved(res.data, null, false);
          showToast(errorMessage(err, `The product is saved, but it wasn't changed to ${pieceUnit}`), 'error');
          return;
        }
        fromStock = saved.stockQuantity ?? 0;
        wanted = roundQty(wanted * pieceSize);
        // From now on it's a product of pieces with a box, as if made that way.
        setPieceOn(false);
        setBoxOn(true);
        setBaseStock(fromStock);
        setForm(fromProduct(saved));
      }

      // A new count, saved after the product as an adjustment. The server refuses it if the stock
      // moved since it was read (a sale meanwhile).
      const delta = roundQty(wanted - fromStock);
      let stock: ProductStock | null = null;
      if (canAdjust && delta !== 0) {
        try {
          stock = (await inventoryApi.adjustStock({
            productId: product.id,
            quantityChange: delta,
            reason: 'Edit Product',
            expectedQuantity: fromStock,
          })).data;
        } catch (err) {
          console.error('Failed to change stock:', err);
          onSaved(saved, null, false);
          showToast(errorMessage(err, "The product is saved, but its stock wasn't changed"), 'error');
          // Start again from the stock as it is now: Save again sets exactly what was typed.
          const now = await inventoryApi.getProductStock(product.id).catch(() => null);
          if (now) setBaseStock(now.data.stockQuantity ?? 0);
          return;
        }
      }
      showToast(`${saved.name} updated`, 'success');
      onSaved(stock ? { ...saved, stockQuantity: stock.stockQuantity } : saved, stock, false);
      onClose();
    } catch (err) {
      console.error('Failed to save product:', err);
      showToast(errorMessage(err, "Couldn't save the product"), 'error');
    } finally {
      setSaving(false);
    }
  };

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label={product ? 'Edit Product' : 'Add New Product'}
      onMouseDown={onClose}
      className="overflow-y-auto"
      style={{
        position: 'fixed', inset: 0, zIndex: 50,
        display: 'flex', alignItems: 'center', justifyContent: 'center',
        padding: 16, background: 'rgba(41, 38, 27, 0.35)',
        backdropFilter: 'blur(8px)', WebkitBackdropFilter: 'blur(8px)',
        animation: 'fadeIn 0.18s ease-out',
      }}
    >
      <div
        onMouseDown={(e) => e.stopPropagation()}
        className="bg-white rounded-2xl p-5 sm:p-6 w-full max-w-lg my-auto max-h-[calc(100vh-2rem)] overflow-y-auto"
        style={{ boxShadow: '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)' }}
      >
        <div className="flex items-center justify-between mb-5">
          <h3 className="text-lg font-bold text-on-surface">{product ? 'Edit Product' : 'Add New Product'}</h3>
          <button type="button" onClick={onClose} aria-label="Close" className="text-outline hover:text-on-surface">
            <X size={20} />
          </button>
        </div>

        <div className="space-y-4">
          <div className="grid grid-cols-2 gap-4">
            <div className="min-w-0">
              <Label>Product Name</Label>
              <input type="text" value={form.name} onChange={(e) => set({ name: e.target.value })} className={box} />
            </div>
            <div className="min-w-0">
              <Label>Company</Label>
              <input type="text" value={form.company ?? ''} onChange={(e) => set({ company: e.target.value })}
                placeholder="e.g. Amul, Britannia" className={box} />
            </div>
          </div>

          <div className="grid grid-cols-2 sm:grid-cols-3 gap-4">
            <div>
              <Label>MRP</Label>
              <input type="number" value={form.mrp || ''} placeholder="Not set" data-testid="product-mrp"
                onChange={(e) => set({ mrp: Number(e.target.value) })} className={box} />
            </div>
            <div>
              <Label>Selling Price</Label>
              <input type="number" value={form.sellingPrice || ''} placeholder="Not set"
                onChange={(e) => set({ sellingPrice: Number(e.target.value) })} className={box} />
            </div>
            <div>
              <Label>Cost Price</Label>
              <input type="number" value={form.costPrice || ''} placeholder="Not set"
                onChange={(e) => set({ costPrice: Number(e.target.value) })} className={box} />
            </div>
          </div>

          <div className="grid grid-cols-2 gap-4">
            <div>
              <Label>{product ? 'Stock Quantity' : 'Opening Stock'}</Label>
              <QtyInput
                value={canAdjust || product ? (form.stockQuantity ?? 0) : 0}
                readOnly={stockLocked || (!product && !canAdjust)}
                onChange={(n) => set({ stockQuantity: n })}
                className={stockLocked || (!product && !canAdjust)
                  ? 'w-full mt-1 px-4 py-2.5 bg-surface-container rounded-xl text-sm text-outline outline-none cursor-not-allowed'
                  : box}
              />
              {stockChanged && canAdjust && multiGodown && (
                <p className="text-[11px] text-outline mt-1">The change goes to {godown ?? 'the default godown'}.</p>
              )}
            </div>
            <LowStockField value={form.lowStockThreshold ?? 0} onChange={(n) => set({ lowStockThreshold: n })} />
          </div>

          {/* Category beside Unit (owner, 19 Nov 2026). Typing a new category, it takes the whole row. */}
          <div className="grid grid-cols-2 gap-4">
            <CategoryField
              categories={categories}
              value={form.categoryId}
              onChange={(id) => set({ categoryId: id })}
              onCreated={onCategoryCreated}
            />
            <UnitField value={form.unit ?? 'PC'} onChange={(unit) => set({ unit })} />
          </div>

          {/* Suppliers beside "Also sold as box", last (owner, 19 Nov 2026): a product with a box is billed by
              the box too, its own tile on Billing at the box price (16 Nov 2026). Most have none, so it's off. */}
          <div className="grid grid-cols-2 gap-4">
            <div className="min-w-0">
              <Label>Suppliers</Label>
              <SupplierMultiSelect
                ids={form.supplierIds ?? []}
                known={product?.suppliers}
                onChange={(ids) => set({ supplierIds: ids })}
              />
            </div>
            {/* The same label row and box height as Suppliers beside it. */}
            <div className="min-w-0">
              <Label>{pieceMode ? 'Piece' : 'Box'}</Label>
              {pieceMode ? (
                <div data-testid="product-open-box"
                  className="w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl flex items-center justify-between gap-3">
                  <span className="min-w-0 truncate text-sm text-on-surface">Also sold as piece</span>
                  <Switch on={pieceOn} onChange={setPieceOn} label="Also sold as piece" />
                </div>
              ) : (
                <div className="w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl flex items-center justify-between gap-3">
                  <span className="min-w-0 truncate text-sm text-on-surface">Also sold as box</span>
                  <Switch on={boxOn} onChange={toggleBox} label="Also sold as box" />
                </div>
              )}
            </div>
          </div>
          {opening && (
            <div className="rounded-xl bg-surface-container-low/70 px-4 py-3">
              <div className="grid grid-cols-3 gap-3">
                <div className="min-w-0">
                  <Label>Piece unit</Label>
                  <input type="text" value={piece.unit} maxLength={20} placeholder="PC" aria-label="Piece unit"
                    onChange={(e) => setPiece((pc) => ({ ...pc, unit: e.target.value.toUpperCase() }))} data-testid="product-piece-unit"
                    className="w-full mt-1 px-3 py-2.5 bg-white rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20" />
                </div>
                <div className="min-w-0">
                  <Label><span className="truncate">{pieceUnit} in 1 {baseUnit.toUpperCase()}</span></Label>
                  <input type="number" min={2} step={1} value={piece.size ?? ''} placeholder="24" aria-label={`${pieceUnit} in one ${baseUnit}`}
                    onChange={(e) => setPiece((pc) => ({ ...pc, size: e.target.value ? Number(e.target.value) : null }))} data-testid="product-piece-size"
                    className="w-full mt-1 px-3 py-2.5 bg-white rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20" />
                </div>
                <div className="min-w-0">
                  <Label><span className="truncate">{pieceUnit} price</span></Label>
                  <input type="number" min={0} step="0.01" value={piece.price ?? ''} aria-label={`${pieceUnit} price`} data-testid="product-piece-price"
                    placeholder={autoPiecePrice != null ? String(autoPiecePrice) : 'Optional'}
                    onChange={(e) => setPiece((pc) => ({ ...pc, price: e.target.value ? Number(e.target.value) : null }))}
                    className="w-full mt-1 px-3 py-2.5 bg-white rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20" />
                </div>
              </div>
              <p className="text-[12px] text-outline mt-2">
                {pieceSize ? (
                  <>
                    Saved as: 1 {baseUnit.toUpperCase()} = {pieceSize} {pieceUnit}. Stock becomes {pieceSize} × today&apos;s
                    {' '}({formatQty(shownStock)} {baseUnit.toUpperCase()} → {formatQty(roundQty(shownStock * pieceSize))} {pieceUnit}).
                    {' '}Bills, orders and purchases already saved in {baseUnit.toUpperCase()} stay in {baseUnit.toUpperCase()}.
                    {' '}MRP isn&apos;t changed: check it&apos;s the MRP of one {pieceUnit}.
                  </>
                ) : <>Type how many {pieceUnit} are in one {baseUnit.toUpperCase()}.</>}
              </p>
            </div>
          )}
          {boxOn && !pieceMode && (
            <div className="rounded-xl bg-surface-container-low/70 px-4 py-3">
              <div className="grid grid-cols-3 gap-3">
                <div className="min-w-0">
                  <Label>Box name</Label>
                  <input type="text" value={form.packUnit ?? ''} maxLength={20} placeholder="BOX" aria-label="Box name"
                    onChange={(e) => set({ packUnit: e.target.value.toUpperCase() })} data-testid="product-pack-unit"
                    className="w-full mt-1 px-3 py-2.5 bg-white rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20" />
                </div>
                <div className="min-w-0">
                  <Label><span className="truncate">{baseUnit} in 1 {boxName}</span></Label>
                  <input type="number" min={2} step={1} value={form.packSize ?? ''} placeholder="24" aria-label={`${baseUnit} in one ${boxName}`}
                    onChange={(e) => set({ packSize: e.target.value ? Number(e.target.value) : null })} data-testid="product-pack-size"
                    className="w-full mt-1 px-3 py-2.5 bg-white rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20" />
                </div>
                <div className="min-w-0">
                  <Label><span className="truncate">{boxName} price</span></Label>
                  <input type="number" min={0} step="0.01" value={form.packPrice ?? ''} aria-label={`${boxName} price`} data-testid="product-pack-price"
                    placeholder={autoBoxPrice != null ? String(autoBoxPrice) : 'Optional'}
                    onChange={(e) => set({ packPrice: e.target.value ? Number(e.target.value) : null })}
                    className="w-full mt-1 px-3 py-2.5 bg-white rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20" />
                </div>
              </div>
              <p className="text-[12px] text-outline mt-2">
                {packSize
                  ? <>1 {boxName} = {packSize} {baseUnit}.{!(form.packPrice && form.packPrice > 0) && autoBoxPrice != null
                    ? <> Empty: {packSize} × selling price = Rs. {autoBoxPrice.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}.</> : null}</>
                  : <>Type how many {baseUnit} are in one {boxName}.</>}
              </p>
            </div>
          )}

          <OwnColumnFields
            cols={ownColumns}
            values={extra}
            onChange={setExtra}
            labelClassName="block text-xs font-semibold text-outline uppercase tracking-wider mb-1"
          />

          <div className="flex gap-3 pt-2">
            <button type="button" onClick={onClose}
              style={{ ...savePrintLook, flex: 1, justifyContent: 'center', padding: '12px 16px', borderColor: '#c9c4b1', color: '#56523f' }}>
              Cancel
            </button>
            <button type="button" onClick={save} disabled={saving}
              style={{
                ...savePrintLook, flex: 1, justifyContent: 'center', padding: '12px 16px',
                opacity: saving ? 0.55 : 1, cursor: saving ? 'not-allowed' : 'pointer',
              }}>
              {saving ? 'Saving…' : product ? 'Update Product' : 'Add Product'}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
