import { formatDate } from '@angular/common';

export function toIsoDay(date: Date): string {
  return formatDate(date, 'yyyy-MM-dd', 'en-US');
}

export function fromIsoDay(day: string): Date {
  const [year, month, date] = day.split('-').map(Number);
  return new Date(year, month - 1, date);
}

export function addDays(day: string, count: number): string {
  const date = fromIsoDay(day);
  date.setDate(date.getDate() + count);
  return toIsoDay(date);
}

export function mondayOf(day: string): string {
  return addDays(day, -((fromIsoDay(day).getDay() + 6) % 7));
}
