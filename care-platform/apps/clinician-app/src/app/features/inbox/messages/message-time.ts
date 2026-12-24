import { formatDate } from '@angular/common';

export function listTime(iso: string | null): string {
  if (!iso) return '';
  const sameDay = new Date(iso).toDateString() === new Date().toDateString();
  return formatDate(iso, sameDay ? 'h:mm a' : 'MMM d', 'en-US');
}
