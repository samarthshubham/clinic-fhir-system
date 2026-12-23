import { age, nextPatientDetails } from './next-patient';

const none = { patient: null, snapshot: null, timeline: null, orders: null };

describe('next patient', () => {
  it('should count whole years only', () => {
    const today = new Date(2026, 11, 23);

    expect(age('1992-07-28', today)).toBe(34);
    expect(age('1992-12-23', today)).toBe(34);
    expect(age('1992-12-24', today)).toBe(33);
    expect(age('1992-11-30', today)).toBe(34);
  });

  it('should say when details are missing', () => {
    const details = nextPatientDetails('p1', none, new Date());

    expect(details).toEqual({
      about: '',
      bloodPressure: null,
      lastNote: null,
      pending: [],
      failed: true,
    });
  });
});
