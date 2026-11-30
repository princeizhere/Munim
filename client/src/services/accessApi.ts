import api from './api';
import type { LinkCheck, User } from '../types';

/** What sign-up sends: the owner's details and their first shop's. */
export interface SignUpForm {
  name: string;
  email: string;
  phone?: string;
  password: string;
  shopName: string;
  address?: string;
}

export const accessApi = {
  /** Sign up (anyone, no approval): makes the account and the shop, and signs in (201, the profile). */
  signUp: (data: SignUpForm) => api.post<User>('/auth/signup', data),

  /** One-time password links (staff invite or reset). The token goes in the body, never in a URL. */
  checkLink: (token: string) => api.post<LinkCheck>('/auth/set-password/check', { token }),
  setPassword: (token: string, password: string) => api.post<User>('/auth/set-password', { token, password }),
};
