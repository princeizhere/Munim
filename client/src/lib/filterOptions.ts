import type { Customer } from '../types';
import type { FilterOption } from '../components/MultiFilter';
import { customerApi } from '../services/customerApi';
import { formatPhone } from './phone';

/** The most customers a filter's search shows; typing more narrows it (as the customer picker). */
const PICK_SIZE = 30;

/** A customer as a filter's choice: their name, with their city and phone under it. */
export const customerOption = (c: Pick<Customer, 'id' | 'name' | 'city' | 'phone'>): FilterOption => ({
  value: String(c.id),
  label: c.name,
  sub: [c.city?.trim(), c.phone ? formatPhone(c.phone) : null].filter(Boolean).join(' · ') || undefined,
});

/**
 * A Customer filter's choices, searched on the server (a firm can have thousands): the most recently
 * billed before anything is typed, then the customers the text finds.
 */
export const searchCustomerOptions = async (text: string, signal: AbortSignal): Promise<FilterOption[]> => {
  const rows = text
    ? (await customerApi.list(0, PICK_SIZE, { q: text }, signal)).data.content
    : (await customerApi.recent(PICK_SIZE, signal)).data;
  return rows.map(customerOption);
};
