export const CARE_TEAM = 'Care team';

export function initialsOf(name: string): string {
  return name
    .split(/\s+/)
    .filter((part) => part && !part.endsWith('.'))
    .slice(0, 2)
    .map((part) => part[0])
    .join('')
    .toUpperCase();
}
