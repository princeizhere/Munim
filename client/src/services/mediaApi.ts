import api from './api';
import type { User } from '../types';

// The shared client defaults to JSON; uploads must go as multipart (same as bulk import).
const multipart = { headers: { 'Content-Type': 'multipart/form-data' } };

const form = (file: File) => {
  const fd = new FormData();
  fd.append('file', file);
  return fd;
};

/** Profile photo (yourself) and shop logo (Owner). Each call returns the refreshed profile. */
export const mediaApi = {
  uploadAvatar: (file: File) => api.post<User>('/media/avatar', form(file), multipart),
  removeAvatar: () => api.delete<User>('/media/avatar'),
  uploadShopLogo: (file: File) => api.post<User>('/media/shop-logo', form(file), multipart),
  removeShopLogo: () => api.delete<User>('/media/shop-logo'),
};
