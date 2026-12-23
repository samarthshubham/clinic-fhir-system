import { Then, When } from '@cucumber/cucumber';
import { readFileSync } from 'node:fs';
import { apiClient, FhirIdentifier, FhirResource } from '../support/api-client';
import { daysAgo } from '../support/date-helpers';
import { repoPath } from '../support/repo-paths';
import { SeedWorld } from '../support/world';

const PAS = 'http://hl7.org/fhir/us/davinci-pas/StructureDefinition/';

interface Coding {
  system: string;
  code: string;
}

interface Extension {
  url: string;
  extension?: Extension[];
  valueCodeableConcept?: { coding?: Coding[] };
}

interface PasDecision extends FhirResource {
  item?: { adjudication: { extension?: Extension[] }[] }[];
}

When(
  'the seed submits the PAS fixture {string} {int} days ago',
  { timeout: 90_000 },
  async function (this: SeedWorld, fixture: string, age: number) {
    await submitFixture(this, fixture, age, isPended);
  },
);

When(
  'the seed submits the PAS fixture {string} for an automatic approval',
  { timeout: 90_000 },
  async function (this: SeedWorld, fixture: string) {
    await submitFixture(this, fixture, 0, isApproved);
  },
);

async function submitFixture(
  world: SeedWorld,
  fixture: string,
  age: number,
  stillWanted: (decision: FhirResource) => boolean | undefined,
) {
  if (!world.payerApiToken) throw new Error('Missing payer API token');
  const submission = JSON.parse(
    readFileSync(repoPath('fixtures/davinci/pas', fixture), 'utf8'),
  ) as FhirResource & {
    entry: { resource: FhirResource & { identifier?: FhirIdentifier[] } }[];
  };
  const claim = submission.entry[0].resource;
  const identifier = claim.identifier?.[0];
  if (!identifier)
    throw new Error('PAS fixture is missing the Claim identifier');
  const existing = await apiClient.findPriorAuthDecision(identifier);
  if (existing && stillWanted(existing)) {
    world.pasDecision = existing;
    return;
  }
  if (existing) await apiClient.discardPriorAuthDecision(existing);

  const created = `${daysAgo(age)}T00:00:00Z`;
  claim['created'] = created;
  submission['timestamp'] = created;
  const response = await apiClient.submitPriorAuth(
    world.payerApiToken,
    submission,
  );
  world.pasDecision = (
    response as FhirResource & { entry: { resource: PasDecision }[] }
  ).entry[0].resource;
}

function isPended(decision: FhirResource | null) {
  return hasReviewAction(decision, 'A4');
}

function isApproved(decision: FhirResource | null) {
  return hasReviewAction(decision, 'A1');
}

function hasReviewAction(decision: FhirResource | null, reviewCode: string) {
  const response = decision as PasDecision | null;
  return (
    response?.resourceType === 'ClaimResponse' &&
    response.item?.some((item) =>
      item.adjudication.some((adjudication) =>
        adjudication.extension?.some(
          (action) =>
            action.url === PAS + 'extension-reviewAction' &&
            action.extension?.some(
              (code) =>
                code.url === PAS + 'extension-reviewActionCode' &&
                code.valueCodeableConcept?.coding?.some(
                  (coding) =>
                    coding.system === 'https://codesystem.x12.org/005010/306' &&
                    coding.code === reviewCode,
                ),
            ),
        ),
      ),
    )
  );
}

Then(
  'the authorization response has an approved review action',
  function (this: SeedWorld) {
    if (!isApproved(this.pasDecision))
      throw new Error('Expected an approved PAS ClaimResponse');
  },
);

Then(
  'the authorization response has a pended review action',
  function (this: SeedWorld) {
    if (!isPended(this.pasDecision))
      throw new Error('Expected a pended PAS ClaimResponse');
  },
);

const CPT = 'http://www.ama-assn.org/go/cpt';
const DECISION_DEADLINE =
  'http://praxishealthplan.example/fhir/StructureDefinition/decision-deadline';
