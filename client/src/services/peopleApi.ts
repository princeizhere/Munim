import api from './api';
import type { FirmAssignment, Person, StaffRoleInfo, StaffRoles } from '../types';
import type { RecordHistory } from './activityApi';

/** Everyone who works for the owner, across all their firms. */
export const peopleApi = {
  list: () => api.get<Person[]>('/people'),
  /** Who added the person, who changed them last, and every change to them, across your firms. */
  getHistory: (id: number) => api.get<RecordHistory>(`/people/${id}/history`),
  create: (data: { name: string; email: string; password: string; phone?: string; firms: FirmAssignment[] }) =>
    api.post<Person>('/people', data),
  /** The full list of firms the person may open (empty = none). */
  setFirms: (id: number, firms: FirmAssignment[]) => api.put<Person>(`/people/${id}/firms`, { firms }),
  setActive: (id: number, active: boolean) => api.patch<Person>(`/people/${id}/status`, { active }),
  setPassword: (id: number, password: string) => api.patch<void>(`/people/${id}/password`, { password }),
  removePhoto: (id: number) => api.delete<void>(`/people/${id}/avatar`),
  /** Deletes the staff member: out of every firm and off the list (their past records stay). */
  remove: (id: number) => api.delete<void>(`/people/${id}`),
  /** The owner's own roles, what the built-in ones may do, and the firms you give roles in. */
  roles: () => api.get<StaffRoles>('/people/roles'),
  createRole: (data: { name: string; permissions: string[]; ownerId?: number }) =>
    api.post<StaffRoleInfo>('/people/roles', data),
  updateRole: (id: number, data: { name: string; permissions: string[] }) =>
    api.put<StaffRoleInfo>(`/people/roles/${id}`, data),
  /** Refused while someone has the role. */
  deleteRole: (id: number) => api.delete<void>(`/people/roles/${id}`),
};
