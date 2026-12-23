import { serviceCodeLabel } from './service-code';

describe('serviceCodeLabel', () => {
  it('names the known code systems and otherwise shows the code alone', () => {
    expect(serviceCodeLabel('http://www.ama-assn.org/go/cpt', '93015')).toBe(
      'CPT 93015',
    );
    expect(serviceCodeLabel('urn:other', 'X1')).toBe('X1');
    expect(serviceCodeLabel(null, 'X1')).toBe('X1');
    expect(serviceCodeLabel('http://loinc.org', null)).toBe('');
  });
});
