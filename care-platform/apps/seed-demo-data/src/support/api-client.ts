const SPRING_API = 'http://localhost:9090';
const HAPI_FHIR = 'http://localhost:8080';
const DEFAULT_SEED_USERNAME = 'clinician';
const DEFAULT_SEED_PASSWORD = 'Clinician#2026';
const MRN_SYSTEM = 'http://praxis.clinic/fhir/identifier/mrn';
const PAYER_FHIR =
  process.env['PAYER_FHIR_URL'] ?? 'http://localhost:8081/fhir';
const PAYER_API = process.env['PAYER_API_URL'] ?? 'http://localhost:9095';
const DEFAULT_PAYER_CLIENT_ID = 'clinic-api';
const DEFAULT_PAYER_CLIENT_SECRET = 'dev-only-clinic-api-client-secret';
const MEMBER_ID_SYSTEM =
  'http://praxishealthplan.example/fhir/identifier/member-id';
const PAYER_ORGANIZATION_SYSTEM =
  'http://praxishealthplan.example/fhir/identifier/payer-id';
const INSURANCE_PLAN_SYSTEM =
  'http://praxishealthplan.example/fhir/identifier/insurance-plan';
const IDENTIFIER_TYPE_SYSTEM = 'http://terminology.hl7.org/CodeSystem/v2-0203';
const US_CORE = 'http://hl7.org/fhir/us/core/StructureDefinition';
export const SEED_CLINIC = {
  id: 'seed-default-org',
  npi: '1987654328',
  phone: '5550100100',
};

const PDEX_PRIOR_AUTHORIZATION =
  'http://hl7.org/fhir/us/davinci-pdex/StructureDefinition/pdex-priorauthorization';

export interface CreatedResource {
  id: string;
}

export interface CreateEncounterBody {
  patientId: string;
  visitDate: string;
  reason?: string;
  status: string;
  practitionerId?: string;
  note?: string;
}

export interface CreateVitalsBody {
  patientId: string;
  encounterId?: string;
  effectiveDate: string;
  systolicBp?: number;
  diastolicBp?: number;
  weightKg?: number;
  spo2Percent?: number;
  heartRateBpm?: number;
  temperatureCelsius?: number;
}

export interface StaffPractitioner {
  username: string;
  firstName: string;
  lastName: string;
  title: string;
  npi?: string;
}

export interface PatientFields {
  id: string;
  firstName: string;
  lastName: string;
  dateOfBirth: string;
  gender: string;
  phone?: string;
  email?: string;
  mrn?: string;
}

export interface CreateConditionBody {
  patientId: string;
  encounterId?: string;
  code: string;
  display: string;
  clinicalStatus: string;
  onsetDate: string;
}

export interface CreateMedicationBody {
  patientId: string;
  medicationName: string;
  status: string;
  dosageText?: string;
  startDate: string;
}

export interface CreateAppointmentBody {
  patientId: string;
  practitionerId?: string;
  start: string;
  end: string;
  description?: string;
  status: string;
}

export interface CreateServiceRequestBody {
  patientId: string;
  encounterId?: string;
  practitionerId?: string;
  display: string;
  codeSystem?: string;
  code?: string;
  category: string;
  status: string;
  priority: string;
  authoredOn: string;
}

export interface CreateDiagnosticReportBody {
  patientId: string;
  encounterId?: string;
  serviceRequestId?: string;
  title: string;
  status: string;
  issued: string;
  conclusion?: string;
  resultIds?: string[];
}

export interface CreateCarePlanBody {
  patientId: string;
  conditionIds?: string[];
  title: string;
  status: string;
  periodStart: string;
  goalIds?: string[];
}

export interface CreateGoalBody {
  patientId: string;
  description: string;
  status: string;
  targetMeasureCode?: string;
  targetMeasureDisplay?: string;
  targetValue?: number;
  targetUnit?: string;
  targetDate?: string;
  targetComparator?: '<' | '<=' | '>=' | '>';
}

export interface CreateCoverageBody {
  patientId: string;
  payerId: string;
  payerName: string;
  memberId: string;
  planName?: string;
  status: string;
  periodStart: string;
  periodEnd?: string;
  relationship?: string;
}

export interface PayerOrganizationFields {
  organizationId: string;
  name: string;
  identifierSystem?: string;
}

export interface InsurancePlanFields {
  planId: string;
  name: string;
  planType: string;
  organizationId: string;
  periodStart: string;
}

export interface InsurancePlan {
  id: string;
  planId: string;
  name: string;
  period?: CoveragePeriod;
}

function declinedDemographic(profile: string) {
  return {
    url: `${US_CORE}/${profile}`,
    extension: [{ url: 'text', valueString: 'Asked but no answer' }],
  };
}

export interface ProviderPatient {
  id: string;
  name?: Array<{ family?: string; given?: string[]; use?: string }>;
  birthDate?: string;
  gender?: string;
  telecom?: Array<{ system?: string; value?: string; use?: string }>;
}

