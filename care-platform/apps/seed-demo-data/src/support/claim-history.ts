import type {
  FhirIdentifier,
  FhirResource,
  SeedMemberCoverage,
} from './api-client';
import { daysAfter } from './date-helpers';

const CARIN = 'http://hl7.org/fhir/us/carin-bb';
const OUTPATIENT_PROFILE =
  CARIN +
  '/StructureDefinition/C4BB-ExplanationOfBenefit-Outpatient-Institutional|2.2.0';
const CLAIM_ID_SYSTEM =
  'http://praxishealthplan.example/fhir/identifier/synthea-claim-history';
const ADJUDICATION = 'http://terminology.hl7.org/CodeSystem/adjudication';

interface Reference {
  reference: string;
}

interface Money {
  value: number;
  currency: string;
}

interface Concept {
  coding: { system: string; code: string; display?: string }[];
  text?: string;
}

interface SourceClaim extends FhirResource {
  resourceType: 'Claim';
  id: string;
  use: string;
  type: Concept;
  patient: Reference;
  billablePeriod: { start: string; end: string };
  total: Money;
}

interface SourceEob extends FhirResource {
  resourceType: 'ExplanationOfBenefit';
  use: string;
  status: string;
  patient: Reference;
  claim: Reference;
  created: string;
  outcome: string;
  diagnosis: { diagnosisReference: Reference }[];
  payment: { amount: Money };
  item: { sequence: number; productOrService: Concept; net?: Money }[];
}

interface SourceCondition extends FhirResource {
  resourceType: 'Condition';
  code: Concept;
}

interface SourceBundle {
  entry: {
    fullUrl: string;
    resource: SourceClaim | SourceEob | SourceCondition;
  }[];
}

interface ClaimHistoryEob extends FhirResource {
  resourceType: 'ExplanationOfBenefit';
  identifier: [FhirIdentifier & { type: Concept }];
}

const OUTPATIENT_DIAGNOSES: Readonly<Record<string, string>> = {
  '263102004': 'S62.109A',
  '16114001': 'S82.899A',
  '263172003': 'S02.609A',
  '241929008': 'T78.40XA',
  '283371005': 'S51.819A',
};

const concept = (system: string, code: string): Concept => ({
  coding: [{ system, code }],
});

export function remapClaimHistory(
  source: SourceBundle,
  member: SeedMemberCoverage,
  serviceDaysAfterEnrollment: number,
): ClaimHistoryEob {
  const eob = source.entry
    .map(({ resource }) => resource)
    .find((resource) => resource.resourceType === 'ExplanationOfBenefit');
  const claim = source.entry.find(
    ({ fullUrl }) => fullUrl === eob?.claim.reference,
  )?.resource;
  if (
    claim?.resourceType !== 'Claim' ||
    claim.use !== 'claim' ||
    eob?.use !== 'claim' ||
    claim.patient.reference !== eob.patient.reference
  ) {
    throw new Error(
      'Synthea claim history requires a matching Claim and ExplanationOfBenefit',
    );
  }

  const diagnosis = source.entry.find(
    ({ fullUrl }) => fullUrl === eob.diagnosis[0]?.diagnosisReference.reference,
  )?.resource;
  const snomed =
    diagnosis?.resourceType === 'Condition'
      ? diagnosis.code.coding.find(
          ({ system }) => system === 'http://snomed.info/sct',
        )
      : undefined;
  const icd = snomed && OUTPATIENT_DIAGNOSES[snomed.code];
  if (!icd)
    throw new Error('Synthea claim history requires a mapped diagnosis');

  const serviceDate = daysAfter(member.periodStart, serviceDaysAfterEnrollment);
  const shift =
    Date.parse(serviceDate) -
    Date.parse(claim.billablePeriod.start.slice(0, 10));
  const shifted = (date: string) =>
    daysAfter(date.slice(0, 10), shift / 86_400_000) + date.slice(10);
  const created = shifted(eob.created);
  const paid = {
    currency: eob.payment.amount.currency,
    value: Math.round(eob.payment.amount.value * 100) / 100,
  };

  return {
    resourceType: 'ExplanationOfBenefit',
    meta: { profile: [OUTPATIENT_PROFILE], lastUpdated: created },
    identifier: [
      {
        type: concept(CARIN + '/CodeSystem/C4BBIdentifierType', 'uc'),
        system: CLAIM_ID_SYSTEM,
        value: member.memberId + '-' + claim.id,
      },
    ],
    status: eob.status,
    use: eob.use,
    type: {
      ...claim.type,
      coding: claim.type.coding.map((coding) => ({
        ...coding,
        version: '1.0.1',
      })),
    },
    subType: concept(
      CARIN + '/CodeSystem/C4BBInstitutionalClaimSubType',
      'outpatient',
    ),
    patient: member.beneficiary,
    billablePeriod: {
      start: shifted(claim.billablePeriod.start),
      end: shifted(claim.billablePeriod.end),
    },
    created,
    insurer: member.payor,
    provider: { reference: 'Organization/praxis-clinic' },
    outcome: eob.outcome,
    diagnosis: [
      {
        sequence: 1,
        diagnosisCodeableConcept: concept(
          'http://hl7.org/fhir/sid/icd-10-cm',
          icd,
        ),
        type: [
          concept(
            'http://terminology.hl7.org/CodeSystem/ex-diagnosistype',
            'principal',
          ),
        ],
      },
    ],
    insurance: [
      { focal: true, coverage: { reference: `Coverage/${member.coverageId}` } },
    ],
    item: eob.item.map(({ sequence, productOrService, net }) => ({
      sequence,
      // Synthea exports clinical codes for these services without a billing procedure code.
      productOrService: {
        ...concept(
          'http://terminology.hl7.org/CodeSystem/data-absent-reason',
          'not-applicable',
        ),
        text: productOrService.text ?? productOrService.coding[0]?.display,
      },
      servicedDate: serviceDate,
      ...(net && { net }),
    })),
    adjudication: [
      {
        category: concept(
          CARIN + '/CodeSystem/C4BBAdjudicationDiscriminator',
          'benefitpaymentstatus',
        ),
        reason: concept(
          CARIN + '/CodeSystem/C4BBPayerAdjudicationStatus',
          'other',
        ),
      },
      {
        category: concept(ADJUDICATION, 'submitted'),
        amount: claim.total,
      },
    ],
    total: [
      { category: concept(ADJUDICATION, 'submitted'), amount: claim.total },
      {
        category: concept(
          CARIN + '/CodeSystem/C4BBAdjudication',
          'paidtoprovider',
        ),
        amount: paid,
      },
    ],
    payment: {
      type: concept(CARIN + '/CodeSystem/C4BBPayerAdjudicationStatus', 'paid'),
      amount: paid,
    },
  };
}
