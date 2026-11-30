import { useState, useEffect, useCallback, useRef } from 'react';
import { useLocation, useNavigate, useOutletContext } from 'react-router-dom';
import type { LayoutOutletContext } from '../components/Layout';
import {
  Search,
  Minus,
  Plus,
  Mic,
  X,
  Receipt,
  RefreshCw,
  Pencil,
  Trash2,
  Loader2,
  ChevronUp,
  ChevronRight,
  Package,
} from 'lucide-react';
import { productApi } from '../services/productApi';
import { billApi } from '../services/billApi';
import { warehouseApi } from '../services/warehouseApi';
import { customerApi } from '../services/customerApi';
import { useToast } from '../context/ToastContext';
import { errorMessage, primaryBtn } from '../components/OrderShared';
import { headCell } from '../lib/adminList';
import PrintBillDialog from '../components/PrintBillDialog';
import { useAuth } from '../context/AuthContext';
import { usePageFirmId, usePageUserId } from '../hooks/usePageFirmId';
import { PERMISSIONS } from '../lib/permissions';
import { clearSaveRequestId, saveRequestId } from '../lib/saveRequestId';
import { billDraftKey } from '../lib/firmDrafts';
import { billPath, mrpTag } from '../lib/bills';
import { formatQty, keptInBox, lineAmount, qtyProblem, roundQty, stepQty } from '../lib/quantity';
import QtyInput from '../components/QtyInput';
import type { Product, Customer, Bill } from '../types';
import CustomerPickerModal from '../components/CustomerPickerModal';
import { useConfirm } from '../components/ConfirmDialog';
import { ChevronDown } from 'lucide-react';
import { useVoice } from '../hooks/useVoice';
import { clearSheetSize, useSheetDrag } from '../hooks/useSheetDrag';
import VoicePanel from '../components/VoicePanel';

interface CartItem {
  id: number;                 // unique cart-line key; equals productId for catalog items, a negative synthetic id for custom lines
  productId: number | null;   // catalog product id, or null for a custom / free-text line (spoken item not in the catalog)
  name: string;
  price: number;
  unit: string;
  quantity: number;
  /**
   * Packed at the shop (catalogue lines only): its stock comes out of the firm's Shop and it counts
   * as loaded the moment the bill is saved. Unticked lines go out from a godown the server picks.
   */
  fromShop?: boolean;
  /**
   * The product's MRP, shown under its name (the bill is at `price`): null when it has none,
   * undefined until it's known (a saved bill or an order opened here: read below).
   */
  mrp?: number | null;
  /**
   * A line billed by the box (16 Nov 2026): the pieces in one box ("1 BOX = 24 PC"). Its quantity and
   * price are boxes and a box's price; the stock goes down in pieces (quantity × packSize). Undefined
   * for a line by the piece.
   */
  packSize?: number;
}

/** A box line's cart key: its product's id moved past any product id, so it never meets the piece line. */
const BOX_LINE = 1_000_000_000_000;
const boxLineId = (productId: number) => BOX_LINE + productId;
/** A product sold by the box too: "1 BOX = 24 PC" set on Products. */
const hasBox = (p: Product) => !!p.packUnit && (p.packSize ?? 0) >= 2;
/** One box's price: its own, else the pieces × the selling price (0 when neither is known). */
const boxPrice = (p: Product) => (p.packPrice != null && p.packPrice > 0
  ? p.packPrice
  : Math.round((p.sellingPrice || 0) * (p.packSize ?? 0) * 100) / 100);


// PARTIAL: paid in full, part in cash and part by UPI: the amount typed in one box, the other takes
// the rest (12 Nov 2026; before, it was part cash with the rest due, which Cash with less received does).
type PaymentMethod = 'CASH' | 'UPI' | 'PARTIAL' | 'LATER';
/** Partial: the box the amount was typed in (the other takes the rest). */
type SplitBy = 'CASH' | 'UPI';

/** A saved bill being edited (Bill Ledger: a bill's row or panel → Edit). */
interface EditingBill {
  id: number;
  billNumber: string;
  /** Already recorded payments — kept as-is; due = new total − this. */
  paidAmount: number;
  /**
   * Whose bill it was (null: walk-in; absent in a draft saved before 1 Nov 2026). Given to someone
   * else, what that customer paid on it stays theirs (their lump sum), so the bill keeps nothing paid.
   */
  customerId?: number | null;
  customerName?: string | null;
  /** The bill's discount and items' total as saved (absent in a draft saved before 4 Nov 2026): an edit keeps the discount. */
  discount?: number;
  subtotal?: number;
}

interface PersistedBill {
  cart: CartItem[];
  selectedCustomer: Customer | null;
  paymentMethod: PaymentMethod;
  /** "Amount received" box; '' = full amount. Partial: the amount typed in its Cash or UPI box. */
  receivedInput: string;
  /** Partial: the box receivedInput was typed in (absent in older drafts: Cash). */
  splitBy?: SplitBy;
  editingBill: EditingBill | null;
  /** The bill's extra charges (labour, freight…) as typed, up to 5; absent: none. */
  charges?: ChargeDraft[];
}

/** One extra charge's two boxes: a note and an amount in rupees ('' while not typed); id keys its row. */
interface ChargeDraft { id: number; note: string; amount: string }

/** At most this many extra charges on a bill (the server's limit too). */
const MAX_CHARGES = 5;
let chargeSeq = 0;
const chargeDraft = (note = '', amount = ''): ChargeDraft => ({ id: ++chargeSeq, note, amount });

const EMPTY_BILL: PersistedBill = {
  cart: [], selectedCustomer: null, paymentMethod: 'CASH', receivedInput: '', editingBill: null,
};

const round2 = (n: number) => Math.round(n * 100) / 100;

/** The product search: the first this many matches, by name, once typing pauses this long. */
const SEARCH_LIMIT = 50;
const SEARCH_PAUSE_MS = 300;

/** Why someone without the price permission can't bill an item that isn't in the catalogue (as the server says). */
const NOT_IN_CATALOGUE = "Only the Owner or a Manager can bill an item that isn't in the catalogue. Add it to the catalogue first.";

/** Voice prices someone without the price permission said: those lines keep the catalogue's price. Counted, never listed. */
const keptPricesNote = (count: number) =>
  `Prices kept on ${count} item${count === 1 ? '' : 's'}: only the Owner or a Manager can change them.`;

/** The unsaved bill of one firm (each firm keeps its own; see lib/firmDrafts). */
function loadPersistedBill(storageKey: string): PersistedBill {
  if (typeof window === 'undefined') {
    return EMPTY_BILL;
  }
  try {
    const raw = localStorage.getItem(storageKey);
    if (!raw) return EMPTY_BILL;
    const parsed = JSON.parse(raw) as Partial<PersistedBill>;
    const rawCart = Array.isArray(parsed.cart) ? parsed.cart : [];
    return {
      // Backfill productId for carts persisted before custom line items existed:
      // old lines were always catalog products, so id (positive) IS the productId.
      cart: rawCart.map(c => {
        const productId = c.productId !== undefined ? c.productId : (c.id >= 0 ? c.id : null);
        // A draft saved before the tick (or a custom line) comes back unticked.
        return { ...c, productId, fromShop: productId != null && c.fromShop === true };
      }),
      selectedCustomer: parsed.selectedCustomer ?? null,
      paymentMethod: (parsed.paymentMethod as PaymentMethod) ?? 'CASH',
      receivedInput: typeof parsed.receivedInput === 'string' ? parsed.receivedInput : '',
      splitBy: parsed.splitBy === 'UPI' ? 'UPI' : 'CASH',
      editingBill: parsed.editingBill ?? null,
      charges: Array.isArray(parsed.charges)
        ? parsed.charges.filter((c) => c && typeof c.note === 'string' && typeof c.amount === 'string')
            .slice(0, MAX_CHARGES).map((c) => chargeDraft(c.note, c.amount))
        : [],
    };
  } catch {
    return EMPTY_BILL;
  }
}

/**
 * The Active Bill's width on a computer (side by side with the products): 380 px, and with the sidebar
 * folded, whatever its divider is dragged to (owner, 26 Nov 2026), kept on this browser.
 */
const BILL_WIDTH = 380;
const BILL_MIN_WIDTH = 320;
/** The products keep at least this much room when the bill is dragged wider. */
const PRODUCTS_MIN_WIDTH = 420;
const BILL_WIDTH_KEY = 'munim.billing.billWidth';

function savedBillWidth(): number {
  try {
    const n = Number(localStorage.getItem(BILL_WIDTH_KEY));
    return Number.isFinite(n) && n >= BILL_MIN_WIDTH ? Math.round(n) : BILL_WIDTH;
  } catch {
    return BILL_WIDTH;
  }
}

/**
 * Product cards per row. Beside a bill that can be dragged (sidebar folded), by the products' own width
 * (a container query), so the cards re-flow as the divider moves; otherwise by the screen's, as before.
 */
const productGridClass = (byOwnWidth: boolean) => (byOwnWidth
  ? 'grid grid-cols-2 @xl:grid-cols-3 @3xl:grid-cols-4 @6xl:grid-cols-5 gap-3 sm:gap-4'
  : 'grid grid-cols-2 sm:grid-cols-3 lg:grid-cols-3 xl:grid-cols-4 gap-3 sm:gap-4');

