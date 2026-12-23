import { addDays, fromIsoDay, mondayOf, toIsoDay } from './schedule-dates';

describe('schedule dates', () => {
  it('should keep the local day just after midnight', () => {
    expect(toIsoDay(new Date(2026, 11, 23, 0, 15))).toBe('2026-12-23');
    expect(toIsoDay(fromIsoDay('2026-12-23'))).toBe('2026-12-23');
  });

  it('should move across month and year ends', () => {
    expect(addDays('2026-12-31', 1)).toBe('2027-01-01');
    expect(addDays('2026-03-01', -1)).toBe('2026-02-28');
  });

  it('should find the Monday of any day, including a Sunday', () => {
    expect(mondayOf('2026-12-21')).toBe('2026-12-21');
    expect(mondayOf('2026-12-23')).toBe('2026-12-21');
    expect(mondayOf('2026-12-27')).toBe('2026-12-21');
  });
});