export interface MemberCoverageFields {
  memberPatientId: string;
  organizationId: string;
  payerName: string;
  memberId: string;
  plan: InsurancePlan;
  status: string;
  periodStart: string;
  periodEnd?: string;
}

export interface FhirIdentifier {
  system: string;
  value: string;
}

export interface FhirResource {
  resourceType: string;
  [element: string]: unknown;
}

export interface OrderCode {
  system: string;
  code: string;
}

interface QuestionnairePackageOutput {
  parameter?: Array<{
    name: string;
    resource?: { entry?: Array<{ resource: { url?: string } }> };
  }>;
}

interface FhirSearchBundle {
  entry?: Array<{ resource: { id: string } }>;
}

export interface CoveragePeriod {
  start: string;
  end?: string;
}

interface PayerCoverage {
  id: string;
  beneficiary?: { reference: string };
  payor?: { reference: string }[];
  period?: { start?: string; end?: string };
}

interface CoverageBundle {
  entry?: { resource: PayerCoverage }[];
}

export interface SeedMemberCoverage {
  memberId: string;
  coverageId: string;
  beneficiary: { reference: string };
  payor: { reference: string };
  periodStart: string;
}

interface InsurancePlanBundle {
  entry?: Array<{
    resource: {
      id: string;
      identifier?: FhirIdentifier[];
      period?: CoveragePeriod;
    };
  }>;
}

const memberIdentifier = (memberId: string) => ({
  type: {
    coding: [
      { system: IDENTIFIER_TYPE_SYSTEM, code: 'MB', display: 'Member Number' },
    ],
  },
  system: MEMBER_ID_SYSTEM,
  value: memberId,
});

class ApiClient {
  private accessToken: string | null = null;

  // Node's fetch reuses pooled connections that the server may have already
  // closed, throwing "TypeError: fetch failed". A retry opens a fresh one.
  private async fetchWithRetry(
    url: string,
    init: RequestInit,
    retries = 2,
  ): Promise<Response> {
    for (let attempt = 0; ; attempt++) {
      try {
        return await fetch(url, init);
      } catch (e) {
        if (attempt >= retries || !(e instanceof TypeError)) throw e;
      }
    }
  }

  private async post<T>(
    url: string,
    body: unknown,
    contentType = 'application/json',
  ): Promise<T> {
    const headers: Record<string, string> = { 'Content-Type': contentType };
    if (this.accessToken) {
      headers['Authorization'] = `Bearer ${this.accessToken}`;
    }
    const response = await this.fetchWithRetry(url, {
      method: 'POST',
      headers,
      body: JSON.stringify(body),
    });
    if (!response.ok) {
      const text = await response.text();
      throw new Error(
        `POST ${url} failed [${response.status}]: ${text.slice(0, 300)}`,
      );
    }
    return response.json() as Promise<T>;
  }

