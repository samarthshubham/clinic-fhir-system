import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { remapClaimHistory } from '../src/support/claim-history';
import { repoPath } from '../src/support/repo-paths';

const member = {
  memberId: 'PHP-10008',
  coverageId: '9423',
  beneficiary: { reference: 'Patient/85913' },
  payor: { reference: 'Organization/7248' },
  periodStart: '2025-10-07',
};

function source(index = 1): Parameters<typeof remapClaimHistory>[0] {
  const file = `outpatient-${index.toString().padStart(2, '0')}.json`;
  return JSON.parse(
    readFileSync(repoPath('clinic-api/seed-data/claims-history', file), 'utf8'),
  );
}

describe('remapClaimHistory', () => {
  it('links all eight Synthea pairs to the assigned payer member and preserves the claims data', () => {
    const identifiers = new Set<string>();
    for (let index = 1; index <= 8; index++) {
      const input = source(index);
      const [claim, eob] = input.entry;
      const memberId = `PHP-1000${index}`;
      const payerMember = { ...member, memberId };
      const output = remapClaimHistory(input, payerMember, 60);

      expect(output).toMatchObject({
        resourceType: 'ExplanationOfBenefit',
        meta: {
          profile: [
            'http://hl7.org/fhir/us/carin-bb/StructureDefinition/C4BB-ExplanationOfBenefit-Outpatient-Institutional|2.2.0',
          ],
        },
        use: 'claim',
        patient: member.beneficiary,
        insurer: member.payor,
        insurance: [{ focal: true, coverage: { reference: 'Coverage/9423' } }],
        type: {
          coding: [
            {
              system: 'http://terminology.hl7.org/CodeSystem/claim-type',
              code: 'institutional',
              version: '1.0.1',
            },
          ],
        },
        outcome: eob.resource['outcome'],
        adjudication: [
          expect.objectContaining({
            reason: {
              coding: [
                {
                  system:
                    'http://hl7.org/fhir/us/carin-bb/CodeSystem/C4BBPayerAdjudicationStatus',
                  code: 'other',
                },
              ],
            },
          }),
          expect.objectContaining({ amount: claim.resource['total'] }),
        ],
        item: expect.arrayContaining([
          expect.objectContaining({
            servicedDate: '2025-12-06',
            productOrService: {
              coding: [
                {
                  system:
                    'http://terminology.hl7.org/CodeSystem/data-absent-reason',
                  code: 'not-applicable',
                },
              ],
              text: expect.any(String),
            },
          }),
        ]),
      });
      expect(output['created']).toBe(
        (output['billablePeriod'] as { end: string }).end,
      );
      expect(output['billablePeriod']).toMatchObject({
        start: expect.stringMatching(/^2025-12-06T/),
      });
      expect(output.identifier[0].value).toBe(
        `${memberId}-${claim.resource['id']}`,
      );
      expect(JSON.stringify(output)).not.toContain('urn:uuid:');
      expect(remapClaimHistory(input, payerMember, 60)).toEqual(output);
      expect(remapClaimHistory(input, payerMember, 80).identifier).toEqual(
        output.identifier,
      );
      identifiers.add(output.identifier[0].value);
    }
    expect(identifiers.size).toBe(8);
  });

  it('rounds Synthea payment to cents and includes the mapped principal diagnosis', () => {
    const output = remapClaimHistory(source(2), member, 30);
    expect(output).toMatchObject({
      payment: { amount: { currency: 'USD', value: 13796.46 } },
      diagnosis: [
        {
          diagnosisCodeableConcept: {
            coding: [
              {
                system: 'http://hl7.org/fhir/sid/icd-10-cm',
                code: 'S62.109A',
              },
            ],
          },
        },
      ],
    });
  });

  it('rejects an EOB with no matching Claim or a mismatched patient', () => {
    const input = source();
    const claim = input.entry.find(
      ({ resource }) => resource.resourceType === 'Claim',
    );
    if (!claim) throw new Error('Expected Synthea Claim in fixture');
    expect(() =>
      remapClaimHistory({ entry: input.entry.slice(1) }, member, 30),
    ).toThrow('matching Claim');
    claim.resource['patient'] = { reference: 'Patient/other' };
    expect(() => remapClaimHistory(input, member, 30)).toThrow(
      'matching Claim',
    );
  });

  it('rejects a diagnosis that cannot be mapped to the CARIN binding', () => {
    const input = source();
    expect(() =>
      remapClaimHistory({ entry: input.entry.slice(0, 2) }, member, 30),
    ).toThrow('mapped diagnosis');
  });
});