export default function BillingPage() {
  // This page's firm, fixed for its life (it remounts on every firm switch).
  const shopId = usePageFirmId();
  // The bill being made is this person's own, in this firm (lib/firmDrafts).
  const billKey = billDraftKey(usePageUserId(), shopId);
  // The saved draft is read once, when the page opens (it only seeds the state below).
  const [persisted] = useState(() => loadPersistedBill(billKey));
  const { showToast } = useToast();
  const [confirm, confirmDialog] = useConfirm();
  const navigate = useNavigate();
  // A firm with no godown added keeps its stock in the Shop (owner, 4 Nov 2026): every line comes from
  // the Shop and is loaded at billing, so there's no "packed at shop" tick to give.
  const [shopOnly, setShopOnly] = useState(false);
  useEffect(() => {
    const ctrl = new AbortController();
    warehouseApi.getAll(ctrl.signal)
      .then((res) => setShopOnly(!res.data.some((w) => w.active && !w.isShop)))
      .catch(() => { /* Not known: the tick shows, as before. */ });
    return () => ctrl.abort();
  }, []);
  const location = useLocation();
  /** Set by Bill Ledger: a bill's row or panel → Edit. */
  const incomingEditBillId = (location.state as { editBillId?: number } | null)?.editBillId;
  const { hasPermission, firm } = useAuth();
  // Bill without stock (Settings, owner 15 Nov 2026): an item with 0 or less can still be billed.
  const noStockCheck = firm?.billWithoutStock === true;
  const canViewBills = hasPermission(PERMISSIONS.BILLS_VIEW);
  // Owner and Manager only: anyone else bills catalogue products at their selling price
  // (a spoken price is set aside), and can't bill an item that isn't in the catalogue, as the
  // server enforces.
  const canChangePrice = hasPermission(PERMISSIONS.BILLING_PRICE_CHANGE);

  const [products, setProducts] = useState<Product[]>([]);
  /** The first products (page 0 by name): the grid when the search box is empty. */
  const firstProductsRef = useRef<Product[]>([]);
  const [productsLoading, setProductsLoading] = useState(true);
  const [cart, setCart] = useState<CartItem[]>(persisted.cart);
  const [paymentMethod, setPaymentMethod] = useState<PaymentMethod>(persisted.paymentMethod);
  const [searchQuery, setSearchQuery] = useState('');
  /** The search box's text now (a save that ends later must not put the first products over a search). */
  const searchQueryRef = useRef('');
  const [selectedCustomer, setSelectedCustomer] = useState<Customer | null>(persisted.selectedCustomer);
  const [customerPickerOpen, setCustomerPickerOpen] = useState(false);
  const [saving, setSaving] = useState(false);
  /**
   * Set the moment Save is pressed, cleared when the request settles. While it's set the
   * draft is frozen: the controls that change it are disabled, and voice results wait.
   */
  const savingRef = useRef(false);
  /** Resolved when the save in progress settles (voice results held during it then apply). */
  const saveSettledRef = useRef<(() => void)[]>([]);
  const [voiceOpen, setVoiceOpen] = useState(false);
  // No "Dispatch from" since 30 Oct 2026: lines ticked "packed at shop" come out of the Shop, and the
  // server picks each other line's godown (Loading & Delivery can load it from another).
  const [receivedInput, setReceivedInput] = useState(persisted.receivedInput);
  const [splitBy, setSplitBy] = useState<SplitBy>(persisted.splitBy ?? 'CASH');
  const [charges, setCharges] = useState<ChargeDraft[]>(persisted.charges ?? []);
  /** The charge row just added: its note box takes the focus once it's on screen. */
  const focusChargeId = useRef<number | null>(null);
  /** The charge whose amount box takes the focus next (after Enter in its note). */
  const focusAmountId = useRef<number | null>(null);
  /** Charges whose note is open for typing; the rest show it as a label with a pencil, like "Received". */
  const [editingCharges, setEditingCharges] = useState<Set<number>>(() => new Set());
  const [editingBill, setEditingBill] = useState<EditingBill | null>(persisted.editingBill);
  /** A custom line's price box while it's being typed in ("12." stays "12."), by line id. */
  const [priceDrafts, setPriceDrafts] = useState<Record<number, string>>({});
  // The catalogue line whose price the Owner or a Manager is changing (double-click), and its price before.
  const [editingPrice, setEditingPrice] = useState<{ id: number; was: number } | null>(null);
  /** Just-saved bill → "Print this bill?" popup. */
  const [savedBill, setSavedBill] = useState<Bill | null>(null);
  /** Phones only: the bill panel open as a bottom sheet over the products (see the layout note below). */
  const [billSheetOpen, setBillSheetOpen] = useState(false);
  const billSheetRef = useRef<HTMLDivElement>(null);
  // The divider between the products and the Active Bill (owner, 26 Nov 2026): with the sidebar folded, it's
  // dragged left or right to make the bill wider or narrower; with the sidebar open, the bill is 380 px.
  const sidebarCollapsed = useOutletContext<LayoutOutletContext | undefined>()?.sidebarCollapsed ?? false;
  const [billWidth, setBillWidth] = useState(savedBillWidth);
  const [resizingBill, setResizingBill] = useState(false);
  const billRowRef = useRef<HTMLDivElement>(null);
  const shownBillWidth = sidebarCollapsed ? billWidth : BILL_WIDTH;
  /** A width the bill may take: at least 320 px, and the products keep 420 px. */
  const clampBillWidth = (w: number) => {
    const row = billRowRef.current?.getBoundingClientRect().width ?? Infinity;
    return Math.round(Math.max(BILL_MIN_WIDTH, Math.min(w, row - PRODUCTS_MIN_WIDTH)));
  };
  const startBillResize = (e: React.PointerEvent<HTMLDivElement>) => {
    if (!sidebarCollapsed || e.button !== 0) return;
    e.preventDefault();
    const handle = e.currentTarget;
    handle.setPointerCapture(e.pointerId);
    setResizingBill(true);
    const move = (ev: PointerEvent) => {
      const right = billRowRef.current?.getBoundingClientRect().right;
      if (right != null) setBillWidth(clampBillWidth(right - ev.clientX));
    };
    const end = () => {
      handle.removeEventListener('pointermove', move);
      handle.removeEventListener('pointerup', end);
      handle.removeEventListener('pointercancel', end);
      setResizingBill(false);
    };
    handle.addEventListener('pointermove', move);
    handle.addEventListener('pointerup', end);
    handle.addEventListener('pointercancel', end);
  };
  /** The arrow keys move the divider too: left makes the bill wider, right narrower. */
  const keyBillResize = (e: React.KeyboardEvent<HTMLDivElement>) => {
    const step = e.shiftKey ? 64 : 16;
    if (e.key === 'ArrowLeft') setBillWidth((w) => clampBillWidth(w + step));
    else if (e.key === 'ArrowRight') setBillWidth((w) => clampBillWidth(w - step));
    else if (e.key === 'Home') setBillWidth(BILL_WIDTH);
    else return;
    e.preventDefault();
  };
  // Kept on this browser once a drag ends (not on every move).
  useEffect(() => {
    if (resizingBill) return;
    try { localStorage.setItem(BILL_WIDTH_KEY, String(billWidth)); } catch { /* storage unavailable */ }
  }, [billWidth, resizingBill]);
  /** The Payment sheet over the bill panel (payment, the charge, the totals, Save). */
  const [payOpen, setPayOpen] = useState(false);
  const paySheetRef = useRef<HTMLDivElement>(null);

  // Some of what was said didn't reach the bill. One message only: the voice panel shows it while
  // open; once it's closed, a toast says it.
  const onVoiceUnfinished = useCallback((message: string) => {
    if (!voiceOpen) showToast(message, 'info');
  }, [voiceOpen, showToast]);
  const {
    status: voiceStatus,
    audioLevelRef,
    interimTranscript,
    liveResults,
    liveUtterance,
    commandHistory,
    pending: voicePending,
    error: voiceError,
    startListening,
    stopListening,
    discardPending: discardVoice,
    reset: resetVoice,
  } = useVoice({ onUnfinished: onVoiceUnfinished });

  /** The last voice result (commandHistory id) taken up for applying. */
  const lastProcessedVoiceIdRef = useRef(0);
  /** The last voice result applied to the cart, or dropped; Save waits for the rest. */
  const [appliedVoiceId, setAppliedVoiceId] = useState(0);
  /** Voice results up to this id were for a bill that has since been cleared: never applied. */
  const voiceDroppedIdRef = useRef(0);
  /**
   * Lines the live (interim) match pre-added one unit to, per utterance (useVoice's
   * utteranceKey): product id → whether the interim step created the line. The
   * utterance's final result then turns that one unit into the spoken quantity, and
   * a line it created takes the final price; nothing is counted twice.
   */
  const interimAddedRef = useRef<Map<string, Map<number, boolean>>>(new Map());
  /** Utterances whose final result has been taken up: a late interim match of one changes nothing. */
  const finalizedUtterancesRef = useRef<Set<string>>(new Set());
  /** What the interim step pre-added for final results taken up but not applied yet (interimAddedRef's entries, moved). */
  const unappliedPreAddsRef = useRef<Set<Map<number, boolean>>>(new Set());
  /** Final voice results are applied one after another, in the order they were spoken. */
  const voiceApplyRef = useRef<Promise<void>>(Promise.resolve());

  /**
   * The draft is being cleared or replaced: nothing said for it may land in the new one.
   * Voice results not applied yet are dropped, and so is the utterance being spoken (cut off
   * at this point: what's said next starts afresh).
   */
  const dropVoice = () => {
    voiceDroppedIdRef.current = Math.max(voiceDroppedIdRef.current, discardVoice());
    interimAddedRef.current.clear();
    unappliedPreAddsRef.current.clear();
  };

  /** Resolves at once, or when the save in progress settles (the draft is frozen until then). */
  const whenNotSaving = useCallback(() => (savingRef.current
    ? new Promise<void>((resolve) => { saveSettledRef.current.push(resolve); })
    : Promise.resolve()), []);

  /**
   * Catalog products this page knows: the loaded list, search results, and any
   * fetched for voice lines. Only the first 50 products are loaded, so a spoken
   * product often isn't among them; its selling price is fetched, never taken as 0.
   */
  const knownProductsRef = useRef<Map<number, Product>>(new Map());
  const productRequestsRef = useRef<Map<number, Promise<Product | null>>>(new Map());
  const productById = useCallback((id: number): Promise<Product | null> => {
    const known = knownProductsRef.current.get(id);
    if (known) return Promise.resolve(known);
    let request = productRequestsRef.current.get(id);
    if (!request) {
      request = productApi.getById(id)
        .then(({ data }) => {
          knownProductsRef.current.set(id, data);
          return data;
        })
        .catch((err) => {
          console.error('Failed to load product for a voice line:', err);
          return null;
        })
        .finally(() => productRequestsRef.current.delete(id));
      productRequestsRef.current.set(id, request);
    }
    return request;
  }, []);

  /**
   * Monotonically decreasing counter that hands out unique negative ids for
   * custom / free-text cart lines (spoken products not in the catalog). Negative
   * so they never collide with real catalog product ids (always positive). Seeded
   * below any custom ids already restored from a persisted cart.
   */
  const customIdRef = useRef<number>(
    Math.min(0, ...persisted.cart.map(c => c.id)) - 1
  );

  // Counts product-list requests (the list or a search); only the newest one's
  // answer is shown, so a slow search can't land on top of a newer one.
  const productsSeq = useRef(0);
  const loadProducts = useCallback(async () => {
    const id = ++productsSeq.current;
    try {
      const res = await productApi.getAll(0, 50);
      if (id !== productsSeq.current) return; // a newer request has started
      firstProductsRef.current = res.data.content;
      setProducts(res.data.content);
    } catch (err) {
      console.error('Failed to load products:', err);
    }
  }, []);

  // The page shows at once; only the product grid waits for its products. Customers are never
  // all read: the picker searches them on the server as you type.
  const firstLoadRef = useRef<Promise<void> | null>(null);
  useEffect(() => {
    firstLoadRef.current = loadProducts().finally(() => setProductsLoading(false));
  }, [loadProducts]);

  const openCustomerPicker = () => setCustomerPickerOpen(true);

  // Persist the active bill so a refresh/navigation doesn't drop in-progress work.
  // Cleared explicitly on cancel and on successful save.
  useEffect(() => {
    if (cart.length === 0 && !selectedCustomer && paymentMethod === 'CASH' && !editingBill && receivedInput === '' && charges.length === 0) {
      localStorage.removeItem(billKey);
      return;
    }
    const payload: PersistedBill = {
      cart, selectedCustomer, paymentMethod, receivedInput, splitBy, editingBill, charges,
    };
    localStorage.setItem(billKey, JSON.stringify(payload));
  }, [billKey, cart, selectedCustomer, paymentMethod, receivedInput, splitBy, editingBill, charges]);

  // Bill Ledger (a bill's row or panel) → Edit: load the saved bill into the cart. Saving then
  // calls PUT /bills/{id}, which re-balances stock, totals and the customer's due.
  // Read at once, alongside the products (an old line without a unit takes its product's).
  useEffect(() => {
    if (!incomingEditBillId) return;
    navigate(location.pathname, { replace: true, state: null });
    (async () => {
      try {
        // Billing never shows a bill's history, so it's left out.
        const [{ data: bill }] = await Promise.all([
          billApi.getById(incomingEditBillId, { history: false }),
          firstLoadRef.current,
        ]);
        if (bill.status !== 'ACTIVE') {
          showToast(bill.status === 'CANCELLED' ? `Bill ${bill.billNumber} is cancelled and can't be edited` : `Bill ${bill.billNumber} can't be edited`, 'error');
          return;
        }
        if ((bill.returnedAmount ?? 0) > 0) {
          showToast(`Bill ${bill.billNumber} has returns, so it can't be edited`, 'error');
          return;
        }
        if (
          cart.length > 0 &&
          editingBill?.id !== bill.id &&
          !(await confirm({
            title: 'Replace current bill?',
            message: (
              <>
                The active bill has {cart.length} item{cart.length === 1 ? '' : 's'}. They will be replaced with
                bill <span className="font-semibold text-on-surface">{bill.billNumber}</span> for editing.
              </>
            ),
            confirmLabel: 'Replace',
            icon: RefreshCw,
          }))
        ) {
          return;
        }
        const customer = bill.customerId
          ? (await customerApi.getById(bill.customerId)).data
          : null;
        // Cart lines are keyed by productId (a box line by boxLineId); a bill can repeat a product (e.g.
        // from a photo bill), so repeats get a unique synthetic key and stay separate lines.
        const seenProducts = new Set<number>();
        dropVoice();
        setCart(
          bill.items.map(i =>
            i.productId != null
              ? {
                  id: (() => {
                    const key = i.packSize ? boxLineId(i.productId) : i.productId;
                    return seenProducts.has(key) ? customIdRef.current-- : (seenProducts.add(key), key);
                  })(),
                  productId: i.productId,
                  // By the box: the box size it was billed with, which the edit keeps.
                  ...(i.packSize ? { packSize: Number(i.packSize) } : {}),
                  name: i.productName,
                  price: Number(i.unitPrice),
                  // The unit it was billed in, which the edit keeps.
                  unit: i.unit || firstProductsRef.current.find(p => p.id === i.productId)?.unit || 'PC',
                  quantity: i.quantity,
                  // Ticked if it was packed at the shop.
                  fromShop: i.fromShop === true,
                }
              : {
                  id: customIdRef.current--,
                  productId: null,
                  name: i.productName,
                  price: Number(i.unitPrice),
                  unit: i.unit ?? '',
                  quantity: i.quantity,
                },
          ),
        );
        setSelectedCustomer(customer);
        // Updating a bill records no money unless the person enters it: a bill with
        // a due stays on credit (Later), a paid one collects Rs 0 for any increase.
        // The server treats the amount as a new payment collected now.
        const hasDue = Number(bill.dueAmount ?? 0) > 0;
        setPaymentMethod(hasDue ? 'LATER' : 'CASH');
        setReceivedInput(hasDue ? '' : '0');
        // Its extra charges, to change, add to or take off.
        setCharges((bill.charges ?? []).slice(0, MAX_CHARGES).map((c) => chargeDraft(c.note ?? '', Number(c.amount).toFixed(2))));
        setEditingBill({
          id: bill.id, billNumber: bill.billNumber, paidAmount: Number(bill.paidAmount ?? 0),
          customerId: bill.customerId, customerName: customer?.name ?? null,
          discount: Number(bill.discountAmount ?? 0), subtotal: Number(bill.subtotal ?? 0),
        });
        // A new edit: never taken for a retry of an earlier one (lib/saveRequestId).
        clearSaveRequestId(shopId, `bill-edit:${bill.id}`);
        showToast(`Editing bill ${bill.billNumber}`, 'info');
      } catch (err) {
        showToast(errorMessage(err, "Couldn't load the bill"), 'error');
      }
    })();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- run once per incoming edit request
  }, [incomingEditBillId]);

  // The search runs once typing pauses, and a search the text has moved on from is stopped.
  const searchTimerRef = useRef<number | undefined>(undefined);
  const searchAbortRef = useRef<AbortController | null>(null);
  const stopSearch = () => {
    window.clearTimeout(searchTimerRef.current);
    searchAbortRef.current?.abort();
    searchAbortRef.current = null;
  };
  useEffect(() => stopSearch, []);

  const handleSearch = (q: string) => {
    setSearchQuery(q);
    searchQueryRef.current = q;
    stopSearch();
    if (q.trim().length >= 2) {
      const id = ++productsSeq.current;
      searchTimerRef.current = window.setTimeout(async () => {
        const controller = new AbortController();
        searchAbortRef.current = controller;
        try {
          const res = await productApi.search(q, controller.signal, SEARCH_LIMIT);
          if (id !== productsSeq.current) return; // the text has changed since
          setProducts(res.data);
        } catch (err) {
          if (!controller.signal.aborted) console.error('Search failed:', err);
        }
      }, SEARCH_PAUSE_MS);
    } else if (q.trim() === '') {
      // The first products again at once, then fresh from the server.
      setProducts(firstProductsRef.current);
      void loadProducts();
    } else {
      productsSeq.current++; // one letter: drop any search still on its way
    }
  };

  // The draft is frozen while a save is in flight: what's sent is exactly what's on screen,
  // and nothing added meanwhile is lost when the saved bill is cleared.
  const addToCart = (product: Product) => {
    if ((product.stockQuantity <= 0 && !noStockCheck) || savingRef.current) return;
    setCart(prev => {
      const existing = prev.find(c => c.id === product.id);
      if (existing) {
        // A line still without a price takes the catalog's.
        return prev.map(item =>
          item.id === product.id
            ? { ...item, quantity: stepQty(item.quantity, 1), price: item.price > 0 ? item.price : product.sellingPrice }
            : item
        );
      }
      return [...prev, {
        id: product.id,
        productId: product.id,
        name: product.name,
        price: product.sellingPrice,
        unit: product.unit || 'PC',
        quantity: 1,
        mrp: product.mrp ?? null,
      }];
    });
  };

  /** One box of the product: its own line ("2 BOX" at the box price), apart from its pieces. */
  const addBoxToCart = (product: Product) => {
    const size = product.packSize ?? 0;
    if (!hasBox(product) || (product.stockQuantity < size && !noStockCheck) || savingRef.current) return;
    const id = boxLineId(product.id);
    setCart(prev => {
      if (prev.some(c => c.id === id)) {
        return prev.map(item =>
          item.id === id
            ? { ...item, quantity: stepQty(item.quantity, 1), price: item.price > 0 ? item.price : boxPrice(product) }
            : item
        );
      }
      return [...prev, {
        id,
        productId: product.id,
        name: product.name,
        price: boxPrice(product),
        unit: product.packUnit || 'BOX',
        quantity: 1,
        mrp: product.mrp ?? null,
        packSize: size,
      }];
    });
  };

  const setPrice = (id: number, price: number) => {
    if (savingRef.current) return;
    setCart(prev => prev.map(item =>
      item.id === id ? { ...item, price: Math.max(0, price) } : item
    ));
  };

  /**
   * A custom line's price box: the typed text is kept as it is ("12." stays "12.", so
   * 12.5 types naturally), and the line is priced from it as it's typed.
   */
  const typePrice = (id: number, typed: string) => {
    if (savingRef.current) return;
    const digits = typed.replace(/[^0-9.]/g, '');
    const dot = digits.indexOf('.');
    const text = dot < 0 ? digits : digits.slice(0, dot + 1) + digits.slice(dot + 1).replace(/\./g, '');
    setPriceDrafts(prev => ({ ...prev, [id]: text }));
    setPrice(id, text === '' || text === '.' ? 0 : round2(parseFloat(text) || 0));
  };

  /** Leaving the price box: it shows the line's price again. */
  const endPriceTyping = (id: number) => {
    setPriceDrafts(prev => {
      const next = { ...prev };
      delete next[id];
      return next;
    });
  };

  /** Owner or Manager: double-clicking (on a phone, double-tapping) a catalogue line's price changes it, for this bill only. */
  const startPriceEdit = (item: CartItem) => {
    if (!canChangePrice || savingRef.current) return;
    setEditingPrice({ id: item.id, was: item.price });
  };

  /**
   * Phones: two taps on the price open it, as a double-click does. A phone's browser can't be
   * trusted to make a dblclick of two taps (Safari's engine sends two clicks and no dblclick), so
   * the taps are counted here: a click right after a touch is a tap, and a second tap that starts
   * within 300 ms and 24 px of the first, on the same line, opens the price. It opens on that tap's
   * click, its last event, so nothing of the tap lands on the price box and undoes its selection.
   * A mouse keeps onDoubleClick; the price's touch-action: manipulation stops the double-tap zoom.
   */
  const priceTouchRef = useRef({ downAt: -Infinity, x: 0, y: 0, tap: null as { id: number; at: number; x: number; y: number } | null });
  const notePriceTouch = (x: number, y: number) => {
    Object.assign(priceTouchRef.current, { downAt: performance.now(), x, y });
  };
  const priceTapped = (item: CartItem) => {
    const t = priceTouchRef.current;
    const now = performance.now();
    if (now - t.downAt > 1000) return; // a mouse click: onDoubleClick has it
    const first = t.tap;
    if (first && first.id === item.id && t.downAt - first.at <= 300 && Math.hypot(t.x - first.x, t.y - first.y) <= 24) {
      t.tap = null;
      startPriceEdit(item);
    } else {
      t.tap = { id: item.id, at: now, x: t.x, y: t.y };
    }
  };

  /** Enter or clicking away keeps the typed price; Esc puts the old one back. */
  const finishPriceEdit = (id: number, keep: boolean) => {
    if (!keep && editingPrice?.id === id) setPrice(id, editingPrice.was);
    endPriceTyping(id);
    setEditingPrice(null);
  };

  /** + / −: one more or one less (2.5 → 1.5); − never takes a line to 0 (it removes a line of 1 or less). */
  const updateQty = (id: number, delta: number) => {
    if (savingRef.current) return;
    setCart(prev => prev.map(item =>
      item.id === id ? { ...item, quantity: stepQty(item.quantity, delta) || item.quantity } : item
    ));
  };

  /** A typed quantity (2.5); 0 while the box is empty, which blocks the save until it's filled. */
  const setQuantity = (id: number, qty: number) => {
    if (savingRef.current) return;
    setCart(prev => prev.map(item =>
      item.id === id ? { ...item, quantity: Math.max(0, qty) } : item
    ));
  };

  const removeFromCart = (id: number) => {
    if (savingRef.current) return;
    setCart(prev => prev.filter(item => item.id !== id));
  };

  /** The line's "packed at shop" tick (catalogue lines only). */
  const setFromShop = (id: number, fromShop: boolean) => {
    if (savingRef.current) return;
    setCart(prev => prev.map(item => (item.id === id && item.productId != null ? { ...item, fromShop } : item)));
  };

  // The draft this page opened with, kept from before a product of it was opened into pieces ("Also
  // sold as piece"): its "5 BOX" line stays 5 boxes, a box line, never 5 pieces (owner, 22 Nov 2026).
  useEffect(() => {
    const ids = [...new Set(persisted.cart
      .filter(c => c.productId != null && !c.packSize && c.unit)
      .map(c => c.productId as number))].slice(0, 100);
    if (ids.length === 0) return;
    let gone = false;
    productApi.getAll(0, ids.length, { ids })
      .then(({ data }) => {
        if (gone) return;
        const byId = new Map(data.content.map(p => [p.id, p]));
        setCart(prev => {
          const taken = new Set(prev.map(c => c.id));
          let changed = false;
          const next = prev.map(c => {
            const p = c.productId != null && !c.packSize ? byId.get(c.productId) : undefined;
            const size = p ? keptInBox(c.unit, p) : null;
            if (!p || size == null) return c;
            changed = true;
            const id = taken.has(boxLineId(p.id)) ? customIdRef.current-- : boxLineId(p.id);
            taken.add(id);
            return { ...c, id, packSize: size };
          });
          return changed ? next : prev;
        });
      })
      .catch(err => console.error("Failed to check the kept bill's units:", err));
    return () => { gone = true; };
    // eslint-disable-next-line react-hooks/exhaustive-deps -- once, for the draft the page opened with
  }, []);

  // Every product this page has listed is remembered, so voice lines can be priced from it.
  useEffect(() => {
    for (const p of products) knownProductsRef.current.set(p.id, p);
  }, [products]);

  // Lines whose MRP isn't known yet (a saved bill or an order opened here, a spoken line, a kept
  // draft): taken from the products this page has seen, the rest read at once by id.
  const mrpMissing = [...new Set(cart
    .filter(c => c.productId != null && c.mrp === undefined)
    .map(c => c.productId as number))].slice(0, 100).join(',');
  useEffect(() => {
    if (!mrpMissing) return;
    const ids = mrpMissing.split(',').map(Number);
    const fill = (mrps: Map<number, number | null>) => setCart(prev => prev.map(c =>
      c.productId != null && c.mrp === undefined && mrps.has(c.productId) ? { ...c, mrp: mrps.get(c.productId) } : c));
    const known = new Map<number, number | null>();
    for (const id of ids) {
      const p = knownProductsRef.current.get(id);
      if (p) known.set(id, p.mrp ?? null);
    }
    if (known.size > 0) fill(known);
    const unread = ids.filter(id => !known.has(id));
    if (unread.length === 0) return;
    let gone = false;
    productApi.getAll(0, unread.length, { ids: unread })
      .then(({ data }) => {
        if (gone) return;
        // One no longer in the catalogue has none.
        const read = new Map<number, number | null>(unread.map(id => [id, null]));
        for (const p of data.content) {
          knownProductsRef.current.set(p.id, p);
          read.set(p.id, p.mrp ?? null);
        }
        fill(read);
      })
      .catch(err => console.error("Failed to read the bill's MRPs:", err));
    return () => { gone = true; };
  }, [mrpMissing]);

  /**
   * Real-time interim updates: as soon as the backend's interim_result match
   * stream identifies a known product (before the user finishes speaking), add
   * a placeholder unit for it (a new line at the catalog selling price, filled in
   * once fetched when this page hasn't loaded that product, or one more on its
   * line). The utterance's final result later turns that unit into the spoken
   * quantity and price. `interimAddedRef` keeps the same product from being
   * pre-added twice while the transcript keeps re-emitting it in one utterance.
   * Nothing is pre-added while a save is in flight; it is once the save settles.
   */
  useEffect(() => {
    if (saving || !liveUtterance || liveResults.length === 0) return;
    // A late match of an utterance whose final result is in changes nothing.
    if (finalizedUtterancesRef.current.has(liveUtterance)) return;
    let added = interimAddedRef.current.get(liveUtterance);
    if (!added) {
      added = new Map();
      interimAddedRef.current.set(liveUtterance, added);
    }
    for (const r of liveResults) {
      if (!r.matched || !r.productId) continue;
      // Only an add is pre-added; a removal or a price change waits for the final result.
      if ((r.action || 'ADD').toUpperCase() !== 'ADD') continue;
      const productId = r.productId;
      if (added.has(productId)) continue;
      added.set(productId, !cart.some(c => c.id === productId));

      const known = knownProductsRef.current.get(productId);
      const unit = known?.unit || 'PC';
      const price = known?.sellingPrice ?? 0;
      const name = r.matchedName || known?.name || r.productName;

      setCart(prev => {
        const line = prev.find(c => c.id === productId);
        if (line) {
          return prev.map(item =>
            item.id === productId ? { ...item, quantity: stepQty(item.quantity, 1) } : item
          );
        }
        return [...prev, {
          id: productId,
          productId,
          name,
          price,
          unit,
          quantity: 1,
        }];
      });

      if (!known) {
        // Not loaded on this page: the placeholder gets the catalog price once it's fetched.
        productById(productId).then(product => {
          if (!product) return;
          setCart(prev => prev.map(item =>
            item.id === productId && item.price <= 0
              ? { ...item, price: product.sellingPrice, unit: product.unit || item.unit }
              : item
          ));
        });
      }
    }
  }, [liveResults, liveUtterance, cart, productById, saving]);

  // Final-result reconciliation. Arrives after Sarvam transcript + LLM/regex parse
  // on flush, once per utterance, in the order spoken. The unit the interim step
  // above pre-added for a product becomes the spoken quantity (a line it created
  // also takes the final price); a product said without having been pre-added is
  // added. Results are applied one after another; while a save is in flight they
  // wait (the draft is frozen) and then go to whatever bill is open. Results for
  // a bill cleared meanwhile are dropped (dropVoice).
  useEffect(() => {
    const fresh = commandHistory.filter(e => e.id > lastProcessedVoiceIdRef.current);
    if (fresh.length === 0) return;
    lastProcessedVoiceIdRef.current = fresh[fresh.length - 1].id;

    for (const entry of fresh) {
      // Snapshot what the interim step did for this utterance; a late interim match of it is ignored.
      finalizedUtterancesRef.current.add(entry.utterance);
      const preAdded = interimAddedRef.current.get(entry.utterance) ?? new Map<number, boolean>();
      interimAddedRef.current.delete(entry.utterance);
      unappliedPreAddsRef.current.add(preAdded);
      const responses = entry.status === 'success' ? entry.responses : [];

      const apply = () => {
        if (entry.id <= voiceDroppedIdRef.current) return; // its bill was cleared
        let keptPrices = 0;
        for (const r of responses) {
          const qty = r.quantity && r.quantity > 0 ? roundQty(r.quantity) : 1;
          const action = (r.action || 'ADD').toUpperCase();

          // "Undo" / remove the last line: needs no product.
          if (action === 'REMOVE_LAST') {
            setCart(prev => prev.slice(0, -1));
            continue;
          }

          // A spoken item that matches no product adds nothing (owner, 30 Oct 2026): the
          // activity list shows it as "not found", and the bill never gets a guessed line.
          if (!r.matched || !r.productId) continue;

          const productId = r.productId;

          if (action === 'REMOVE') {
            preAdded.delete(productId);
            setCart(prev => prev.filter(item => item.id !== productId));
            continue;
          }

          // A price change ("maggi ka rate das karo"): the line on the bill takes the new price
          // (a unit the interim step added to it is taken back below). Not on the bill, it's
          // added at that price. A line only the interim step created is treated as an add.
          if (action === 'EDIT_PRICE' && r.price != null && preAdded.get(productId) !== true) {
            const known = knownProductsRef.current.get(productId);
            const selling = known?.sellingPrice ?? 0;
            if (!canChangePrice && Number(r.price) !== selling) {
              keptPrices += 1;
            }
            const newPrice = canChangePrice ? Number(r.price) : selling;
            setCart(prev => (prev.some(item => item.id === productId)
              ? prev.map(item => (item.id === productId ? { ...item, price: newPrice } : item))
              : [...prev, {
                  id: productId,
                  productId,
                  name: r.matchedName || known?.name || r.productName,
                  price: newPrice,
                  unit: known?.unit || 'PC',
                  quantity: qty,
                }]));
            continue;
          }

          // ADD / EDIT_QTY / default — use the LLM's parsed quantity, and the spoken
          // price or else the catalog's (fetched before this ran when not loaded here).
          const known = knownProductsRef.current.get(productId);
          const unit = known?.unit || 'PC';
          const selling = known?.sellingPrice ?? 0;
          const spoken = r.price != null ? Number(r.price) : null;
          const price = spoken != null && canChangePrice ? spoken : selling;
          const name = r.matchedName || known?.name || r.productName;
          if (spoken != null && !canChangePrice && spoken !== selling) {
            keptPrices += 1;
          }
          // undefined: not pre-added; true: the interim step created the line;
          // false: it added one unit to a line that was already there.
          const created = preAdded.get(productId);
          preAdded.delete(productId);
          // Units later utterances pre-added to the line (their final results aren't applied
          // yet) stay on top of a quantity set here: their finals take them back.
          const laterUnits = [...interimAddedRef.current.values(), ...unappliedPreAddsRef.current]
            .filter(m => m !== preAdded && m.has(productId)).length;

          setCart(prev => {
            const existing = prev.find(c => c.id === productId);
            if (action === 'EDIT_QTY' && existing) {
              return prev.map(item =>
                item.id === productId ? { ...item, quantity: roundQty(qty + laterUnits) } : item
              );
            }
            if (existing) {
              // The pre-added unit (if any) becomes the spoken quantity: never counted twice.
              const quantity = roundQty(existing.quantity - (created === undefined ? 0 : 1) + qty);
              return prev.map(item =>
                item.id === productId
                  ? {
                      ...item,
                      quantity: quantity > 0 ? quantity : qty,
                      // A line the interim step created takes the final price; one that was
                      // already there keeps its own (unless it had none).
                      price: created === true || item.price <= 0 ? price : item.price,
                    }
                  : item
              );
            }
            return [...prev, {
              id: productId,
              productId,
              name,
              price,
              unit,
              quantity: qty,
            }];
          });
        }

        if (keptPrices > 0) {
          showToast(keptPricesNote(keptPrices), 'info');
        }

        // Pre-added from the interim transcript but not in the final result (it was
        // heard differently in the end): that pre-added unit is taken back.
        for (const productId of preAdded.keys()) {
          setCart(prev => prev
            .map(item => (item.id === productId ? { ...item, quantity: roundQty(item.quantity - 1) } : item))
            .filter(item => item.id !== productId || item.quantity > 0));
        }
      };

      // Catalog products said without a price that this page hasn't loaded: their
      // selling price is fetched first, so no line is ever added at Rs 0 by mistake.
      const unpriced = [...new Set(responses
        .filter(r => r.matched && r.productId && (r.price == null || !canChangePrice)
          && !knownProductsRef.current.has(r.productId))
        .map(r => r.productId as number))];
      voiceApplyRef.current = voiceApplyRef.current
        .then(() => Promise.all(unpriced.map(productById)))
        .then(whenNotSaving)
        .then(apply)
        .catch(err => console.error('Failed to apply a voice result:', err))
        .finally(() => {
          unappliedPreAddsRef.current.delete(preAdded);
          setAppliedVoiceId(id => Math.max(id, entry.id));
        });
    }
  }, [commandHistory, productById, whenNotSaving, canChangePrice, showToast]);

  // Non-GST general billing: the total is the sum of lines (the server computes the
  // same figure and is the source of truth).
  const itemsTotal = round2(cart.reduce((sum, item) => sum + lineAmount(item.quantity, item.price), 0));
  // An edited bill keeps its discount as a flat amount, at most the items' total, as the server does
  // (without the price permission, no bigger a share of the bill than it was).
  let keptDiscount = editingBill?.discount ?? 0;
  const savedSubtotal = editingBill?.subtotal ?? 0;
  if (!canChangePrice && keptDiscount > 0 && savedSubtotal > 0) {
    keptDiscount = Math.min(keptDiscount, Math.floor(itemsTotal * keptDiscount / savedSubtotal * 100 + 1e-6) / 100);
  }
  keptDiscount = Math.min(keptDiscount, itemsTotal);

  // Payment. "Amount received" ('' = everything outstanding); the rest becomes due.
  // New bill: outstanding = total. Edit: payments already recorded are kept, so
  // outstanding = new total − already paid, and only that difference is collected now.
  // Given to another customer (or walk-in), what the old one paid stays theirs, as their lump
  // sum (the server moves it): the bill then has nothing paid.
  const paymentStaysWith = editingBill?.customerId != null && (selectedCustomer?.id ?? null) !== editingBill.customerId
    && editingBill.paidAmount > 0 ? editingBill.customerName ?? 'the old customer' : null;
  const alreadyPaid = paymentStaysWith ? 0 : editingBill?.paidAmount ?? 0;

  // Rounded to the nearest rupee when the firm rounds off (Settings, on by default), as the server
  // does: never below what's already been paid on an edited bill.
  // The extra charges (labour, freight…) go in before the round-off, as the server does. A row with an
  // empty or 0 amount is no charge (left out when saving).
  const savedCharges = charges
    .map((c) => ({ note: c.note.trim(), amount: round2(Math.max(0, parseFloat(c.amount) || 0)) }))
    .filter((c) => c.amount > 0);
  const extraAmount = round2(savedCharges.reduce((sum, c) => sum + c.amount, 0));
  const chargesSent = savedCharges.map((c) => ({ note: c.note || null, amount: c.amount }));
  const beforeRounding = round2(itemsTotal - keptDiscount + extraAmount);
  const rounded = Math.round(beforeRounding);
  const roundOff = firm?.roundOffBills === false || (rounded < alreadyPaid && beforeRounding >= alreadyPaid)
    ? 0 : round2(rounded - beforeRounding);
  const grandTotal = round2(beforeRounding + roundOff);
  // Lines ticked "packed at shop" (the footer's "From shop" row).
  const shopLines = cart.filter(item => item.productId != null && item.fromShop === true).length;

  const paidExceedsTotal = editingBill != null && alreadyPaid > grandTotal + 0.001;
  const outstanding = round2(Math.max(0, grandTotal - alreadyPaid));
  // Partial: everything is paid, once an amount is typed in its Cash or UPI box (empty: nothing yet).
  const receivedAmount = paymentMethod === 'LATER'
    ? 0
    : paymentMethod === 'PARTIAL' ? (receivedInput.trim() === '' ? 0 : outstanding)
    : receivedInput.trim() === '' ? outstanding : Math.max(0, parseFloat(receivedInput) || 0);
  // Partial: the amount typed (at most what's to pay) in its box; the other box takes the rest.
  const splitTyped = round2(Math.min(outstanding, Math.max(0, parseFloat(receivedInput) || 0)));
  const cashPart = splitBy === 'CASH' ? splitTyped : round2(outstanding - splitTyped);
  const upiPart = round2(outstanding - cashPart);
  const paidNow = round2(Math.min(receivedAmount, outstanding));
  const changeToReturn = round2(Math.max(0, receivedAmount - outstanding));
  const dueAmount = round2(outstanding - paidNow);
  // The mode the payment is recorded with: a partial one is cash, with its UPI part sent beside it
  // (the server records the two as two payments).
  const paidBy = paymentMethod === 'PARTIAL' ? 'CASH' : paymentMethod;
  const upiAmount = paymentMethod === 'PARTIAL' && paidNow > 0 && upiPart > 0 ? upiPart : undefined;
  const partialMissing = paymentMethod === 'PARTIAL' && cart.length > 0 && outstanding > 0 && receivedInput.trim() === '';
  const needsCustomer = cart.length > 0 && dueAmount > 0 && !selectedCustomer;

  // Every line must have a price above 0 before the bill can go to Payment or be saved (the
  // server refuses it too). Its price is typed on the line: a custom line's, or a catalogue
  // line's whose product has no selling price yet. Only the Owner or a Manager may set one.
  // Without the price permission a custom line can't be billed at all: it blocks the save
  // until it's removed (the server refuses it too).
  const customRefused = !canChangePrice && cart.some(item => item.productId == null);
  const hasUnpricedCustom = !customRefused && cart.some(item => item.productId == null && !(item.price > 0));
  const unpricedCatalog = cart.filter(item => item.productId != null && !(item.price > 0));
  // The first line without a price: the Payment button waits for it.
  const unpricedLine = cart.find(item => !(item.price > 0));
  // A quantity box left empty or at 0 (2.5 kg is fine, at most 3 decimals).
  const badQty = cart.find(item => qtyProblem(item.quantity) !== null);

  // Voice still settling: something was said (or a phrase was cut off) whose final result
  // isn't in, or a final result isn't applied to the cart yet. Until then the cart is
  // provisional (an interim match shows quantity 1), so the bill waits for it.
  const lastVoiceId = commandHistory.length > 0 ? commandHistory[commandHistory.length - 1].id : 0;
  const voiceSettling = voicePending > 0 || lastVoiceId > appliedVoiceId;

  const saveBlocked = cart.length === 0 || saving || voiceSettling || customRefused || hasUnpricedCustom
    || unpricedCatalog.length > 0 || needsCustomer || paidExceedsTotal || badQty != null
    || partialMissing;

  // Phones: the bill bar shows once the bill has a line (or a saved bill is being edited). With nothing
  // left to show, the sheet closes too (cancelled, saved, last line removed). Done while rendering, so
  // the next item added doesn't reopen it.
  const billBarShown = cart.length > 0 || editingBill != null;
  if (billSheetOpen && !billBarShown) setBillSheetOpen(false);
  // The Payment sheet closes with the last line too.
  if (payOpen && cart.length === 0) setPayOpen(false);
  /** How much of each catalogue product is on the bill: its card is marked on phones. */
  // On the bill per product: pieces lines and box lines apart (each has its own card).
  const qtyInBill = new Map<number, number>();
  const boxesInBill = new Map<number, number>();
  cart.forEach(item => {
    if (item.productId == null) return;
    const m = item.packSize ? boxesInBill : qtyInBill;
    m.set(item.productId, (m.get(item.productId) ?? 0) + item.quantity);
  });

  // While the sheet is open: it slides up, the page under it doesn't scroll, Esc closes it (not while
  // a dialog over it has Esc), and it closes if the screen widens past phone size (the side panel is back).
  const sheetDialogOpen = customerPickerOpen;
  useEffect(() => {
    if (!billSheetOpen) return;
    billSheetRef.current?.animate(
      [{ transform: 'translateY(100%)' }, { transform: 'translateY(0)' }],
      { duration: 260, easing: 'cubic-bezier(.32,.72,0,1)' },
    );
    // The app's scroller is Layout's .main panel (html and body never scroll).
    const scroller = billSheetRef.current?.closest<HTMLElement>('.main') ?? document.body;
    const prev = scroller.style.overflow;
    scroller.style.overflow = 'hidden';
    const wide = window.matchMedia('(min-width: 640px)');
    const onWide = () => { if (wide.matches) setBillSheetOpen(false); };
    wide.addEventListener('change', onWide);
    return () => {
      scroller.style.overflow = prev;
      wide.removeEventListener('change', onWide);
    };
  }, [billSheetOpen]);
  useEffect(() => {
    if (!billSheetOpen || sheetDialogOpen || payOpen) return;
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') setBillSheetOpen(false); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [billSheetOpen, sheetDialogOpen, payOpen]);

  // The Payment sheet slides up like the phone bill sheet; Esc closes it (only it, not the bill sheet).
  // On tablets the panel is in the page's flow, so the sheet is scrolled into view.
  useEffect(() => {
    if (!payOpen) return;
    const sheet = paySheetRef.current;
    sheet?.animate(
      [{ transform: 'translateY(100%)' }, { transform: 'translateY(0)' }],
      { duration: 260, easing: 'cubic-bezier(.32,.72,0,1)' },
    );
    sheet?.focus({ preventScroll: true });
    if (window.matchMedia('(min-width: 640px) and (max-width: 1023.98px)').matches) sheet?.scrollIntoView({ block: 'nearest' });
  }, [payOpen]);
  useEffect(() => {
    if (!payOpen || sheetDialogOpen) return;
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') setPayOpen(false); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [payOpen, sheetDialogOpen]);

  const openPayment = () => setPayOpen(true);
  const closePayment = () => setPayOpen(false);
  /** Phones: closing the bill sheet closes the Payment sheet over it too. */
  const closeBillSheet = () => {
    setBillSheetOpen(false);
    setPayOpen(false);
  };
  // The two sheets' grab handles: dragged, the sheet grows or shrinks with the finger; a tap, or a drag
  // down low enough, closes it.
  const billSheetDrag = useSheetDrag(billSheetRef, closeBillSheet, 200);
  const paySheetDrag = useSheetDrag(paySheetRef, closePayment);
  // A size the bill sheet was dragged to ends with it (on wider screens the same panel is the side panel).
  useEffect(() => { if (!billSheetOpen) clearSheetSize(billSheetRef.current); }, [billSheetOpen]);

  /** "+ Add extra charge": a new empty row, its note box focused. */
  const addCharge = () => {
    if (charges.length >= MAX_CHARGES) return;
    const row = chargeDraft();
    focusChargeId.current = row.id;
    setCharges([...charges, row]);
    setEditingCharges((s) => new Set(s).add(row.id));
  };
  /** The pencil: the charge's note is open for typing again. */
  const startChargeNote = (id: number) => {
    focusChargeId.current = id;
    setEditingCharges((s) => new Set(s).add(id));
  };
  /**
   * Enter in a note, or leaving it: the note becomes the row's label, like "Received", and the amount
   * box takes over (after Enter). Left blank, the charge goes.
   */
  const endChargeNote = (id: number, toAmount: boolean) => {
    setEditingCharges((s) => {
      const next = new Set(s);
      next.delete(id);
      return next;
    });
    if (!charges.find((c) => c.id === id)?.note.trim()) {
      removeCharge(id);
      return;
    }
    if (toAmount) focusAmountId.current = id;
  };
  /** The bin beside the pencil: takes the charge off once confirmed. */
  const deleteCharge = async (c: ChargeDraft) => {
    const ok = await confirm({
      title: 'Remove this charge?',
      message: (
        <>
          <span className="font-semibold text-on-surface">{c.note.trim() || 'Extra charge'}</span>
          {Number(c.amount) > 0 ? ` (Rs. ${Number(c.amount).toFixed(2)})` : ''} comes off this bill.
        </>
      ),
      confirmLabel: 'Remove',
    });
    if (ok) removeCharge(c.id);
  };
  const editCharge = (id: number, change: Partial<ChargeDraft>) =>
    setCharges((list) => list.map((c) => (c.id === id ? { ...c, ...change } : c)));
  const removeCharge = (id: number) => setCharges((list) => list.filter((c) => c.id !== id));

  /** Empties the draft (after a save, or when it's discarded). */
  const clearDraft = () => {
    setCart([]);
    setSelectedCustomer(null);
    setPaymentMethod('CASH');
    setReceivedInput('');
    setSplitBy('CASH');
    setEditingBill(null);
    setPriceDrafts({});
    setCharges([]);
    setPayOpen(false);
    localStorage.removeItem(billKey);
    clearSaveRequestId(shopId, 'billing');
  };

  /** A saved bill's quantities, taken off the stock of the products on screen. */
  const takeStock = (bill: Bill) => {
    const sold = new Map<number, number>();
    for (const item of bill.items) {
      if (item.productId != null) {
        // Stock is in pieces: a box line's boxes × its box size.
        const pieces = item.quantity * (item.packSize ? Number(item.packSize) : 1);
        sold.set(item.productId, (sold.get(item.productId) ?? 0) + pieces);
      }
    }
    const less = (list: Product[]) => list.map(p => (sold.has(p.id)
      ? { ...p, stockQuantity: noStockCheck ? roundQty(p.stockQuantity - (sold.get(p.id) ?? 0)) : Math.max(0, roundQty(p.stockQuantity - (sold.get(p.id) ?? 0))) }
      : p));
    firstProductsRef.current = less(firstProductsRef.current);
    setProducts(less);
  };

  /**
   * After a save, the first products are read again in the background (stock sold or bought
   * elsewhere shows too), never holding the page. Not while a search is on screen: it stays.
   */
  const refreshProducts = () => {
    if (searchQueryRef.current.trim() === '') void loadProducts();
  };

  /** Cancel / discard an edit: the bill goes, and so does anything said for it that isn't in yet. */
  const resetBill = () => {
    if (savingRef.current) return;
    dropVoice();
    clearDraft();
  };

  const handleSaveBill = async () => {
    if (saveBlocked || savingRef.current) return;
    // From here until the request settles the draft is frozen (see savingRef).
    savingRef.current = true;
    setSaving(true);
    const items = cart.map(item => item.productId != null
      ? { productId: item.productId, quantity: item.quantity, unitPrice: item.price, fromShop: item.fromShop === true,
          ...(item.packSize ? { inPacks: true } : {}) }
      : { customName: item.name, quantity: item.quantity, unitPrice: item.price, unit: item.unit || undefined }
    );
    try {
      if (editingBill) {
        const body = {
          customerId: selectedCustomer?.id,
          items,
          paidAmount: paidNow,
          paymentMode: paidNow > 0 ? paidBy : undefined,
          upiAmount,
          // Always sent on an edit: the list replaces the bill's, an empty one takes them off.
          charges: chargesSent,
        };
        const scope = `bill-edit:${editingBill.id}`;
        // Same edit resent (e.g. the reply was lost) → same id → the amount collected is taken once.
        const res = await billApi.update(editingBill.id, { ...body, clientRequestId: saveRequestId(shopId, scope, body) });
        clearSaveRequestId(shopId, scope);
        showToast(`Bill ${res.data.billNumber} updated`, 'success');
        clearDraft();
        // Back to the Bill Ledger with the updated bill open in its side panel.
        if (canViewBills) navigate(billPath(res.data.id));
        else refreshProducts();
        return;
      }
      const body = {
        customerId: selectedCustomer?.id,
        items,
        paidAmount: paidNow,
        paymentMode: paidNow > 0 ? paidBy : undefined,
        upiAmount,
        charges: chargesSent.length > 0 ? chargesSent : undefined,
      };
      // Same bill retried (e.g. the reply was lost) → same id → no duplicate bill.
      const res = await billApi.create({ ...body, clientRequestId: saveRequestId(shopId, 'billing', body) });
      showToast(`Bill ${res.data.billNumber} saved`, 'success');
      setSavedBill(res.data);
      setBillSheetOpen(false);
      // Not resetBill: nothing said was unsettled when Save was pressed (it waits for voice),
      // so voice results that came in during the save were said after it: they're held
      // (see whenNotSaving) and go to the new bill.
      clearDraft();
      // The grid shows the stock the bill took at once; the next bill isn't held for a reload.
      takeStock(res.data);
      refreshProducts();
    } catch (err) {
      console.error('Failed to save bill:', err);
      showToast(errorMessage(err, editingBill ? "Couldn't update the bill" : "Couldn't save the bill"), 'error');
    } finally {
      savingRef.current = false;
      setSaving(false);
      const held = saveSettledRef.current;
      saveSettledRef.current = [];
      held.forEach(resume => resume());
    }
  };

  const handleCancelBill = () => resetBill();
  /** ✕: cancel the bill (or discard the edit). In the compact bar under the items. */
  const cancelBillButton = (
    <button
      type="button"
      onClick={handleCancelBill}
      disabled={(cart.length === 0 && !editingBill) || saving}
      aria-label={editingBill ? 'Discard edit' : 'Cancel bill'}
      title={editingBill ? 'Discard edit' : 'Cancel bill'}
      className="w-11 h-11 shrink-0 rounded-xl bg-white border border-outline-variant/60 text-on-surface-variant flex items-center justify-center hover:border-red-300 hover:text-red-600 transition-colors disabled:opacity-55 disabled:cursor-not-allowed disabled:hover:border-outline-variant/60 disabled:hover:text-on-surface-variant"
    >
      <X size={16} />
    </button>
  );

  const choosePaymentMethod = (mode: PaymentMethod) => {
    setPaymentMethod(mode);
    setReceivedInput('');
    setSplitBy('CASH');
  };

  // `unit`: a box card's (owner, 22 Nov 2026: "5 CART in Stock", not a bare "5").
  const getStockBadge = (product: Product, unit?: string | null) => {
    const n = `${formatQty(product.stockQuantity)}${unit ? ` ${unit}` : ''}`;
    if (product.stockQuantity < 0) return { label: `${n} in Stock`, color: 'bg-red-500' };
    if (product.stockQuantity === 0) return { label: 'Out of Stock', color: 'bg-red-500' };
    if (product.stockQuantity <= product.lowStockThreshold) return { label: `Low: ${n}`, color: 'bg-amber-500' };
    if (product.stockQuantity > 100) return { label: `${n} in Stock`, color: 'bg-green-500' };
    return { label: `${n} in Stock`, color: 'bg-blue-500' };
  };

  // Fix: removed `-m-4 lg:-m-6` (those negative margins were a hack against the
  // old Layout's p-6 padding; the new shell has no main padding, so the negatives
  // shoved the right panel past the viewport edge → "active bill cut off" bug).
  // Fix: topbar is 64px in the new shell, not 5.5rem.
  // Fix: added `min-w-0` to the product-grid column so flex can shrink it instead
  // of overflowing horizontally and pushing the right panel off-screen.
  // Responsive: side-by-side on lg+, stacked vertically on < lg so the product
  // grid and Active Bill panel both stay usable on tablet/mobile.
  // Phones (< sm): the products take the screen and the panel isn't drawn under them. A bill bar
  // floats at the bottom (count, customer, total); tapping it opens the same panel, same state, as a
  // bottom sheet over the products. Tablets and computers are unchanged.
  return (
    <div ref={billRowRef} style={{ '--bill-w': `${shownBillWidth}px` } as React.CSSProperties}
      className={`flex flex-col lg:flex-row relative lg:h-[calc(100vh-64px)] min-h-[calc(100vh-64px)] ${resizingBill ? 'select-none cursor-col-resize' : ''}`}>
      {voiceOpen && (
        // Backdrop covers everything EXCEPT the Active Bill panel (380 px, or as dragged) on
        // the right (desktop only — on mobile the panel is below the grid so
        // we cover the full viewport).
        <div
          className="fixed inset-0 lg:left-0 lg:right-[var(--bill-w)] z-50 flex items-center justify-center bg-black/30 backdrop-blur-sm p-4"
        >
          <VoicePanel
            audioLevelRef={audioLevelRef}
            interimTranscript={interimTranscript}
            commandHistory={commandHistory}
            liveResults={liveResults}
            error={voiceError}
            isListening={voiceStatus === 'listening'}
            connecting={voiceStatus === 'connecting'}
            finishing={voiceStatus === 'finishing'}
            processing={voicePending > 0}
            onStart={() => {
              resetVoice();
              startListening();
            }}
            onStop={stopListening}
            onClose={() => {
              // Also while still starting (the microphone prompt may be open), so it never stays on.
              stopListening();
              setVoiceOpen(false);
            }}
          />
        </div>
      )}

      {/* Product Grid Area (on phones, room at the bottom so the bill bar never hides the last products) */}
      <div className={`@container flex-1 min-w-0 flex flex-col bg-white p-4 sm:p-5 lg:overflow-hidden ${
        billBarShown ? 'max-sm:pb-[calc(6rem+env(safe-area-inset-bottom))]' : ''
      }`}>
        {/* Search bar */}
        <div className="flex items-center gap-3 mb-5">
          <div className="relative flex-1">
            <Search size={18} className="absolute left-4 top-1/2 -translate-y-1/2 text-outline" />
            <input
              type="text"
              placeholder="Search products, categories, or barcode..."
              value={searchQuery}
              onChange={(e) => handleSearch(e.target.value)}
              className="w-full pl-11 pr-4 py-3 bg-surface-container-low rounded-xl text-sm text-on-surface placeholder:text-outline outline-none focus:ring-2 focus:ring-primary/20"
            />
          </div>
          <button
            aria-label="Voice billing"
            onClick={() => {
              if (voiceStatus === 'listening' || voiceStatus === 'connecting') {
                stopListening();
                return;
              }
              resetVoice();
              setVoiceOpen(true);
              startListening();
            }}
            className={`w-12 h-12 rounded-full flex items-center justify-center transition-colors shadow-sm ${
              voiceStatus === 'listening'
                ? 'bg-red-500 border border-red-500 text-white animate-pulse'
                : 'bg-white border border-outline-variant text-on-surface hover:border-primary hover:text-primary'
            }`}
          >
            <Mic size={18} />
          </button>
        </div>

        {/* Product cards grid */}
        <div className="flex-1 lg:overflow-y-auto">
          {productsLoading ? (
            <ProductGridSkeleton byOwnWidth={sidebarCollapsed} />
          ) : products.length === 0 ? (
            <div className="flex items-center justify-center h-full text-sm text-outline py-10">
              No products found
            </div>
          ) : (
            <div className={productGridClass(sidebarCollapsed)} data-testid="billing-product-grid">
              {products.flatMap(product => (hasBox(product) ? [product, { ...product, box: true as const }] : [product])).map(tile => {
                // A product with a box has a second card (owner, 16 Nov 2026): "BOX of 24" at the box price,
                // its stock in whole boxes; a tap adds a box line, apart from the pieces.
                const box = 'box' in tile;
                const product: Product = tile;
                const size = box ? (product.packSize ?? 1) : 1;
                const stockHere = box ? Math.floor(product.stockQuantity / size) : product.stockQuantity;
                const out = (box ? product.stockQuantity < size : product.stockQuantity <= 0) && !noStockCheck;
                const badge = box
                  ? getStockBadge({ ...product, stockQuantity: stockHere, lowStockThreshold: Math.floor(product.lowStockThreshold / size) }, product.packUnit)
                  : getStockBadge(product);
                const inBill = (box ? boxesInBill : qtyInBill).get(product.id);
                const price = box ? boxPrice(product) : product.sellingPrice;
                return (
                  <button
                    key={box ? `box-${product.id}` : product.id}
                    onClick={() => (box ? addBoxToCart(product) : addToCart(product))}
                    disabled={out || saving}
                    data-testid={box ? 'product-card-box' : undefined}
                    className={`bg-white rounded-2xl overflow-hidden transition-all group text-left ${
                      out ? 'opacity-50 cursor-not-allowed' : saving ? 'opacity-70 cursor-wait' : ''
                    } ${inBill != null ? 'max-sm:outline-2 max-sm:outline-primary' : ''}`}
                    style={{
                      boxShadow:
                        '0 16px 32px -8px rgba(41, 38, 27, 0.22), 0 6px 14px -4px rgba(41, 38, 27, 0.14), 0 2px 4px rgba(41, 38, 27, 0.06)',
                    }}
                    onMouseEnter={(e) => {
                      if (out || saving) return;
                      e.currentTarget.style.boxShadow =
                        '0 28px 50px -12px rgba(41, 38, 27, 0.32), 0 12px 22px -6px rgba(41, 38, 27, 0.20), 0 4px 8px rgba(41, 38, 27, 0.10)';
                      e.currentTarget.style.transform = 'translateY(-3px)';
                    }}
                    onMouseLeave={(e) => {
                      e.currentTarget.style.boxShadow =
                        '0 16px 32px -8px rgba(41, 38, 27, 0.22), 0 6px 14px -4px rgba(41, 38, 27, 0.14), 0 2px 4px rgba(41, 38, 27, 0.06)';
                      e.currentTarget.style.transform = 'translateY(0)';
                    }}
                  >
                    <div className="relative p-4 pb-2">
                      <span className={`absolute top-3 left-3 px-2.5 py-0.5 rounded-md text-[10px] font-bold text-white ${badge.color}`}>
                        {badge.label}
                      </span>
                      {/* Phones: already on the bill (the bill is in a sheet there, so the card says so) */}
                      {inBill != null && (
                        <span
                          className="sm:hidden absolute top-3 right-3 min-w-5 h-5 px-1 rounded-md bg-primary text-white text-[10px] font-bold flex items-center justify-center tabular-nums"
                          aria-label={`${formatQty(inBill)} on the bill`}
                        >
                          {formatQty(inBill)}
                        </span>
                      )}
                      <div className="w-full h-28 flex items-center justify-center text-5xl mt-4">
                        <div className="w-16 h-16 rounded-xl bg-surface-container-low flex items-center justify-center">
                          {box
                            ? <Package size={26} className="text-outline" />
                            : <span className="text-2xl text-outline">{product.name.charAt(0)}</span>}
                        </div>
                      </div>
                    </div>
                    <div className="px-4 pb-4">
                      {/* The name, then its MRP: a long name is cut short, the MRP always shows. */}
                      <div className="flex items-baseline gap-1 min-w-0" title={product.name}>
                        <span className="text-sm font-semibold text-on-surface truncate min-w-0">{product.name}</span>
                        {product.mrp != null && product.mrp > 0 && (
                          <span className="shrink-0 text-xs font-semibold text-on-surface-variant tabular-nums" data-testid="product-card-mrp">
                            {mrpTag(product.mrp)}
                          </span>
                        )}
                      </div>
                      <div className="flex items-baseline gap-1 mt-1">
                        {(!box && product.incomplete) || !(price > 0) ? (
                          // No selling price yet: it's billed like any other, its price typed on the line.
                          <span className="text-sm font-semibold text-amber-600/80">No price</span>
                        ) : (
                          <span className="text-sm font-bold text-primary">Rs. {price.toFixed(2)}</span>
                        )}
                        <span className="text-[11px] text-outline">
                          {box ? `${product.packUnit} of ${formatQty(size)}` : product.unit || 'PC'}
                        </span>
                      </div>
                    </div>
                  </button>
                );
              })}
            </div>
          )}
        </div>

      </div>

      {/* Phones: the bill bar. Tapping it opens the bill as a sheet. */}
      {billBarShown && !billSheetOpen && (
        <button
          type="button"
          onClick={() => setBillSheetOpen(true)}
          aria-label="View bill"
          data-testid="bill-bar"
          className="sm:hidden fixed inset-x-3 bottom-[calc(0.75rem+env(safe-area-inset-bottom))] z-30 flex items-center gap-3 rounded-2xl bg-on-surface text-white pl-3 pr-2 py-2 text-left shadow-[0_16px_32px_-8px_rgba(41,38,27,0.45),0_6px_14px_-4px_rgba(41,38,27,0.25)] animate-[fadeIn_0.2s_ease-out]"
        >
          <span className="w-9 h-9 shrink-0 rounded-lg bg-primary flex items-center justify-center text-sm font-bold tabular-nums">
            {cart.length}
          </span>
          <span className="flex-1 min-w-0">
            <span className="block text-[11px] text-white/70 truncate">
              {editingBill ? `Editing ${editingBill.billNumber}` : `item${cart.length === 1 ? '' : 's'} in bill`}
              {' · '}
              {selectedCustomer ? selectedCustomer.name : 'Walk-in'}
            </span>
            <span className="block text-base font-bold tabular-nums truncate">Rs. {grandTotal.toFixed(2)}</span>
          </span>
          <span className="shrink-0 h-10 px-3.5 rounded-xl bg-primary flex items-center gap-1 text-sm font-semibold">
            View bill <ChevronUp size={16} />
          </span>
        </button>
      )}
      {/* Phones: dims the products under the open sheet; a tap closes it. */}
      {billSheetOpen && (
        <div
          className="sm:hidden fixed inset-0 z-40 bg-[rgba(41,38,27,0.35)] backdrop-blur-[4px] animate-[fadeIn_0.2s_ease-out]"
          onClick={closeBillSheet}
          aria-hidden="true"
        />
      )}

      {/* Right Panel - Active Bill. On lg+ it's a fixed 380px column;
          sm to lg it stretches full-width and flows below the product grid;
          on phones it's hidden until the bill bar opens it as a bottom sheet, where (as on lg+) only
          the lines scroll: the header and the money part below them stay in view. */}
      <div
        ref={billSheetRef}
        role={billSheetOpen ? 'dialog' : undefined}
        aria-label={billSheetOpen ? 'Active bill' : undefined}
        data-testid="billing-bill-panel"
        className={`relative w-full lg:w-[var(--bill-w)] lg:max-w-[calc(100%-420px)] shrink-0 bg-surface-container-low flex flex-col border-t lg:border-t-0 lg:border-l border-outline-variant/40 ${
          // Tablets: the panel is as tall as its lines, so it's given room for the Payment sheet.
          payOpen ? 'sm:max-lg:min-h-[640px] ' : ''
        }${
          billSheetOpen
            ? 'max-sm:flex max-sm:fixed max-sm:inset-x-0 max-sm:bottom-0 max-sm:z-40 max-sm:max-h-[88dvh] max-sm:rounded-t-[20px] max-sm:border-t-0 max-sm:pb-[env(safe-area-inset-bottom)] max-sm:shadow-[0_-12px_32px_-8px_rgba(41,38,27,0.3)]'
            : 'max-sm:hidden'
        }`}
      >
        {/* The divider (computers, sidebar folded): dragged left or right, or moved with the arrow keys, it
            makes the bill wider or narrower; a double-click puts it back to 380 px. */}
        {sidebarCollapsed && (
          <div
            role="separator"
            aria-orientation="vertical"
            aria-label="Resize the bill"
            aria-valuenow={shownBillWidth}
            aria-valuemin={BILL_MIN_WIDTH}
            tabIndex={0}
            title="Drag to make the bill wider or narrower"
            data-testid="bill-resize"
            onPointerDown={startBillResize}
            onKeyDown={keyBillResize}
            onDoubleClick={() => setBillWidth(BILL_WIDTH)}
            className="hidden lg:block absolute inset-y-0 -left-1.5 w-3 z-20 cursor-col-resize touch-none group outline-none"
          >
            <span className={`absolute inset-y-0 left-1/2 -translate-x-1/2 w-[3px] rounded-full transition-colors ${
              resizingBill ? 'bg-primary' : 'bg-transparent group-hover:bg-primary/50 group-focus-visible:bg-primary'}`} />
          </div>
        )}
        {/* Phones: the sheet's grab handle. Dragged, it makes the sheet taller or shorter; a tap, or a drag
            down low enough, closes it. */}
        <button
          type="button"
          {...billSheetDrag}
          aria-label="Close bill"
          className="sm:hidden shrink-0 w-full h-6 flex items-center justify-center bg-surface-container-low touch-none"
        >
          <span className="w-10 h-1.5 rounded-full bg-outline-variant" />
        </button>
        {/* Header: the title (and how many lines), the customer on the right */}
        <div className="shrink-0 px-4 sm:px-5 pt-4 pb-3 flex items-center justify-between gap-3">
          <div className="flex items-center gap-2 min-w-0">
            <div className="w-7 h-7 rounded-lg bg-primary flex items-center justify-center shrink-0">
              <Receipt size={14} className="text-white" />
            </div>
            <span className="text-sm font-semibold text-on-surface">Active Bill</span>
            {cart.length > 0 && (
              <span className="text-[11px] text-outline whitespace-nowrap">· {cart.length} item{cart.length === 1 ? '' : 's'}</span>
            )}
          </div>
          {/* Customer selector — opens searchable modal (an online order's customer: its step first) */}
          <button
            type="button"
            onClick={openCustomerPicker}
            disabled={saving}
            className="h-8 flex items-center gap-1.5 px-3 rounded-lg bg-white border border-outline-variant/60 text-xs font-medium text-on-surface hover:border-primary hover:text-primary transition-colors max-w-[180px] min-w-0 disabled:opacity-60 disabled:cursor-wait"
          >
            <span className="truncate">
              {selectedCustomer ? selectedCustomer.name : 'Walk-in Customer'}
            </span>
            <ChevronDown size={12} className="shrink-0" />
          </button>
        </div>


        {editingBill && (
          <div className="mx-4 sm:mx-5 mb-3 flex items-center gap-2 rounded-xl bg-amber-50 border border-amber-200 px-3 py-2 text-xs text-on-surface">
            <Pencil size={14} className="shrink-0 text-amber-700" />
            <span className="flex-1 min-w-0 truncate">
              Editing bill <span className="font-semibold">{editingBill.billNumber}</span>
            </span>
            <button
              type="button"
              onClick={resetBill}
              disabled={saving}
              className="shrink-0 text-outline hover:text-on-surface"
              title="Stop editing — the saved bill stays unchanged"
              aria-label="Stop editing"
            >
              <X size={14} />
            </button>
          </div>
        )}

        {/* Line items: their own scroll on lg+ (the parent has a fixed height) and in the phone sheet;
            natural flow on tablets, where the page itself scrolls. */}
        <div className="flex-1 lg:overflow-y-auto max-sm:overflow-y-auto max-sm:overscroll-contain px-4 sm:px-5 min-h-[160px]">
          {cart.length === 0 ? (
            <div className="flex items-center justify-center h-full min-h-[160px] text-sm text-outline">
              Add products to start billing
            </div>
          ) : (
            <div className="divide-y divide-outline-variant/30">
            {cart.map(item => (
              <div key={item.id} className="flex items-start gap-2 py-2.5">
                {/* "Packed at shop": the same slot on every line, so the quantities stay in one column.
                    Ticked, the line comes out of the Shop's stock and counts as loaded once saved. */}
                {!shopOnly && <div className="w-5 shrink-0 flex justify-center pt-0.5">
                  {item.productId != null && (
                    <input
                      type="checkbox"
                      checked={item.fromShop === true}
                      disabled={saving}
                      onChange={(e) => setFromShop(item.id, e.target.checked)}
                      aria-label={`Packed at shop: ${item.name}`}
                      title="Packed at shop: taken from Shop stock and loaded now"
                      className="w-4 h-4 accent-[var(--accent)] cursor-pointer disabled:cursor-wait"
                    />
                  )}
                </div>}
                <div className="flex-1 min-w-0">
                  <div className="text-sm font-semibold text-on-surface flex items-center gap-1.5">
                    <span className="truncate">{item.name}</span>
                    {item.productId == null && (
                      <span className="shrink-0 text-[9px] font-bold uppercase tracking-wide px-1.5 py-0.5 rounded bg-amber-100 text-amber-700">Custom</span>
                    )}
                  </div>
                  {item.productId == null && !canChangePrice ? (
                    // Not the Owner or a Manager: no price box; the line has to go.
                    <div className="text-[11px] text-red-600">Not in the catalogue · remove it to save</div>
                  ) : !canChangePrice && !(item.price > 0) ? (
                    // A product with no selling price yet: only the Owner or a Manager may set one.
                    <div className="text-[11px] text-red-600">No price set: ask the Owner or a Manager</div>
                  ) : item.productId == null
                    || (editingPrice?.id !== item.id && (!(item.price > 0) || priceDrafts[item.id] !== undefined)) ? (
                    // Custom line, or a product with no selling price yet: the price is typed here
                    // (a spoken one may be 0, name only) before the bill goes to Payment. The box
                    // stays while it's typed in.
                    <div className={`text-[11px] flex items-center gap-1 ${!(item.price > 0) ? 'text-red-500' : 'text-outline'}`}>
                      <span>Rs.</span>
                      <input
                        type="text"
                        inputMode="decimal"
                        value={priceDrafts[item.id] ?? (!(item.price > 0) ? '' : String(item.price))}
                        placeholder={item.productId == null ? 'set price' : 'Set price'}
                        disabled={saving}
                        onChange={(e) => typePrice(item.id, e.target.value)}
                        onBlur={() => endPriceTyping(item.id)}
                        onFocus={(e) => e.target.select()}
                        aria-label={`Price for ${item.name}`}
                        className="w-16 px-1.5 py-0.5 rounded bg-surface-container-high outline-none focus:bg-white focus:ring-2 focus:ring-primary/30"
                      />
                      {item.unit && <span>/ {item.unit}</span>}
                    </div>
                  ) : editingPrice?.id === item.id ? (
                    // The Owner or a Manager changing a catalogue line's price: for this bill
                    // only (a regular customer's rate); the catalogue keeps its own.
                    <div className="text-[11px] flex items-center gap-1 text-outline">
                      <span>Rs.</span>
                      <input
                        type="text"
                        inputMode="decimal"
                        autoFocus
                        value={priceDrafts[item.id] ?? (item.price === 0 ? '' : String(item.price))}
                        disabled={saving}
                        onChange={(e) => typePrice(item.id, e.target.value)}
                        onBlur={() => finishPriceEdit(item.id, true)}
                        onKeyDown={(e) => {
                          if (e.key === 'Enter') e.currentTarget.blur();
                          // Esc only undoes the price here; it doesn't also close the phone's bill sheet.
                          if (e.key === 'Escape') { e.stopPropagation(); finishPriceEdit(item.id, false); }
                        }}
                        onFocus={(e) => e.target.select()}
                        aria-label={`Price for ${item.name}`}
                        className="w-16 px-0.5 bg-transparent border-b border-primary/60 text-on-surface outline-none"
                      />
                      {item.unit && <span>/ {item.unit}</span>}
                    </div>
                  ) : (
                    <div className="flex items-center gap-1.5 flex-wrap">
                    {item.mrp != null && item.mrp > 0 && (
                      // The MRP on the pack; the bill is at the selling price beside it.
                      <span className="text-[11px] font-semibold text-on-surface-variant" data-testid="bill-line-mrp">
                        MRP Rs. {item.mrp.toFixed(2)}
                        <span className="font-normal text-outline"> ·</span>
                      </span>
                    )}
                    <div
                      className={`text-[11px] ${item.price <= 0 ? 'text-red-500' : 'text-outline'} ${canChangePrice ? 'cursor-text select-none touch-manipulation' : ''}`}
                      title={canChangePrice ? 'Double-click to change the price for this bill' : undefined}
                      tabIndex={canChangePrice ? 0 : undefined}
                      onDoubleClick={canChangePrice ? () => startPriceEdit(item) : undefined}
                      onPointerDown={canChangePrice ? (e) => { if (e.pointerType === 'touch') notePriceTouch(e.clientX, e.clientY); } : undefined}
                      onClick={canChangePrice ? () => priceTapped(item) : undefined}
                      onKeyDown={canChangePrice ? (e) => { if (e.key === 'Enter') startPriceEdit(item); } : undefined}
                    >
                      Rs. {item.price.toFixed(2)}{item.unit ? ` / ${item.unit}` : ''}
                      {item.packSize ? ` of ${formatQty(Number(item.packSize))}` : ''}
                    </div>
                    </div>
                  )}
                </div>
                <div className="flex items-center gap-3 ml-3">
                  <div className="flex items-center gap-1">
                    <button
                      onClick={() => {
                        if (item.quantity <= 1) {
                          removeFromCart(item.id);
                        } else {
                          updateQty(item.id, -1);
                        }
                      }}
                      disabled={saving}
                      className="w-6 h-6 rounded-md bg-surface-container-high flex items-center justify-center text-on-surface-variant hover:bg-surface-container-highest transition-colors disabled:opacity-50 disabled:cursor-wait"
                    >
                      <Minus size={10} />
                    </button>
                    <QtyInput
                      value={item.quantity}
                      disabled={saving}
                      onChange={(q) => setQuantity(item.id, q)}
                      onBlur={() => {
                        if (item.quantity <= 0) setQuantity(item.id, 1);
                      }}
                      onFocus={(e) => e.target.select()}
                      aria-label={`Quantity for ${item.name}`}
                      className="w-12 text-center text-sm font-semibold text-on-surface bg-transparent outline-none rounded cursor-text hover:bg-surface-container-high focus:bg-white focus:ring-2 focus:ring-primary/30"
                    />
                    {/* The unit isn't repeated here: the price line under the name already says it ("Rs. 5.00 / PCS"). */}
                    <button
                      onClick={() => updateQty(item.id, 1)}
                      disabled={saving}
                      className="w-6 h-6 rounded-md bg-surface-container-high flex items-center justify-center text-on-surface-variant hover:bg-surface-container-highest transition-colors disabled:opacity-50 disabled:cursor-wait"
                    >
                      <Plus size={10} />
                    </button>
                  </div>
                  <span className="text-sm font-bold text-on-surface w-20 text-right">Rs. {lineAmount(item.quantity, item.price).toFixed(2)}</span>
                </div>
              </div>
            ))}
            </div>
          )}
        </div>

        {/* Footer: one compact bar, so the lines get the height. The money part (payment, the charge,
            the totals, Save) is in the Payment sheet that slides up over the bill. */}
        <div className="shrink-0 px-4 sm:px-5 py-3 border-t border-outline-variant/40 flex items-center gap-3">
          <div className="min-w-0">
            {unpricedLine ? (
              // Why Payment waits: a line still without a price.
              <div className="text-[11px] font-medium text-red-600 whitespace-nowrap truncate" role="status" data-testid="billing-payment-blocked">
                {canChangePrice ? `Set the price for ${unpricedLine.name}`
                  : unpricedLine.productId == null ? `${unpricedLine.name} isn't in the catalogue: remove it`
                  : `No price for ${unpricedLine.name}: ask the Owner or a Manager`}
              </div>
            ) : (
            <div className="text-[11px] text-outline whitespace-nowrap truncate" data-testid="bill-summary">
              {cart.length} item{cart.length === 1 ? '' : 's'}
              {savedCharges.length === 1 ? ` · ${savedCharges[0].note || 'Extra charge'} +Rs. ${extraAmount}`
                : savedCharges.length > 1 ? ` · +Rs. ${extraAmount} charges` : ''}
            </div>
            )}
            <div className="text-xl font-bold text-primary tabular-nums leading-6 whitespace-nowrap" data-testid="bill-grand-total">
              Rs. {grandTotal.toFixed(2)}
            </div>
          </div>
          <span className="flex-1" />
          {cancelBillButton}
          <button
            type="button"
            onClick={openPayment}
            disabled={cart.length === 0 || unpricedLine != null}
            className={`${primaryBtn} h-11 px-4 shrink-0`}
            data-testid="billing-payment"
          >
            Payment
            <ChevronRight size={16} />
          </button>
        </div>

        {payOpen && (
          <>
            {/* Dims and blurs the bill behind the Payment sheet; a tap closes it. */}
            <div
              className="absolute inset-0 z-20 bg-black/30 backdrop-blur-sm max-sm:rounded-t-[20px] animate-[fadeIn_0.2s_ease-out]"
              onClick={closePayment}
              aria-hidden="true"
            />
            {/* The Payment sheet: up from the bottom of the bill panel, as tall as it needs (up to 80% of the
                panel). On phones it slides up over the bill sheet. */}
            <div
              ref={paySheetRef}
              role="dialog"
              aria-label="Payment"
              tabIndex={-1}
              className="absolute inset-x-0 bottom-0 z-30 max-h-[80%] flex flex-col rounded-t-[20px] bg-surface-container-low outline-none shadow-[0_-12px_32px_-8px_rgba(41,38,27,0.3)] max-sm:fixed max-sm:max-h-[80dvh] max-sm:pb-[env(safe-area-inset-bottom)]"
              data-testid="billing-payment-sheet"
            >
              {/* Grab handle: dragged, it makes the sheet taller or shorter; a tap, or a drag down low
                  enough, closes it. */}
              <button
                type="button"
                {...paySheetDrag}
                aria-label="Close payment"
                className="shrink-0 w-full h-6 flex items-center justify-center touch-none"
              >
                <span className="w-10 h-1.5 rounded-full bg-outline-variant" />
              </button>
              <div className="flex-1 min-h-0 overflow-y-auto overscroll-contain px-4 sm:px-5">
              {shopLines > 0 && !shopOnly && (
                // The lines ticked "packed at shop": out of the Shop's stock, loaded the moment the bill is saved.
                <div className="py-2.5 flex items-center justify-between gap-3 border-b border-outline-variant/30" data-testid="from-shop">
                  <span className={headCell}>From shop</span>
                  <span className="text-xs text-on-surface-variant text-right">
                    {shopLines} item{shopLines === 1 ? '' : 's'} · {selectedCustomer ? 'loaded now' : 'from Shop stock'}
                  </span>
                </div>
              )}

              <div className="py-3 space-y-2.5">
                {editingBill && (
                  // Editing: payments already recorded stay; only the difference is collected now.
                  <>
                    <div className="flex items-center justify-between gap-3">
                      <span className={headCell}>Already paid</span>
                      <span className="w-40 text-right text-sm font-semibold text-on-surface tabular-nums">Rs. {alreadyPaid.toFixed(2)}</span>
                    </div>
                    {paymentStaysWith && editingBill && (
                      <div className="text-[11px] text-on-surface-variant" data-testid="payment-stays">
                        Rs. {editingBill.paidAmount.toFixed(2)} paid on it stays with {paymentStaysWith}, as their lump sum.
                      </div>
                    )}
                    <div className="flex items-center justify-between gap-3">
                      <span className={headCell}>Balance to collect</span>
                      <span className="w-40 text-right text-sm font-semibold text-on-surface tabular-nums">Rs. {outstanding.toFixed(2)}</span>
                    </div>
                  </>
                )}
                {(!editingBill || outstanding > 0) && (
                  <>
                    {/* How it's paid: a compact segmented control; only the chosen one is raised. */}
                    <div
                      role="group"
                      aria-label="Payment method"
                      className="flex gap-1 p-1 rounded-xl"
                      style={{ background: 'var(--surface-2)', border: '1px solid var(--line)' }}
                    >
                      {(['CASH', 'UPI', 'PARTIAL', 'LATER'] as const).map((mode) => {
                        const active = paymentMethod === mode;
                        const label = mode === 'CASH' ? 'Cash' : mode === 'UPI' ? 'UPI' : mode === 'PARTIAL' ? 'Partial' : 'Due';
                        return (
                          <button
                            key={mode}
                            type="button"
                            onClick={() => choosePaymentMethod(mode)}
                            disabled={saving}
                            aria-pressed={active}
                            className={`flex-1 h-8 rounded-lg text-sm font-medium transition-colors disabled:cursor-wait ${
                              active
                                ? 'bg-white text-on-surface shadow-[0_1px_2px_rgba(41,38,27,0.12)]'
                                : 'text-on-surface-variant hover:text-on-surface'
                            }`}
                          >
                            {label}
                          </button>
                        );
                      })}
                    </div>

                    {/* Partial: a Cash box and a UPI box. The amount is typed in either; the other takes the rest. */}
                    {paymentMethod === 'PARTIAL' && (['CASH', 'UPI'] as const).map((by) => {
                      const typedHere = splitBy === by;
                      const shown = typedHere ? receivedInput
                        : receivedInput.trim() === '' ? '' : (by === 'CASH' ? cashPart : upiPart).toFixed(2);
                      return (
                        <label key={by} className="flex items-center justify-between gap-3">
                          <span className={headCell}>{by === 'CASH' ? 'Cash' : 'UPI'}</span>
                          <span className="w-40 h-9 flex items-center gap-1 px-3 rounded-lg bg-white border border-outline-variant/60 focus-within:ring-2 focus-within:ring-primary/20">
                            <span className="text-xs text-outline">Rs.</span>
                            <input
                              type="text"
                              inputMode="decimal"
                              value={shown}
                              placeholder="0.00"
                              onChange={(e) => {
                                // Typed here: this box leads, the other takes the rest; never more than is to pay.
                                const v = e.target.value.replace(/[^0-9.]/g, '');
                                setSplitBy(by);
                                setReceivedInput(parseFloat(v) > outstanding ? outstanding.toFixed(2) : v);
                              }}
                              disabled={saving}
                              onFocus={(e) => e.target.select()}
                              aria-label={by === 'CASH' ? 'Paid in cash' : 'Paid by UPI'}
                              className="flex-1 min-w-0 text-right text-sm font-semibold text-on-surface outline-none bg-transparent tabular-nums"
                            />
                          </span>
                        </label>
                      );
                    })}

                    {/* Amount received — pay part now, the rest is kept as the customer's due */}
                    {paymentMethod !== 'LATER' && paymentMethod !== 'PARTIAL' && (
                      <label className="flex items-center justify-between gap-3">
                        <span className={headCell}>
                          {editingBill ? 'Collect now' : 'Received'}
                        </span>
                        <span className="w-40 h-9 flex items-center gap-1 px-3 rounded-lg bg-white border border-outline-variant/60 focus-within:ring-2 focus-within:ring-primary/20">
                          <span className="text-xs text-outline">Rs.</span>
                          <input
                            type="text"
                            inputMode="decimal"
                            value={receivedInput}
                            placeholder={outstanding.toFixed(2)}
                            onChange={(e) => setReceivedInput(e.target.value.replace(/[^0-9.]/g, ''))}
                            disabled={saving}
                            onFocus={(e) => e.target.select()}
                            aria-label="Amount received"
                            className="flex-1 min-w-0 text-right text-sm font-semibold text-on-surface outline-none bg-transparent tabular-nums"
                          />
                        </span>
                      </label>
                    )}
                  </>
                )}
              </div>

              {/* Extra charges (labour, hamali, freight…), up to 5: each a row with its note, its amount (the same box
                  as Received) and an ✕ that takes just that one off. None: only the "+ Add extra charge" link. */}
              <div className="pb-3 space-y-2" data-testid="billing-extra-charges">
                {charges.map((c) => (
                  <div key={c.id} className="flex items-center justify-between gap-3" data-testid="billing-extra-charge">
                    {editingCharges.has(c.id) ? (
                      <span className="flex-1 min-w-0 h-9 flex items-center gap-1 px-3 rounded-lg bg-white border border-outline-variant/60 focus-within:ring-2 focus-within:ring-primary/20">
                        <input
                          ref={(el) => {
                            if (el && focusChargeId.current === c.id) { focusChargeId.current = null; el.focus(); }
                          }}
                          value={c.note}
                          onChange={(e) => editCharge(c.id, { note: e.target.value.slice(0, 60) })}
                          onKeyDown={(e) => { if (e.key === 'Enter') { e.preventDefault(); endChargeNote(c.id, true); } }}
                        onBlur={() => endChargeNote(c.id, false)}
                          enterKeyHint="done"
                          disabled={saving}
                          maxLength={60}
                          placeholder="Extra charge"
                          aria-label="Extra charge note"
                          className="flex-1 min-w-0 text-sm font-semibold text-on-surface placeholder:text-outline placeholder:font-normal outline-none bg-transparent"
                        />
                      </span>
                    ) : (
                      // Its note as the row's label, like "Received": the pencil opens it again, the bin
                      // takes the charge off (after asking).
                      <span className="min-w-0 flex items-center gap-1">
                        <button
                          type="button"
                          onClick={() => startChargeNote(c.id)}
                          disabled={saving}
                          title="Change the note"
                          aria-label={`Change the note: ${c.note.trim() || 'Extra charge'}`}
                          className="min-w-0 inline-flex items-center gap-1.5 text-left"
                        >
                          <span className={`${headCell} truncate`}>{c.note.trim() || 'Extra charge'}</span>
                          <Pencil size={12} className="shrink-0 text-outline" />
                        </button>
                        <button
                          type="button"
                          onClick={() => void deleteCharge(c)}
                          disabled={saving}
                          title="Remove this charge"
                          aria-label={`Remove ${c.note.trim() || 'the extra charge'}`}
                          className="w-6 h-6 shrink-0 rounded-md grid place-items-center text-outline hover:text-red-600 hover:bg-red-50 transition-colors"
                        >
                          <Trash2 size={12} />
                        </button>
                      </span>
                    )}
                    <span className="w-40 h-9 shrink-0 flex items-center gap-1 px-3 rounded-lg bg-white border border-outline-variant/60 focus-within:ring-2 focus-within:ring-primary/20">
                      <span className="text-xs text-outline">Rs.</span>
                      <input
                        ref={(el) => {
                          if (el && focusAmountId.current === c.id) { focusAmountId.current = null; el.focus(); }
                        }}
                        value={c.amount}
                        onChange={(e) => {
                          // Rupees and paise only: at most 8 digits and 2 decimals, as the server takes.
                          const v = e.target.value.replace(/[^0-9.]/g, '');
                          if (/^\d{0,8}(\.\d{0,2})?$/.test(v)) editCharge(c.id, { amount: v });
                        }}
                        disabled={saving}
                        inputMode="decimal"
                        placeholder="0.00"
                        onFocus={(e) => e.target.select()}
                        aria-label="Extra charge amount"
                        className="flex-1 min-w-0 text-right text-sm font-semibold text-on-surface outline-none bg-transparent tabular-nums placeholder:text-outline placeholder:font-normal"
                      />
                    </span>
                  </div>
                ))}
                {charges.length < MAX_CHARGES && (
                  <button
                    type="button"
                    onClick={addCharge}
                    disabled={saving}
                    className="inline-flex items-center gap-1 text-xs font-semibold text-primary hover:underline disabled:opacity-55"
                    data-testid="billing-add-extra-charge"
                  >
                    <Plus size={12} />Add extra charge
                  </button>
                )}
              </div>

              {/* Grand total + what stays due */}
              <div className="py-3 border-t border-outline-variant/30 space-y-1">
                {cart.length > 0 && savedCharges.length > 0 && (
                  <div className="flex justify-between gap-3 text-sm">
                    <span className="text-on-surface-variant">Items</span>
                    <span className="font-semibold text-on-surface tabular-nums">Rs. {itemsTotal.toFixed(2)}</span>
                  </div>
                )}
                {keptDiscount > 0 && (
                  <div className="flex justify-between gap-3 text-sm">
                    <span className="text-on-surface-variant">Discount</span>
                    <span className="font-semibold text-on-surface tabular-nums">- Rs. {keptDiscount.toFixed(2)}</span>
                  </div>
                )}
                {cart.length > 0 && savedCharges.map((c, i) => (
                  <div key={i} className="flex justify-between gap-3 text-sm" data-testid="billing-extra-charge-total">
                    <span className="text-on-surface-variant truncate">{c.note || 'Extra charge'}</span>
                    <span className="font-semibold text-on-surface tabular-nums shrink-0">+ Rs. {c.amount.toFixed(2)}</span>
                  </div>
                ))}
                {cart.length > 0 && roundOff !== 0 && (
                  <div className="flex justify-between gap-3 text-sm" data-testid="billing-round-off">
                    <span className="text-on-surface-variant">Round off</span>
                    <span className="font-semibold text-on-surface tabular-nums">{roundOff > 0 ? '+' : '-'} Rs. {Math.abs(roundOff).toFixed(2)}</span>
                  </div>
                )}
                <div className="flex justify-between items-baseline gap-3">
                  <span className="text-sm font-semibold text-on-surface-variant">Grand Total</span>
                  <span className="text-xl font-bold text-primary tabular-nums">
                    Rs. {grandTotal.toFixed(2)}
                  </span>
                </div>
                {cart.length > 0 && dueAmount > 0 && (
                  <div className="flex justify-between gap-3 text-sm">
                    <span className="text-on-surface-variant">
                      {editingBill ? 'Due after update' : 'Due'}{selectedCustomer ? ` · added to ${selectedCustomer.name}` : ''}
                    </span>
                    <span className="font-semibold text-amber-700 tabular-nums whitespace-nowrap">Rs. {dueAmount.toFixed(2)}</span>
                  </div>
                )}
                {changeToReturn > 0 && (
                  <div className="flex justify-between gap-3 text-sm">
                    <span className="text-on-surface-variant">Return change</span>
                    <span className="font-semibold text-on-surface tabular-nums">Rs. {changeToReturn.toFixed(2)}</span>
                  </div>
                )}
              </div>

              {needsCustomer && (
                <div className="mb-3 text-[11px] font-medium text-red-600">
                  {editingBill && paymentMethod !== 'LATER'
                    ? `Enter the amount collected now, or select a customer to keep Rs. ${dueAmount.toFixed(2)} as due.`
                    : `Select a customer to keep Rs. ${dueAmount.toFixed(2)} as due.`}
                </div>
              )}
              {partialMissing && (
                <div className="mb-3 text-[11px] font-medium text-red-600">
                  Enter how much came in cash or by UPI.
                </div>
              )}
              {paidExceedsTotal && (
                <div className="mb-3 text-[11px] font-medium text-red-600">
                  Rs. {alreadyPaid.toFixed(2)} is already paid on this bill. Keep the total at or above that amount.
                </div>
              )}

              {customRefused && (
                <div className="mb-3 text-[11px] font-medium text-red-600" role="alert">
                  {NOT_IN_CATALOGUE}
                </div>
              )}
              {hasUnpricedCustom && (
                <div className="mb-3 text-[11px] font-medium text-red-600">
                  Set a price for the custom item(s) highlighted above before saving.
                </div>
              )}
              {badQty && (
                <div className="mb-3 text-[11px] font-medium text-red-600">
                  {badQty.name}: {qtyProblem(badQty.quantity)}.
                </div>
              )}
              {unpricedCatalog.length > 0 && (
                <div className="mb-3 text-[11px] font-medium text-red-600">
                  {canChangePrice
                    ? <>Set a price for {unpricedCatalog.map(item => item.name).join(', ')} before saving.</>
                    : <>No price set for {unpricedCatalog.map(item => item.name).join(', ')}: ask the Owner or a Manager.</>}
                </div>
              )}

              {voiceSettling && !saving && (
                <div className="mb-3 flex items-center gap-1.5 text-[11px] font-medium text-on-surface-variant" role="status">
                  <Loader2 size={12} className="shrink-0 animate-spin text-primary" />
                  Waiting for the voice result: the bill can be saved once what was said is in.
                </div>
              )}
              </div>
              {/* ✕ (closes the sheet; the bill stays) and Save / Update, always in view at the foot of the sheet. */}
              <div className="shrink-0 px-4 sm:px-5 pt-2 pb-4 flex gap-2 border-t border-outline-variant/30">
                <button
                  type="button"
                  onClick={closePayment}
                  disabled={saving}
                  aria-label="Close"
                  title="Close"
                  className="w-11 h-11 shrink-0 rounded-xl bg-white border border-outline-variant/60 text-on-surface-variant flex items-center justify-center hover:text-on-surface transition-colors disabled:opacity-55 disabled:cursor-not-allowed"
                  data-testid="billing-payment-close"
                >
                  <X size={16} />
                </button>
                <button
                  type="button"
                  onClick={handleSaveBill}
                  disabled={saveBlocked}
                  // Its name keeps "Save Bill" / "Update Bill" while it waits for voice.
                  aria-label={voiceSettling && !saving ? `${editingBill ? 'Update Bill' : 'Save Bill'}: waiting for voice…` : undefined}
                  className={`${primaryBtn} flex-1 h-11 ${saving ? 'disabled:cursor-wait' : ''}`}
                >
                  {saving || (voiceSettling && !saving)
                    ? <Loader2 size={16} className="animate-spin" />
                    : <Receipt size={16} />}
                  {saving ? 'Saving…' : voiceSettling ? 'Waiting for voice…' : editingBill ? 'Update Bill' : 'Save Bill'}
                </button>
              </div>
            </div>
          </>
        )}
      </div>

      {/* Outside the bill panel: on phones that panel is hidden while its sheet is closed. */}
      <CustomerPickerModal
        open={customerPickerOpen}
        selectedId={selectedCustomer?.id ?? null}
        onSelect={setSelectedCustomer}
        onClose={() => setCustomerPickerOpen(false)}
        allowAdd
      />
      {confirmDialog}
      {savedBill && (
        <PrintBillDialog bill={savedBill} title="Bill saved" share onClose={() => setSavedBill(null)} />
      )}
    </div>
  );
}

/**
 * The product grid while its first products load (the rest of the page is already usable):
 * the same responsive grid and card anatomy (badge, thumb, name, price), so the cards drop in
 * without reflow.
 */
function ProductGridSkeleton({ byOwnWidth }: { byOwnWidth: boolean }) {
  return (
    <div className={productGridClass(byOwnWidth)}>
      {Array.from({ length: 12 }).map((_, i) => (
        <div
          key={i}
          className="bg-white rounded-2xl overflow-hidden"
          style={{
            boxShadow:
              '0 16px 32px -8px rgba(41, 38, 27, 0.22), 0 6px 14px -4px rgba(41, 38, 27, 0.14), 0 2px 4px rgba(41, 38, 27, 0.06)',
          }}
        >
          <div className="relative p-4 pb-2">
            <div className="sk absolute top-3 left-3 h-4 w-20 rounded-md" />
            <div className="w-full h-28 flex items-center justify-center mt-4">
              <div className="sk w-16 h-16 rounded-xl" />
            </div>
          </div>
          <div className="px-4 pb-4">
            <div className="sk h-4 w-3/4" />
            <div className="sk h-4 w-24 mt-1" />
          </div>
        </div>
      ))}
    </div>
  );
}