  private async put(
    url: string,
    body: object,
    retryColdProfile = false,
    headers: Record<string, string> = {},
  ): Promise<Response> {
    const response = await this.fetchWithRetry(url, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/fhir+json', ...headers },
      body: JSON.stringify(body),
    });
    if (!response.ok) {
      const text = await response.text();
      // The first write of a DTR form that uses a complex SDC extension (launchContext,
      // contextExpression) on a fresh payer HAPI can race its SDC snapshot generation.
      if (
        retryColdProfile &&
        response.status === 422 &&
        text.includes('Slicing cannot be evaluated') &&
        text.includes('/StructureDefinition/sdc-questionnaire-')
      ) {
        return this.put(url, body);
      }
      throw new Error(
        `PUT ${url} failed [${response.status}]: ${text.slice(0, 300)}`,
      );
    }
    return response;
  }

  private async searchFhirIds(
    resourceType: string,
    query?: string,
  ): Promise<string[]> {
    const qs = query ? `&${query}` : '';
    // _count=1000 silently returns zero entries for several resource types when
    // combined with the synthetic `patient` search param (HAPI FHIR v7.4.0 quirk,
    // confirmed broken at exactly 1000, fine at 999 and below). Seed patients
    // never have anywhere near 100 resources of one type.
    const response = await this.fetchWithRetry(
      `${HAPI_FHIR}/fhir/${resourceType}?_count=100&_elements=id${qs}`,
      {
        headers: { Accept: 'application/fhir+json' },
      },
    );
    if (!response.ok)
      throw new Error(`GET /fhir/${resourceType} failed [${response.status}]`);
    const bundle = (await response.json()) as FhirSearchBundle;
    return bundle.entry?.map((e) => e.resource.id).filter(Boolean) ?? [];
  }

  private async deleteFhirById(
    resourceType: string,
    id: string,
  ): Promise<void> {
    const response = await this.fetchWithRetry(
      `${HAPI_FHIR}/fhir/${resourceType}/${id}`,
      { method: 'DELETE' },
    );
    if (!response.ok && response.status !== 404) {
      throw new Error(
        `DELETE /fhir/${resourceType}/${id} failed [${response.status}]`,
      );
    }
  }

  async login(
    username = process.env['SEED_USERNAME'] ?? DEFAULT_SEED_USERNAME,
    password = process.env['SEED_PASSWORD'] ?? DEFAULT_SEED_PASSWORD,
  ): Promise<void> {
    const url = `${SPRING_API}/api/auth/login`;
    const response = await this.fetchWithRetry(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username, password }),
    });
    if (!response.ok) {
      const text = await response.text();
      throw new Error(
        `Login as ${username} failed [${response.status}]: ${text.slice(0, 300)}`,
      );
    }
    const tokens = (await response.json()) as { accessToken: string };
    this.accessToken = tokens.accessToken;
  }

  async payerApiToken(
    clientId = process.env['PAYER_CLIENT_ID'] ?? DEFAULT_PAYER_CLIENT_ID,
    clientSecret = process.env['PAYER_CLIENT_SECRET'] ??
      DEFAULT_PAYER_CLIENT_SECRET,
  ): Promise<string> {
    const url = `${PAYER_API}/oauth/token`;
    const basic = Buffer.from(`${clientId}:${clientSecret}`).toString('base64');
    const response = await this.fetchWithRetry(url, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/x-www-form-urlencoded',
        Authorization: `Basic ${basic}`,
      },
      body: 'grant_type=client_credentials',
    });
    if (!response.ok) {
      const text = await response.text();
      throw new Error(
        `Token request for ${clientId} failed [${response.status}]: ${text.slice(0, 300)}`,
      );
    }
    const token = (await response.json()) as { access_token: string };
    return token.access_token;
  }

  async findPriorAuthDecision(
    identifier: FhirIdentifier,
  ): Promise<FhirResource | null> {
    const claims = new URLSearchParams({
      identifier: `${identifier.system}|${identifier.value}`,
      _revinclude: 'ClaimResponse:request',
    });
    const response = await this.fetchWithRetry(
      `${PAYER_FHIR}/Claim?${claims}`,
      {
        headers: { Accept: 'application/fhir+json' },
      },
    );
    if (!response.ok) {
      throw new Error(`PAS seed lookup failed [${response.status}]`);
    }
    const matches = (await response.json()) as {
      entry?: { resource: FhirResource }[];
    };
    const responseEntry = matches.entry?.find(
      ({ resource }) => resource.resourceType === 'ClaimResponse',
    );
    return responseEntry?.resource ?? null;
  }

  async discardPriorAuthDecision(decision: FhirResource): Promise<void> {
    const { request, patient } = decision as FhirResource & {
      request?: { reference?: string };
      patient?: { reference?: string };
    };
    if (!request?.reference?.startsWith('Claim/') || !patient?.reference)
      throw new Error('PAS ClaimResponse is missing its Claim or patient');
    await this.deleteWithReferences('payer', request.reference);
    await this.deleteOrphanPriorAuthEobs(patient.reference);
  }

  async submitPriorAuth(
    token: string,
    bundle: FhirResource,
  ): Promise<FhirResource> {
    const response = await this.fetchWithRetry(
      `${PAYER_API}/fhir/Claim/$submit`,
      {
        method: 'POST',
        headers: {
          'Content-Type': 'application/fhir+json',
          Accept: 'application/fhir+json',
          Authorization: `Bearer ${token}`,
        },
        body: JSON.stringify(bundle),
      },
    );
    if (!response.ok) {
      const details = (await response.text()).slice(0, 300);
      throw new Error(`PAS submission failed [${response.status}]: ${details}`);
    }
    return (await response.json()) as FhirResource;
  }

  async ensurePayerResource(
    resource: FhirResource,
    identifier: FhirIdentifier,
  ): Promise<CreatedResource> {
    const url = `${PAYER_FHIR}/${resource.resourceType}`;
    const response = await this.fetchWithRetry(url, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/fhir+json',
        Accept: 'application/fhir+json',
        'If-None-Exist': `identifier=${encodeURIComponent(`${identifier.system}|${identifier.value}`)}`,
      },
      body: JSON.stringify(resource),
    });
    if (!response.ok) {
      const text = await response.text();
      throw new Error(
        `POST ${url} failed [${response.status}]: ${text.slice(0, 300)}`,
      );
    }
    // A create that matches an existing resource answers with its Location and no body.
    const location = response.headers.get('Location');
    const id = location?.split(`/${resource.resourceType}/`)[1]?.split('/')[0];
    if (!id) {
      throw new Error(`POST ${url} returned no Location [${response.status}]`);
    }
    return { id };
  }

  async putPayerResource(resource: FhirResource): Promise<void> {
    if (typeof resource['id'] !== 'string') {
      throw new Error(`The ${resource.resourceType} has no id to PUT under`);
    }
    await this.put(
      `${PAYER_FHIR}/${resource.resourceType}/${resource['id']}`,
      resource,
      resource.resourceType === 'Questionnaire',
    );
  }

  // One transaction, because Organization.endpoint and Endpoint.managingOrganization
  // point at each other and neither can be written first into an empty server.
  async putPayerTransaction(resources: FhirResource[]): Promise<void> {
    const entry = resources.map((resource) => {
      if (typeof resource['id'] !== 'string') {
        throw new Error(`The ${resource.resourceType} has no id to PUT under`);
      }
      const url = `${resource.resourceType}/${resource['id']}`;
      return {
        // The validator resolves the relative references against this.
        fullUrl: `${PAYER_FHIR}/${url}`,
        resource,
        request: { method: 'PUT', url },
      };
    });
    await this.post(PAYER_FHIR, {
      resourceType: 'Bundle',
      type: 'transaction',
      entry,
    });
  }

  async publicFhirIds(resourceType: string, query: string): Promise<string[]> {
    const url = `${PAYER_API}/fhir/${resourceType}?${query}`;
    const response = await this.fetchWithRetry(url, {
      headers: { Accept: 'application/fhir+json' },
    });
    if (!response.ok) {
      throw new Error(
        `Public FHIR GET ${resourceType} failed [${response.status}]`,
      );
    }
    const bundle = (await response.json()) as FhirSearchBundle;
    return (bundle.entry ?? []).map(({ resource }) => resource.id);
  }

  async questionnairePackage(
    token: string,
    order: OrderCode,
    memberId: string,
  ): Promise<string[]> {
    const url = `${PAYER_API}/fhir/Questionnaire/$questionnaire-package`;
    const response = await this.fetchWithRetry(url, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/fhir+json',
        Accept: 'application/fhir+json',
        Authorization: `Bearer ${token}`,
      },
      body: JSON.stringify({
        resourceType: 'Parameters',
        parameter: [
          {
            name: 'coverage',
            resource: {
              resourceType: 'Coverage',
              id: 'seed-dtr-check',
              identifier: [
                {
                  system:
                    'http://praxishealthplan.example/fhir/identifier/member-id',
                  value: memberId,
                },
              ],
              status: 'active',
              beneficiary: { reference: 'Patient/seed-dtr-check' },
              payor: [{ display: 'Praxis Health Plan' }],
            },
          },
          {
            name: 'order',
            resource: {
              resourceType: 'ServiceRequest',
              id: 'seed-dtr-check',
              status: 'draft',
              intent: 'order',
              subject: { reference: 'Patient/seed-dtr-check' },
              code: { coding: [order] },
            },
          },
        ],
      }),
    });
    if (!response.ok) {
      const text = await response.text();
      throw new Error(
        `POST ${url} failed [${response.status}]: ${text.slice(0, 300)}`,
      );
    }
    const output = (await response.json()) as QuestionnairePackageOutput;
    return (output.parameter ?? [])
      .filter((parameter) => parameter.name === 'packagebundle')
      .map((parameter) => parameter.resource?.entry?.[0]?.resource.url ?? '');
  }

  async getProviderPatient(id: string): Promise<ProviderPatient> {
    const response = await this.fetchWithRetry(
      `${HAPI_FHIR}/fhir/Patient/${id}`,
      { headers: { Accept: 'application/fhir+json' } },
    );
    if (!response.ok)
      throw new Error(`GET /fhir/Patient/${id} failed [${response.status}]`);
    return response.json() as Promise<ProviderPatient>;
  }

  ensurePayerOrganization(
    fields: PayerOrganizationFields,
  ): Promise<CreatedResource> {
    const identifier = {
      system: fields.identifierSystem ?? PAYER_ORGANIZATION_SYSTEM,
      value: fields.organizationId,
    };
    return this.ensurePayerResource(
      {
        resourceType: 'Organization',
        meta: { profile: [`${US_CORE}/us-core-organization`] },
        identifier: [identifier],
        active: true,
        type: [
          {
            coding: [
              {
                system:
                  'http://terminology.hl7.org/CodeSystem/organization-type',
                code: 'pay',
                display: 'Payer',
              },
            ],
          },
        ],
        name: fields.name,
      },
      identifier,
    );
  }

  ensureInsurancePlan(fields: InsurancePlanFields): Promise<CreatedResource> {
    const identifier = { system: INSURANCE_PLAN_SYSTEM, value: fields.planId };
    const payer = { reference: `Organization/${fields.organizationId}` };
    return this.ensurePayerResource(
      {
        resourceType: 'InsurancePlan',
        identifier: [identifier],
        status: 'active',
        type: [
          {
            coding: [
              {
                system:
                  'http://terminology.hl7.org/CodeSystem/insurance-plan-type',
                code: 'medical',
                display: 'Medical',
              },
            ],
          },
        ],
        name: fields.name,
        period: { start: fields.periodStart },
        ownedBy: payer,
        administeredBy: payer,
        plan: [{ type: { text: fields.planType } }],
      },
      identifier,
    );
  }

  async findInsurancePlan(name: string): Promise<InsurancePlan> {
    const query = `name:exact=${encodeURIComponent(name)}`;
    const response = await this.fetchWithRetry(
      `${PAYER_FHIR}/InsurancePlan?${query}`,
      { headers: { Accept: 'application/fhir+json' } },
    );
    if (!response.ok)
      throw new Error(`GET /fhir/InsurancePlan failed [${response.status}]`);
    const bundle = (await response.json()) as InsurancePlanBundle;
    for (const { resource } of bundle.entry ?? []) {
      const planId = resource.identifier?.find(
        (identifier) => identifier.system === INSURANCE_PLAN_SYSTEM,
      )?.value;
      if (planId) {
        const { id, period } = resource;
        return { id, planId, name, ...(period && { period }) };
      }
    }
    throw new Error(
      `Insurance plan "${name}" is not in the payer HAPI; run payer-plans.feature first`,
    );
  }

  async findMemberCoveragePeriod(
    memberId: string,
  ): Promise<CoveragePeriod | null> {
    const period = (await this.searchMemberCoverage(memberId)).entry?.[0]
      ?.resource.period;
    if (!period?.start) return null;
    return { start: period.start, ...(period.end && { end: period.end }) };
  }

  async findClaimHistoryCoverage(
    memberId: string,
  ): Promise<SeedMemberCoverage> {
    const { entry } = await this.searchMemberCoverage(memberId);
    const coverage = entry?.[0]?.resource;
    const start = coverage?.period?.start;
    const beneficiary = coverage?.beneficiary;
    const payor = coverage?.payor?.[0];
    if (
      entry?.length !== 1 ||
      !coverage?.id ||
      !beneficiary?.reference ||
      !payor?.reference ||
      !start
    ) {
      throw new Error(
        `Expected one payer Coverage with member, payer and start for ${memberId}`,
      );
    }
    return {
      memberId,
      coverageId: coverage.id,
      beneficiary,
      payor,
      periodStart: start,
    };
  }

  private async searchMemberCoverage(
    memberId: string,
  ): Promise<CoverageBundle> {
    const query = `identifier=${encodeURIComponent(`${MEMBER_ID_SYSTEM}|${memberId}`)}`;
    const response = await this.fetchWithRetry(
      `${PAYER_FHIR}/Coverage?${query}`,
      { headers: { Accept: 'application/fhir+json' } },
    );
    if (!response.ok)
      throw new Error(`GET /fhir/Coverage failed [${response.status}]`);
    return (await response.json()) as CoverageBundle;
  }

  ensureMemberPatient(
    memberId: string,
    patient: ProviderPatient,
  ): Promise<CreatedResource> {
    const identifier = memberIdentifier(memberId);
    return this.upsertPayerResource(
      {
        resourceType: 'Patient',
        meta: { profile: [`${US_CORE}/us-core-patient`] },
        identifier: [identifier],
        active: true,
        extension: [
          declinedDemographic('us-core-race'),
          declinedDemographic('us-core-ethnicity'),
          {
            url: `${US_CORE}/us-core-birthsex`,
            valueCode: patient.gender === 'female' ? 'F' : 'M',
          },
        ],
        name: [
          ...(patient.name ?? []).map((name) => ({ use: 'official', ...name })),
          ...(patient.name ?? []).slice(0, 1).map((name) => ({
            ...name,
            use: 'old',
            period: { end: '2019-12-31' },
          })),
        ],
        birthDate: patient.birthDate,
        gender: patient.gender,
        ...(patient.telecom && {
          telecom: patient.telecom.map((contact) => ({
            use: 'home',
            ...contact,
          })),
        }),
        address: [
          {
            use: 'home',
            line: [`${100 + Number(memberId.slice(-3))} Lincoln Street`],
            city: 'Springfield',
            state: 'IL',
            postalCode: '62701',
            period: { start: '2020-01-01' },
          },
          {
            use: 'old',
            line: [`${200 + Number(memberId.slice(-3))} Monroe Street`],
            city: 'Springfield',
            state: 'IL',
            postalCode: '62704',
            period: { start: '2015-01-01', end: '2019-12-31' },
          },
        ],
        communication: [
          {
            language: {
              coding: [
                { system: 'urn:ietf:bcp:47', code: 'en', display: 'English' },
              ],
            },
            preferred: true,
          },
        ],
      },
      identifier,
    );
  }

  async upsertPayerResource(
    resource: FhirResource,
    identifier: FhirIdentifier,
  ): Promise<CreatedResource> {
    const url = `${PAYER_FHIR}/${resource.resourceType}?identifier=${encodeURIComponent(`${identifier.system}|${identifier.value}`)}`;
    const response = await this.fetchWithRetry(url, {
      method: 'PUT',
      headers: {
        'Content-Type': 'application/fhir+json',
        Accept: 'application/fhir+json',
      },
      body: JSON.stringify(resource),
    });
    if (!response.ok) {
      const text = await response.text();
      throw new Error(
        `PUT ${url} failed [${response.status}]: ${text.slice(0, 300)}`,
      );
    }
    const saved = (await response.json()) as CreatedResource;
    return { id: saved.id };
  }

  ensureMemberCoverage(fields: MemberCoverageFields): Promise<CreatedResource> {
    const identifier = memberIdentifier(fields.memberId);
    return this.ensurePayerResource(
      {
        resourceType: 'Coverage',
        meta: { profile: [`${US_CORE}/us-core-coverage`] },
        identifier: [identifier],
        status: fields.status,
        subscriberId: fields.memberId,
        beneficiary: { reference: `Patient/${fields.memberPatientId}` },
        relationship: {
          coding: [
            {
              system:
                'http://terminology.hl7.org/CodeSystem/subscriber-relationship',
              code: 'self',
            },
          ],
        },
        period: {
          start: fields.periodStart,
          ...(fields.periodEnd && { end: fields.periodEnd }),
        },
        payor: [
          {
            reference: `Organization/${fields.organizationId}`,
            display: fields.payerName,
          },
        ],
        class: [
          {
            type: {
              coding: [
                {
                  system:
                    'http://terminology.hl7.org/CodeSystem/coverage-class',
                  code: 'plan',
                },
              ],
            },
            value: fields.plan.planId,
            name: fields.plan.name,
          },
        ],
      },
      identifier,
    );
  }

  async upsertProviderByIdentifier(
    resource: FhirResource,
    identifier: FhirIdentifier,
  ): Promise<CreatedResource> {
    const token = `${identifier.system}|${identifier.value}`;
    const response = await this.put(
      `${HAPI_FHIR}/fhir/${resource.resourceType}?identifier=${encodeURIComponent(token)}`,
      resource,
    );
    const { id } = (await response.json()) as CreatedResource;
    return { id };
  }

  async cascadeDeletePatient(id: string): Promise<void> {
    // Order matters: delete referencing resources before the resources they reference.
    // Communication (message) → Patient, and a reply → its first message, so newest first;
    // QuestionnaireResponse (DTR) → Coverage, ServiceRequest, Patient;
    // Coverage → Patient;
    // Flag (clinician alert) → Observation; CarePlan → Goal, Condition;
    // DiagnosticReport → ServiceRequest, Observation;
    // ServiceRequest, Observation → Encounter; everything → Patient.

    const messageIds = await this.searchFhirIds(
      'Communication',
      `patient=${id}&_sort=-sent`,
    );
    for (const mid of messageIds) {
      await this.deleteFhirById('Communication', mid);
    }

    const responseIds = await this.searchFhirIds(
      'QuestionnaireResponse',
      `patient=${id}`,
    );
    await Promise.all(
      responseIds.map((rid) =>
        this.deleteFhirById('QuestionnaireResponse', rid),
      ),
    );

    const coverageIds = await this.searchFhirIds('Coverage', `patient=${id}`);
    await Promise.all(
      coverageIds.map((cid) => this.deleteFhirById('Coverage', cid)),
    );

    const flagIds = await this.searchFhirIds('Flag', `patient=${id}`);
    await Promise.all(flagIds.map((fid) => this.deleteFhirById('Flag', fid)));

    const cpIds = await this.searchFhirIds('CarePlan', `patient=${id}`);
    await Promise.all(cpIds.map((cid) => this.deleteFhirById('CarePlan', cid)));

    const goalIds = await this.searchFhirIds('Goal', `patient=${id}`);
    await Promise.all(goalIds.map((gid) => this.deleteFhirById('Goal', gid)));

    const rptIds = await this.searchFhirIds(
      'DiagnosticReport',
      `patient=${id}`,
    );
    await Promise.all(
      rptIds.map((rid) => this.deleteFhirById('DiagnosticReport', rid)),
    );

    const srIds = await this.searchFhirIds('ServiceRequest', `patient=${id}`);
    await Promise.all(
      srIds.map((sid) => this.deleteFhirById('ServiceRequest', sid)),
    );

    const apptIds = await this.searchFhirIds('Appointment', `patient=${id}`);
    await Promise.all(
      apptIds.map((aid) => this.deleteFhirById('Appointment', aid)),
    );

    const medIds = await this.searchFhirIds(
      'MedicationStatement',
      `patient=${id}`,
    );
    await Promise.all(
      medIds.map((mid) => this.deleteFhirById('MedicationStatement', mid)),
    );

    const condIds = await this.searchFhirIds('Condition', `patient=${id}`);
    await Promise.all(
      condIds.map((cid) => this.deleteFhirById('Condition', cid)),
    );

    const obsIds = await this.searchFhirIds('Observation', `patient=${id}`);
    await Promise.all(
      obsIds.map((oid) => this.deleteFhirById('Observation', oid)),
    );

    const encIds = await this.searchFhirIds('Encounter', `patient=${id}`);
    await Promise.all(
      encIds.map((eid) => this.deleteFhirById('Encounter', eid)),
    );

    await this.deleteFhirById('Patient', id);
  }

  async upsertPatient(fields: PatientFields): Promise<void> {
    const telecom = [];
    if (fields.phone) telecom.push({ system: 'phone', value: fields.phone });
    if (fields.email) telecom.push({ system: 'email', value: fields.email });

    await this.put(`${HAPI_FHIR}/fhir/Patient/${fields.id}`, {
      resourceType: 'Patient',
      id: fields.id,
      active: true,
      name: [{ family: fields.lastName, given: [fields.firstName] }],
      birthDate: fields.dateOfBirth,
      gender: fields.gender,
      ...(fields.mrn && {
        identifier: [
          {
            use: 'usual',
            type: {
              coding: [
                {
                  system: 'http://terminology.hl7.org/CodeSystem/v2-0203',
                  code: 'MR',
                },
              ],
            },
            system: MRN_SYSTEM,
            value: fields.mrn,
          },
        ],
      }),
      ...(telecom.length > 0 && { telecom }),
    });
  }

  async upsertPractitioner(id: string): Promise<void> {
    await this.put(`${HAPI_FHIR}/fhir/Practitioner/${id}`, {
      resourceType: 'Practitioner',
      id,
      active: true,
      name: [{ family: 'Patel', given: ['Aisha'], prefix: ['Dr.'] }],
      gender: 'female',
      qualification: [{ code: { text: 'Internal Medicine' } }],
    });
  }

  /**
   * The Practitioner clinic-api's StaffAccountBootstrap writes for a staff login
   * (PractitionerMapper.toStaffFhir), so a provider HAPI reset restores the
   * login's practitioner_id without restarting clinic-api.
   */
  async upsertStaffPractitioner(staff: StaffPractitioner): Promise<void> {
    const id = `user-${staff.username}`;
    await this.put(`${HAPI_FHIR}/fhir/Practitioner/${id}`, {
      resourceType: 'Practitioner',
      id,
      meta: { profile: [`${US_CORE}/us-core-practitioner`] },
      identifier: [
        ...(staff.npi
          ? [
              {
                use: 'official',
                system: 'http://hl7.org/fhir/sid/us-npi',
                value: staff.npi,
              },
            ]
          : []),
        {
          use: 'secondary',
          system: 'http://praxis.clinic/fhir/identifier/username',
          value: staff.username,
        },
      ],
      name: [{ family: staff.lastName, given: [staff.firstName] }],
      qualification: [{ code: { text: staff.title } }],
    });
  }

  async upsertOrganization(
    id: string,
    clinic?: Pick<typeof SEED_CLINIC, 'npi' | 'phone'>,
  ): Promise<void> {
    await this.put(`${HAPI_FHIR}/fhir/Organization/${id}`, {
      resourceType: 'Organization',
      id,
      active: true,
      name: 'Seed Dev Clinic',
      ...(clinic && {
        identifier: [
          {
            system: 'http://hl7.org/fhir/sid/us-npi',
            value: clinic.npi,
          },
        ],
        telecom: [{ system: 'phone', value: clinic.phone, use: 'work' }],
      }),
      type: [
        {
          coding: [
            {
              system: 'http://terminology.hl7.org/CodeSystem/organization-type',
              code: 'prov',
              display: 'Healthcare Provider',
            },
          ],
        },
      ],
    });
  }

  createEncounter(body: CreateEncounterBody): Promise<CreatedResource> {
    return this.post<CreatedResource>(`${SPRING_API}/api/encounters`, body);
  }

  recordVitals(body: CreateVitalsBody): Promise<CreatedResource[]> {
    return this.post<CreatedResource[]>(`${SPRING_API}/api/vitals`, body);
  }

  createCondition(body: CreateConditionBody): Promise<CreatedResource> {
    return this.post<CreatedResource>(`${SPRING_API}/api/conditions`, body);
  }

  createMedication(body: CreateMedicationBody): Promise<CreatedResource> {
    return this.post<CreatedResource>(`${SPRING_API}/api/medications`, body);
  }

  createAppointment(body: CreateAppointmentBody): Promise<CreatedResource> {
    return this.post<CreatedResource>(`${SPRING_API}/api/appointments`, body);
  }

  async removeAppointments(
    patientId: string,
    description: string,
  ): Promise<void> {
    const response = await this.fetchWithRetry(
      `${SPRING_API}/api/appointments?patientId=${encodeURIComponent(patientId)}`,
      { headers: { Authorization: `Bearer ${this.accessToken}` } },
    );
    if (!response.ok)
      throw new Error(`GET /api/appointments failed [${response.status}]`);
    const page = (await response.json()) as {
      items: { id: string; description: string | null }[];
    };
    for (const { id } of page.items.filter(
      (appointment) => appointment.description === description,
    )) {
      await this.deleteFhirById('Appointment', id);
    }
  }

  changeAppointmentStatus(id: string, status: string): Promise<unknown> {
    return this.post(`${SPRING_API}/api/appointments/${id}/status`, { status });
  }

  createServiceRequest(
    body: CreateServiceRequestBody,
  ): Promise<CreatedResource> {
    return this.post<CreatedResource>(
      `${SPRING_API}/api/service-requests`,
      body,
    );
  }

  async saveDocumentation(
    orderId: string,
    answers: { linkId: string; values: { valueBoolean: boolean }[] }[],
  ): Promise<void> {
    await this.put(
      `${SPRING_API}/api/service-requests/${orderId}/documentation`,
      { answers },
      false,
      {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${this.accessToken}`,
      },
    );
  }

  async activeServiceRequests(
    patientId: string,
  ): Promise<{ id: string; code: string | null; priority: string }[]> {
    const response = await this.fetchWithRetry(
      `${SPRING_API}/api/service-requests?patientId=${encodeURIComponent(patientId)}&status=active`,
      { headers: { Authorization: `Bearer ${this.accessToken}` } },
    );
    if (!response.ok)
      throw new Error(`GET /api/service-requests failed [${response.status}]`);
    const page = (await response.json()) as {
      items: { id: string; code: string | null; priority: string }[];
    };
    return page.items;
  }

  submitClinicPriorAuth(body: {
    orderId: string;
    service: { system: string; code: string };
    placeOfService: string;
    serviceCategory: string;
  }): Promise<{ status: string; decisionDueAt: string | null }> {
    return this.post(`${SPRING_API}/api/prior-auths`, body);
  }

  async clinicPriorAuthRecords(): Promise<FhirResource[]> {
    const query = new URLSearchParams({
      identifier: 'http://praxis.clinic/fhir/identifier/pas-decision|',
      _count: '200',
    });
    return this.fhirResources(`${HAPI_FHIR}/fhir/Bundle?${query}`);
  }

  async payerClaims(claimId: string): Promise<FhirResource[]> {
    const query = new URLSearchParams({
      identifier: `http://praxis.clinic/fhir/identifier/claim|${claimId}`,
    });
    return this.fhirResources(`${PAYER_FHIR}/Claim?${query}`);
  }

  async deleteOrphanPriorAuthEobs(patientReference: string): Promise<number> {
    const [responses, eobs] = await Promise.all([
      this.fhirResources(
        `${PAYER_FHIR}/ClaimResponse?${new URLSearchParams({ patient: patientReference, _count: '200' })}`,
      ),
      this.fhirResources(
        `${PAYER_FHIR}/ExplanationOfBenefit?${new URLSearchParams({
          patient: patientReference,
          _profile: PDEX_PRIOR_AUTHORIZATION,
          _count: '200',
        })}`,
      ),
    ]);
    const decided = new Set(
      responses.map(
        (response) =>
          (response as FhirResource & { preAuthRef?: string }).preAuthRef,
      ),
    );
    const orphans = eobs.filter((eob) => {
      const refs =
        (eob as FhirResource & { preAuthRef?: string[] }).preAuthRef ?? [];
      return refs.length > 0 && !refs.some((ref) => decided.has(ref));
    });
    for (const eob of orphans) {
      await this.deleteWithReferences(
        'payer',
        `ExplanationOfBenefit/${(eob as FhirResource & { id: string }).id}`,
      );
    }
    return orphans.length;
  }

  private async fhirResources(url: string): Promise<FhirResource[]> {
    const response = await this.fetchWithRetry(url, {
      headers: { Accept: 'application/fhir+json' },
    });
    if (!response.ok) throw new Error(`GET ${url} failed [${response.status}]`);
    const bundle = (await response.json()) as {
      entry?: { resource: FhirResource }[];
    };
    return bundle.entry?.map(({ resource }) => resource) ?? [];
  }

  replaceProviderResource(resource: FhirResource & { id: string }) {
    return this.put(
      `${HAPI_FHIR}/fhir/${resource.resourceType}/${resource.id}`,
      resource,
    );
  }

  replacePayerResource(resource: FhirResource & { id: string }) {
    return this.put(
      `${PAYER_FHIR}/${resource.resourceType}/${resource.id}`,
      resource,
    );
  }

  async deleteWithReferences(
    location: 'provider' | 'payer',
    reference: string,
  ): Promise<void> {
    const base = location === 'provider' ? `${HAPI_FHIR}/fhir` : PAYER_FHIR;
    const response = await this.fetchWithRetry(
      `${base}/${reference}?_cascade=delete`,
      { method: 'DELETE' },
    );
    if (!response.ok && response.status !== 404)
      throw new Error(`DELETE ${reference} failed [${response.status}]`);
  }

  createDiagnosticReport(
    body: CreateDiagnosticReportBody,
  ): Promise<CreatedResource> {
    return this.post<CreatedResource>(
      `${SPRING_API}/api/diagnostic-reports`,
      body,
    );
  }

  createCarePlan(body: CreateCarePlanBody): Promise<CreatedResource> {
    return this.post<CreatedResource>(`${SPRING_API}/api/care-plans`, body);
  }

  createGoal(body: CreateGoalBody): Promise<CreatedResource> {
    return this.post<CreatedResource>(`${SPRING_API}/api/goals`, body);
  }

  async ensureCoverage(body: CreateCoverageBody): Promise<CreatedResource> {
    const [existingId] = await this.searchFhirIds(
      'Coverage',
      `identifier=${encodeURIComponent(`${MEMBER_ID_SYSTEM}|${body.memberId}`)}`,
    );
    if (existingId) return { id: existingId };
    return this.post<CreatedResource>(`${SPRING_API}/api/coverages`, body);
  }
}

export const apiClient = new ApiClient();
