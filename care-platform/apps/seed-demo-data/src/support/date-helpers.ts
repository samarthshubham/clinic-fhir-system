export const anchor = new Date();
export const daysAgo = (n: number): string =>
  new Date(anchor.getTime() - n * 86_400_000).toISOString().split('T')[0];
export const daysAhead = (n: number): string =>
  new Date(anchor.getTime() + n * 86_400_000).toISOString().split('T')[0];

export const localDay = (date: Date = anchor): string => {
  const two = (value: number) => String(value).padStart(2, '0');
  return `${date.getFullYear()}-${two(date.getMonth() + 1)}-${two(date.getDate())}`;
};

export const daysAfter = (date: string, n: number): string =>
  new Date(Date.parse(date) + n * 86_400_000).toISOString().split('T')[0];
