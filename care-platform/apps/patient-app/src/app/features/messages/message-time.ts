import { formatDate } from '@angular/common';

export function messageTime(
  iso: string | null,
  todayFormat: string,
  otherDayFormat: string,
): string {
  if (!iso) return '';
  const sameDay = new Date(iso).toDateString() === new Date().toDateString();
  return formatDate(iso, sameDay ? todayFormat : otherDayFormat, 'en-US');
}
