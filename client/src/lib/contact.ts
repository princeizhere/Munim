/**
 * WhatsApp support link for existing customers (sign-in help, a paused firm).
 * New businesses use the landing page's Contact us form instead; there's no
 * self sign-up.
 * TODO before launch: set the WhatsApp number (country code, digits only).
 */
export const WHATSAPP_NUMBER = '917898229856';

const wa = (message: string) => `https://wa.me/${WHATSAPP_NUMBER}?text=${encodeURIComponent(message)}`;

/** Existing users who can't sign in (no self-serve password reset yet). */
export const SUPPORT_HREF = wa('Hi! I need help signing in to Munim. My login email: ');

/** An owner whose account is on hold (a firm Munim paused or removed). */
export const onHoldHref = (email?: string) => wa(`Hi! My Munim account is on hold. My login email: ${email ?? ''}`);