const EXPEDITED_DECISION_MS = 72 * 3_600_000;
const STANDARD_DECISION_MS = 7 * 86_400_000;
const EXPEDITED_PRIORITIES = ['stat', 'asap', 'urgent'];

interface ClinicRecord extends FhirResource {
  id: string;
  timestamp?: string;
  entry: {
    resource: {
      entry?: {
        resource: {
          patient?: { reference?: string };
          related?: { reference: { value: string } }[];
        };
      }[];
    };
  }[];
}

interface PayerClaim extends FhirResource {
  id: string;
  patient?: { reference?: string };
  created?: string;
  extension?: { url: string; valueDateTime?: string }[];
}

function claimOf(record: ClinicRecord) {
  return record.entry[0]?.resource.entry?.[0]?.resource;
}

When(
  "the clinic submits the patient's order with CPT code {string} for prior authorization {int} days ago",
  { timeout: 120_000 },
  async function (this: SeedWorld, code: string, age: number) {
    const patientId = this.currentPatientId;
    if (!patientId) throw new Error('No currentPatientId');
    const order = (await apiClient.activeServiceRequests(patientId)).find(
      (request) => request.code === code,
    );
    if (!order) throw new Error(`No active order with CPT code ${code}`);
    const claimId = `PX-PA-${order.id}`;

    const records =
      (await apiClient.clinicPriorAuthRecords()) as ClinicRecord[];
    for (const stale of records.filter((record) => {
      const claim = claimOf(record);
      return (
        claim?.patient?.reference?.endsWith(`Patient/${patientId}`) &&
        claim.related?.[0]?.reference.value !== claimId
      );
    })) {
      const staleClaimId = claimOf(stale)?.related?.[0]?.reference.value;
      if (staleClaimId) {
        for (const claim of await apiClient.payerClaims(staleClaimId)) {
          await apiClient.deleteWithReferences(
            'payer',
            `Claim/${(claim as PayerClaim).id}`,
          );
        }
      }
      await apiClient.deleteWithReferences('provider', `Bundle/${stale.id}`);
    }

    const result = await apiClient.submitClinicPriorAuth({
      orderId: order.id,
      service: { system: CPT, code },
      placeOfService: '11',
      serviceCategory: '1',
    });
    if (result.status !== 'PENDED')
      throw new Error(`Expected a pended request, got ${result.status}`);

    const submitted = new Date(Date.now() - age * 86_400_000);
    const record = (
      (await apiClient.clinicPriorAuthRecords()) as ClinicRecord[]
    ).find(
      (candidate) =>
        claimOf(candidate)?.related?.[0]?.reference.value === claimId,
    );
    if (!record) throw new Error('The clinic did not record the submission');
    await apiClient.replaceProviderResource({
      ...record,
      timestamp: submitted.toISOString(),
    });
    const payerClaims = (await apiClient.payerClaims(claimId)) as PayerClaim[];
    const memberReference = payerClaims[0]?.patient?.reference;
    if (memberReference) {
      const removed =
        await apiClient.deleteOrphanPriorAuthEobs(memberReference);
      if (removed > 0)
        this.log(`Removed ${removed} stale prior authorization record(s)`);
    }
    for (const claim of payerClaims) {
      await apiClient.replacePayerResource({
        ...claim,
        created: submitted.toISOString(),
        extension: [
          ...(claim.extension ?? []).filter(
            ({ url }) => url !== DECISION_DEADLINE,
          ),
          {
            url: DECISION_DEADLINE,
            valueDateTime: new Date(
              submitted.getTime() +
                (EXPEDITED_PRIORITIES.includes(order.priority)
                  ? EXPEDITED_DECISION_MS
                  : STANDARD_DECISION_MS),
            ).toISOString(),
          },
        ],
      });
    }
    this.log(
      `Prior authorization for order ${order.id} submitted ${age} days ago`,
    );
  },
);
