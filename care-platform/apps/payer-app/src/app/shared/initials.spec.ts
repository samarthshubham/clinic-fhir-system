import { initials } from './initials';

describe('initials', () => {
  it('takes the first letter of the first two words', () => {
    expect(initials('  priya  nair ')).toBe('PN');
    expect(initials('Aisha Patel, MD')).toBe('AP');
    expect(initials(null)).toBe('');
  });
});
