import api from './api';

/**
 * WhatsApp bills from the firm's own number (Meta's WhatsApp Cloud API, Munim as a Tech Provider).
 * Settings → WhatsApp is the Owner's; a bill's WhatsApp is everyone's who can see the bill.
 */

export interface WhatsAppConnection {
  /** LIVE: the firm's own number. TEST: Meta's test number. */
  mode: 'LIVE' | 'TEST';
  status: 'CONNECTED' | 'NEEDS_RECONNECT';
  displayNumber: string | null;
  verifiedName: string | null;
  /** GREEN, YELLOW, RED or UNKNOWN. */
  qualityRating: string | null;
  numberStatus: string | null;
  nameStatus: string | null;
  /** Meta's messaging limit in words ("250 customers a day"). */
  limit: string | null;
  /** Past the unverified 250 a day. */
  verified: boolean;
  /** The number stays on the WhatsApp Business app too. */
  coexistence: boolean;
  templateName: string | null;
  /** APPROVED, FLAGGED (still sendable), PENDING, REJECTED, PAUSED, DISABLED, NOT_CREATED... */
  templateStatus: string | null;
  /** UTILITY, or MARKETING when Meta decided so. */
  templateCategory: string | null;
  templateReason: string | null;
  qrLink: string | null;
  /** data: URL of the QR code PNG. */
  qrImage: string | null;
  autoSend: boolean;
  pausedUntil: string | null;
  pausedReason: string | null;
  problem: string | null;
  connectedAt: string | null;
  connectedByName: string | null;
  /** The two-step verification PIN Munim set (own number only). */
  pin: string | null;
}

export interface WhatsAppUsage {
  freeForm: number;
  template: number;
  failed: number;
  delivered: number;
  charged: number;
  /** Free-form messages from this number this month (Meta's first 1,000 a month are free). */
  freeFormOnNumber: number;
}

export interface WhatsAppView {
  available: boolean;
  liveAvailable: boolean;
  testAvailable: boolean;
  /** Meta's test number is taken: "another firm" for an owner, the firm's name in the admin console. */
  testUsedBy: string | null;
  webhooks: boolean;
  signup: { appId: string; configId: string; graphVersion: string; solutionId: string | null } | null;
  connection: WhatsAppConnection | null;
  usage: WhatsAppUsage;
}

export interface WhatsAppMessage {
  id: number;
  kind: 'DOCUMENT' | 'TEMPLATE' | null;
  trigger: 'SAVE' | 'REPLY' | 'MANUAL';
  auto: boolean;
  status: 'QUEUED' | 'SENDING' | 'SENT' | 'DELIVERED' | 'READ' | 'FAILED';
  to: string | null;
  error: string | null;
  errorCode: number | null;
  createdAt: string;
  sentAt: string | null;
  deliveredAt: string | null;
  readAt: string | null;
  failedAt: string | null;
  nextAttemptAt: string | null;
  by: string | null;
  pricingType: string | null;
}

export interface BillWhatsApp {
  state: 'NOT_SET_UP' | 'NOT_CONNECTED' | 'CONNECTED' | 'NEEDS_RECONNECT';
  test: boolean;
  canSend: boolean;
  cannotSend: string | null;
  /** The customer replied STOP: nothing goes to them from the firm's number until they reply START. */
  stopped: boolean;
  to: string | null;
  windowOpen: boolean;
  autoSend: boolean;
  /** Newest first. */
  messages: WhatsAppMessage[];
}

export interface ConnectRequest {
  code: string;
  wabaId?: string | null;
  phoneNumberId?: string | null;
  businessId?: string | null;
  coexistence: boolean;
  pin?: string | null;
}

export const whatsappApi = {
  /** `check`: read the number's and the template's status from Meta first. */
  get: (check = false) => api.get<WhatsAppView>('/whatsapp', { params: check ? { check: true } : {} }),
  connect: (data: ConnectRequest) => api.post<WhatsAppView>('/whatsapp/connect', data, { timeout: 90000 }),
  connectTest: () => api.post<WhatsAppView>('/whatsapp/connect-test', {}, { timeout: 60000 }),
  disconnect: () => api.delete<WhatsAppView>('/whatsapp/connection'),
  setAutoSend: (autoSend: boolean) => api.put<WhatsAppView>('/whatsapp/settings', { autoSend }),
  retryTemplate: () => api.post<WhatsAppView>('/whatsapp/template', {}, { timeout: 60000 }),

  /** A bill's WhatsApp from the firm's number. */
  bill: (billId: number, signal?: AbortSignal) => api.get<BillWhatsApp>(`/bills/${billId}/whatsapp`, { signal }),
  /** Send (again) from the firm's number now. */
  send: (billId: number) => api.post<BillWhatsApp>(`/bills/${billId}/whatsapp/deliver`, {}, { timeout: 60000 }),
};

/** "Sent · Delivered · Read", for a message's status. */
export const WHATSAPP_STATUS_LABEL: Record<WhatsAppMessage['status'], string> = {
  QUEUED: 'Waiting to send',
  SENDING: 'Sending',
  SENT: 'Sent',
  DELIVERED: 'Delivered',
  READ: 'Read',
  FAILED: 'Failed',
};

export function templateLabel(status: string | null): string {
  switch (status) {
    case 'APPROVED': return 'Approved';
    case 'FLAGGED': return "Approved, but flagged by Meta for customers' feedback (it can still be sent)";
    case 'PENDING':
    case 'IN_APPEAL': return "Waiting for Meta's approval (usually minutes, at most 24 hours)";
    case 'REJECTED': return 'Rejected by Meta';
    case 'PAUSED': return 'Paused by WhatsApp for a few hours';
    case 'DISABLED': return 'Switched off by WhatsApp';
    case 'NOT_CREATED': return 'Not made yet';
    case null:
    case undefined: return 'Not made yet';
    default: return 'Checking with Meta';
  }
}
