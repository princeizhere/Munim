export const PHONE_LENGTH = 10;

/**
 * Keeps only digits, up to 10. Used on every change, so typing letters and
 * pasting "+91 98260-12345" both end up as "9826012345".
 */
export function toPhoneDigits(value: string): string {
  let digits = value.replace(/\D/g, '');
  // A pasted number with the country code (+91 / 091) keeps its last 10 digits.
  if (digits.length > PHONE_LENGTH && (digits.startsWith('91') || digits.startsWith('091'))) {
    digits = digits.slice(-PHONE_LENGTH);
  }
  return digits.slice(0, PHONE_LENGTH);
}

/** A tel: link for a stored phone number. */
export const telHref = (p: string) => `tel:${p.replace(/[^\d+]/g, '')}`;

/** The number for a wa.me link: an Indian 10-digit mobile gets 91 in front. */
export function waNumber(p: string): string {
  const d = p.replace(/\D/g, '');
  return d.length === 10 ? `91${d}` : d;
}

/** 9826012345 → "98260 12345"; anything else as stored. */
export const formatPhone = (p: string) => (/^\d{10}$/.test(p) ? `${p.slice(0, 5)} ${p.slice(5)}` : p);
