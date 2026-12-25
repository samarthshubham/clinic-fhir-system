import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { readFileSync } from 'node:fs';
import { apiClient, FhirResource } from '../src/support/api-client';
import { repoPath } from '../src/support/repo-paths';

const HAPI = 'http://localhost:8080/fhir';
const SPRING = 'http://localhost:9090/api';
const PAYER_HAPI = 'http://localhost:8081/fhir';
const PAYER_API = 'http://localhost:9095';
const US_CORE = 'http://hl7.org/fhir/us/core/StructureDefinition';
const MEMBER_ID_SYSTEM =
  'http://praxishealthplan.example/fhir/identifier/member-id';

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

function storedResponse(reference: string, status = 201): Response {
  return new Response(status === 201 ? '{}' : null, {
    status,
    headers: { Location: `${PAYER_HAPI}/${reference}/_history/1` },
  });
}

function textResponse(text: string, status: number): Response {
  return new Response(text, { status });
}

function bundle(...ids: string[]) {
  return {
    resourceType: 'Bundle',
    entry: ids.map((id) => ({ resource: { id } })),
  };
}

const fetchMock = vi.fn<typeof fetch>();

function calls(): Array<{ url: string; init?: RequestInit }> {
  return fetchMock.mock.calls.map(([url, init]) => ({
    url: String(url),
    init,
  }));
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal('fetch', fetchMock);
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('retry on stale pooled connections', () => {
  it('retries a TypeError and returns the next successful response', async () => {
    fetchMock
      .mockRejectedValueOnce(new TypeError('fetch failed'))
      .mockResolvedValueOnce(jsonResponse({ id: 'g1' }));

    const goal = await apiClient.createGoal({
      patientId: 'p1',
      description: 'Lower BP',
      status: 'active',
    });

    expect(goal).toEqual({ id: 'g1' });
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it('gives up after two retries and rethrows the last TypeError', async () => {
    const lastError = new TypeError('fetch failed 3');
    fetchMock
      .mockRejectedValueOnce(new TypeError('fetch failed 1'))
      .mockRejectedValueOnce(new TypeError('fetch failed 2'))
      .mockRejectedValueOnce(lastError)
      .mockResolvedValue(jsonResponse({}));

    await expect(apiClient.upsertPractitioner('pr1')).rejects.toBe(lastError);
    expect(fetchMock).toHaveBeenCalledTimes(3);
  });

  it('succeeds on the final allowed attempt', async () => {
    fetchMock
      .mockRejectedValueOnce(new TypeError('fetch failed'))
      .mockRejectedValueOnce(new TypeError('fetch failed'))
      .mockResolvedValueOnce(jsonResponse({}));

    await expect(apiClient.upsertOrganization('org1')).resolves.toBeUndefined();
    expect(fetchMock).toHaveBeenCalledTimes(3);
  });

  it('does not retry errors other than TypeError', async () => {
    const abort = new Error('aborted');
    fetchMock.mockRejectedValueOnce(abort).mockResolvedValue(jsonResponse({}));

    await expect(apiClient.upsertPractitioner('pr1')).rejects.toBe(abort);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('does not retry HTTP error responses', async () => {
    fetchMock.mockResolvedValue(textResponse('boom', 500));

    await expect(apiClient.upsertPractitioner('pr1')).rejects.toThrow('[500]');
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });
});

describe('login', () => {
  afterEach(() => {
    vi.unstubAllEnvs();
  });

  it('logs in as the default clinician account', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ accessToken: 't0' }));

    await apiClient.login();

    expect(calls()).toEqual([
      {
        url: `${SPRING}/auth/login`,
        init: {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            username: 'clinician',
            password: 'Clinician#2026',
          }),
        },
      },
    ]);
  });

  it('takes credentials from SEED_USERNAME and SEED_PASSWORD', async () => {
    vi.stubEnv('SEED_USERNAME', 'admin');
    vi.stubEnv('SEED_PASSWORD', 'Admin#2026');
    fetchMock.mockResolvedValueOnce(jsonResponse({ accessToken: 't0' }));

    await apiClient.login();

    expect(JSON.parse(String(calls()[0].init?.body))).toEqual({
      username: 'admin',
      password: 'Admin#2026',
    });
  });

  it('fails with the status and response body when rejected', async () => {
    fetchMock.mockResolvedValueOnce(
      textResponse(
        '{"status":401,"message":"Invalid username or password"}',
        401,
      ),
    );

    await expect(apiClient.login('clinician', 'wrong')).rejects.toThrow(
      'Login as clinician failed [401]: {"status":401,"message":"Invalid username or password"}',
    );
  });
});

describe('POST to the Spring API', () => {
  beforeEach(async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ accessToken: 't1' }));
    await apiClient.login();
    fetchMock.mockClear();
  });

  const cases = [
    ['createEncounter', 'encounters'],
    ['recordVitals', 'vitals'],
    ['createCondition', 'conditions'],
    ['createMedication', 'medications'],
    ['createAppointment', 'appointments'],
    ['createServiceRequest', 'service-requests'],
    ['createDiagnosticReport', 'diagnostic-reports'],
    ['createCarePlan', 'care-plans'],
    ['createGoal', 'goals'],
  ] as const;

  it.each(cases)('%s posts JSON to /api/%s', async (method, path) => {
    const body = { patientId: 'p1', marker: method };
    fetchMock.mockResolvedValueOnce(jsonResponse({ id: 'new-id' }));

    const result = await (
      apiClient[method] as (b: unknown) => Promise<unknown>
    ).call(apiClient, body);

    expect(result).toEqual({ id: 'new-id' });
    expect(calls()).toEqual([
      {
        url: `${SPRING}/${path}`,
        init: {
          method: 'POST',
          headers: {
            'Content-Type': 'application/json',
            Authorization: 'Bearer t1',
          },
          body: JSON.stringify(body),
        },
      },
    ]);
  });

  it('includes status and a truncated response body in the error', async () => {
    fetchMock.mockResolvedValueOnce(textResponse('x'.repeat(500), 400));

    const error = await apiClient
      .createEncounter({
        patientId: 'p1',
        visitDate: '2026-01-01',
        status: 'finished',
      })
      .catch((e: Error) => e);

    expect(error).toBeInstanceOf(Error);
    expect((error as Error).message).toBe(
      `POST ${SPRING}/encounters failed [400]: ${'x'.repeat(300)}`,
    );
  });
});

describe('ensureCoverage', () => {
  const body = {
    patientId: 'p1',
    payerId: 'praxis-health-plan',
    payerName: 'Praxis Health Plan',
    memberId: 'PHP-10001',
    status: 'active',
    periodStart: '2026-01-01',
  };
  const memberSearch = `${HAPI}/Coverage?_count=100&_elements=id&identifier=${encodeURIComponent(
    'http://praxishealthplan.example/fhir/identifier/member-id|PHP-10001',
  )}`;

  it('keeps the coverage that already has the member id', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse(bundle('cov1')));

    await expect(apiClient.ensureCoverage(body)).resolves.toEqual({
      id: 'cov1',
    });
    expect(calls().map(({ url }) => url)).toEqual([memberSearch]);
  });

  it('creates the coverage through the Spring API when the member id is new', async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse({ resourceType: 'Bundle' }))
      .mockResolvedValueOnce(jsonResponse({ id: 'cov2' }));

    await expect(apiClient.ensureCoverage(body)).resolves.toEqual({
      id: 'cov2',
    });
    const [, create] = calls();
    expect(create.url).toBe(`${SPRING}/coverages`);
    expect(create.init?.method).toBe('POST');
    expect(JSON.parse(create.init?.body as string)).toEqual(body);
  });
});

describe('payer-api token', () => {
  afterEach(() => {
    vi.unstubAllEnvs();
  });

  it('asks for a client_credentials token as the dev clinic-api client', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ access_token: 'sys1' }));

    await expect(apiClient.payerApiToken()).resolves.toBe('sys1');

    const basic = Buffer.from(
      'clinic-api:dev-only-clinic-api-client-secret',
    ).toString('base64');
    expect(calls()).toEqual([
      {
        url: `${PAYER_API}/oauth/token`,
        init: {
          method: 'POST',
          headers: {
            'Content-Type': 'application/x-www-form-urlencoded',
            Authorization: `Basic ${basic}`,
          },
          body: 'grant_type=client_credentials',
        },
      },
    ]);
  });

  it('takes the client from PAYER_CLIENT_ID and PAYER_CLIENT_SECRET', async () => {
    vi.stubEnv('PAYER_CLIENT_ID', 'other-client');
    vi.stubEnv('PAYER_CLIENT_SECRET', 'other-secret');
    fetchMock.mockResolvedValueOnce(jsonResponse({ access_token: 'sys2' }));

    await apiClient.payerApiToken();

    const headers = calls()[0].init?.headers as Record<string, string>;
    expect(headers['Authorization']).toBe(
      `Basic ${Buffer.from('other-client:other-secret').toString('base64')}`,
    );
  });

  it('fails with the OAuth error when the client is rejected', async () => {
    fetchMock.mockResolvedValueOnce(
      textResponse('{"error":"invalid_client"}', 401),
    );

    await expect(
      apiClient.payerApiToken('clinic-api', 'wrong'),
    ).rejects.toThrow(
      'Token request for clinic-api failed [401]: {"error":"invalid_client"}',
    );
  });
});

describe('PAS seed client', () => {
  const identifier = {
    system: 'https://example.test/claims',
    value: 'seed-pa',
  };
  const decision = { resourceType: 'ClaimResponse', id: 'decision-1' };

  it('looks up the Claim identifier and returns its included decision', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonResponse({
        resourceType: 'Bundle',
        entry: [
          { resource: { resourceType: 'Claim', id: 'claim-1' } },
          { resource: decision },
        ],
      }),
    );

    await expect(apiClient.findPriorAuthDecision(identifier)).resolves.toEqual(
      decision,
    );
    expect(calls()).toEqual([
      {
        url: `${PAYER_HAPI}/Claim?${new URLSearchParams({
          identifier: 'https://example.test/claims|seed-pa',
          _revinclude: 'ClaimResponse:request',
        })}`,
        init: { headers: { Accept: 'application/fhir+json' } },
      },
    ]);
  });

  it('returns null when payer HAPI finds no decision', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ resourceType: 'Bundle' }));

    await expect(
      apiClient.findPriorAuthDecision(identifier),
    ).resolves.toBeNull();
  });

  it('reports a lookup error instead of treating it as a missing decision', async () => {
    fetchMock.mockResolvedValueOnce(textResponse('Unavailable', 503));

    await expect(apiClient.findPriorAuthDecision(identifier)).rejects.toThrow(
      'PAS seed lookup failed [503]',
    );
  });

  it('submits a FHIR Bundle using the payer system token', async () => {
    const request = { resourceType: 'Bundle', id: 'request-1' };
    const result = {
      resourceType: 'Bundle',
      entry: [{ resource: decision }],
    };
    fetchMock.mockResolvedValueOnce(jsonResponse(result));

    await expect(
      apiClient.submitPriorAuth('system-token', request),
    ).resolves.toEqual(result);
    expect(calls()).toEqual([
      {
        url: `${PAYER_API}/fhir/Claim/$submit`,
        init: {
          method: 'POST',
          headers: {
            'Content-Type': 'application/fhir+json',
            Accept: 'application/fhir+json',
            Authorization: 'Bearer system-token',
          },
          body: JSON.stringify(request),
        },
      },
    ]);
  });

  it('reports the submission status and bounds the error detail', async () => {
    const details = 'x'.repeat(301);
    fetchMock.mockResolvedValueOnce(textResponse(details, 422));

    await expect(
      apiClient.submitPriorAuth('system-token', { resourceType: 'Bundle' }),
    ).rejects.toThrow(/^PAS submission failed \[422\]: x{300}$/);
  });
});

describe('payer HAPI conditional creates', () => {
  it('keeps the same conditional key for a repeated history seed', async () => {
    const identifier = {
      system: 'http://example.org/claim',
      value: 'outpatient-claim',
    };
    const eob = {
      resourceType: 'ExplanationOfBenefit',
      identifier: [identifier],
    };
    fetchMock
      .mockResolvedValueOnce(storedResponse('ExplanationOfBenefit/proof-claim'))
      .mockResolvedValueOnce(
        storedResponse('ExplanationOfBenefit/proof-claim', 200),
      );

    await expect(
      apiClient.ensurePayerResource(eob, identifier),
    ).resolves.toEqual({ id: 'proof-claim' });
    await expect(
      apiClient.ensurePayerResource(eob, identifier),
    ).resolves.toEqual({ id: 'proof-claim' });
    for (const { url, init } of calls()) {
      expect(url).toBe(`${PAYER_HAPI}/ExplanationOfBenefit`);
      expect(init?.method).toBe('POST');
      expect(new Headers(init?.headers).get('If-None-Exist')).toBe(
        `identifier=${encodeURIComponent('http://example.org/claim|outpatient-claim')}`,
      );
    }
  });

  const plan = {
    id: 'ip1',
    planId: 'praxis-gold-ppo',
    name: 'Praxis Gold PPO',
  };

  function sent(): {
    url: string;
    headers: Record<string, string>;
    body: Record<string, unknown>;
  } {
    const [{ url, init }] = calls();
    return {
      url,
      headers: init?.headers as Record<string, string>,
      body: JSON.parse(init?.body as string),
    };
  }

  function ifNoneExist(system: string, value: string): string {
    return `identifier=${encodeURIComponent(`${system}|${value}`)}`;
  }

  it('creates the payer organization unless its identifier exists', async () => {
    fetchMock.mockResolvedValueOnce(storedResponse('Organization/org1'));

    await expect(
      apiClient.ensurePayerOrganization({
        organizationId: 'PHP01',
        name: 'Praxis Health Plan',
      }),
    ).resolves.toEqual({ id: 'org1' });

    const { url, headers, body } = sent();
    expect(url).toBe(`${PAYER_HAPI}/Organization`);
    expect(headers).toEqual({
      'Content-Type': 'application/fhir+json',
      Accept: 'application/fhir+json',
      'If-None-Exist': ifNoneExist(
        'http://praxishealthplan.example/fhir/identifier/payer-id',
        'PHP01',
      ),
    });
    expect(body).toMatchObject({
      resourceType: 'Organization',
      meta: { profile: [`${US_CORE}/us-core-organization`] },
      active: true,
      name: 'Praxis Health Plan',
      type: [{ coding: [{ code: 'pay' }] }],
    });
  });

  it('reuses a payer resource the server matches without returning its body', async () => {
    fetchMock.mockResolvedValueOnce(storedResponse('Organization/org1', 200));

    await expect(
      apiClient.ensurePayerOrganization({
        organizationId: 'PHP01',
        name: 'Praxis Health Plan',
      }),
    ).resolves.toEqual({ id: 'org1' });
  });

  it('fails when a payer create response names no resource', async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 200 }));

    await expect(
      apiClient.ensurePayerOrganization({
        organizationId: 'PHP01',
        name: 'Praxis Health Plan',
      }),
    ).rejects.toThrow(
      `POST ${PAYER_HAPI}/Organization returned no Location [200]`,
    );
  });

  it('creates a partner payer under its own identifier system', async () => {
    fetchMock.mockResolvedValueOnce(storedResponse('Organization/org2'));

    await apiClient.ensurePayerOrganization({
      organizationId: 'NWM01',
      name: 'Northwind Mutual',
      identifierSystem:
        'http://northwind-mutual.example/fhir/identifier/payer-id',
    });

    const { headers, body } = sent();
    expect(headers['If-None-Exist']).toBe(
      ifNoneExist(
        'http://northwind-mutual.example/fhir/identifier/payer-id',
        'NWM01',
      ),
    );
    expect(body).toMatchObject({
      identifier: [
        {
          system: 'http://northwind-mutual.example/fhir/identifier/payer-id',
          value: 'NWM01',
        },
      ],
      name: 'Northwind Mutual',
    });
  });

  it('creates an insurance plan owned and administered by the payer', async () => {
    fetchMock.mockResolvedValueOnce(storedResponse('InsurancePlan/ip1'));

    await apiClient.ensureInsurancePlan({
      planId: 'praxis-gold-ppo',
      name: 'Praxis Gold PPO',
      planType: 'PPO',
      organizationId: 'org1',
      periodStart: '2024-11-09',
    });

    const { url, headers, body } = sent();
    expect(url).toBe(`${PAYER_HAPI}/InsurancePlan`);
    expect(headers['If-None-Exist']).toBe(
      ifNoneExist(
        'http://praxishealthplan.example/fhir/identifier/insurance-plan',
        'praxis-gold-ppo',
      ),
    );
    expect(body).toMatchObject({
      resourceType: 'InsurancePlan',
      status: 'active',
      name: 'Praxis Gold PPO',
      period: { start: '2024-11-09' },
      ownedBy: { reference: 'Organization/org1' },
      administeredBy: { reference: 'Organization/org1' },
      plan: [{ type: { text: 'PPO' } }],
    });
  });

  it('creates or updates the member patient from the provider demographics under the member id', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ id: 'm1' }));

    await apiClient.ensureMemberPatient('PHP-10001', {
      id: 'seed-priya-nair',
      name: [{ family: 'Nair', given: ['Priya'] }],
      birthDate: '1992-07-28',
      gender: 'female',
      telecom: [{ system: 'phone', value: '5551002002' }],
    });

    const { url, body } = sent();
    expect(url).toBe(
      `${PAYER_HAPI}/Patient?${ifNoneExist(MEMBER_ID_SYSTEM, 'PHP-10001')}`,
    );
    expect(calls()[0].init?.method).toBe('PUT');
    expect(body).toEqual({
      resourceType: 'Patient',
      meta: { profile: [`${US_CORE}/us-core-patient`] },
      identifier: [
        {
          type: {
            coding: [
              {
                system: 'http://terminology.hl7.org/CodeSystem/v2-0203',
                code: 'MB',
                display: 'Member Number',
              },
            ],
          },
          system: MEMBER_ID_SYSTEM,
          value: 'PHP-10001',
        },
      ],
      active: true,
      extension: [
        {
          url: `${US_CORE}/us-core-race`,
          extension: [{ url: 'text', valueString: 'Asked but no answer' }],
        },
        {
          url: `${US_CORE}/us-core-ethnicity`,
          extension: [{ url: 'text', valueString: 'Asked but no answer' }],
        },
        { url: `${US_CORE}/us-core-birthsex`, valueCode: 'F' },
      ],
      name: [
        { use: 'official', family: 'Nair', given: ['Priya'] },
        {
          use: 'old',
          family: 'Nair',
          given: ['Priya'],
          period: { end: '2019-12-31' },
        },
      ],
      birthDate: '1992-07-28',
      gender: 'female',
      telecom: [{ use: 'home', system: 'phone', value: '5551002002' }],
      address: [
        {
          use: 'home',
          line: ['101 Lincoln Street'],
          city: 'Springfield',
          state: 'IL',
          postalCode: '62701',
          period: { start: '2020-01-01' },
        },
        {
          use: 'old',
          line: ['201 Monroe Street'],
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
    });
  });

  it('leaves telecom out of the member patient when the provider has none', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ id: 'm2' }));

    await apiClient.ensureMemberPatient('PHP-10002', { id: 'p2' });

    expect(sent().body).not.toHaveProperty('telecom');
  });

  it('creates the member coverage with the shared member id and the plan class', async () => {
    fetchMock.mockResolvedValueOnce(storedResponse('Coverage/c1'));

    await apiClient.ensureMemberCoverage({
      memberPatientId: 'm1',
      organizationId: 'org1',
      payerName: 'Praxis Health Plan',
      memberId: 'PHP-10008',
      plan,
      status: 'cancelled',
      periodStart: '2025-10-05',
      periodEnd: '2026-10-10',
    });

    const { url, headers, body } = sent();
    expect(url).toBe(`${PAYER_HAPI}/Coverage`);
    expect(headers['If-None-Exist']).toBe(
      ifNoneExist(MEMBER_ID_SYSTEM, 'PHP-10008'),
    );
    expect(body).toMatchObject({
      resourceType: 'Coverage',
      meta: { profile: [`${US_CORE}/us-core-coverage`] },
      identifier: [{ system: MEMBER_ID_SYSTEM, value: 'PHP-10008' }],
      status: 'cancelled',
      subscriberId: 'PHP-10008',
      beneficiary: { reference: 'Patient/m1' },
      relationship: { coding: [{ code: 'self' }] },
      period: { start: '2025-10-05', end: '2026-10-10' },
      payor: [
        { reference: 'Organization/org1', display: 'Praxis Health Plan' },
      ],
      class: [
        {
          type: { coding: [{ code: 'plan' }] },
          value: 'praxis-gold-ppo',
          name: 'Praxis Gold PPO',
        },
      ],
    });
  });

  it('leaves the period open when the coverage has not ended', async () => {
    fetchMock.mockResolvedValueOnce(storedResponse('Coverage/c2'));

    await apiClient.ensureMemberCoverage({
      memberPatientId: 'm1',
      organizationId: 'org1',
      payerName: 'Praxis Health Plan',
      memberId: 'PHP-10001',
      plan,
      status: 'active',
      periodStart: '2025-11-09',
    });

    expect(sent().body['period']).toEqual({ start: '2025-11-09' });
  });

  it('includes status and a truncated response body when the payer HAPI rejects it', async () => {
    fetchMock.mockResolvedValueOnce(textResponse('z'.repeat(400), 422));

    await expect(
      apiClient.ensureMemberPatient('PHP-10001', { id: 'p1' }),
    ).rejects.toThrow(
      `PUT ${PAYER_HAPI}/Patient?${ifNoneExist(MEMBER_ID_SYSTEM, 'PHP-10001')} failed [422]: ${'z'.repeat(300)}`,
    );
  });
});

describe('payer HAPI and provider HAPI reads', () => {
  it('finds an insurance plan by exact name and returns its plan id', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonResponse({
        entry: [
          { resource: { id: 'other', identifier: [] } },
          {
            resource: {
              id: 'ip1',
              identifier: [
                { system: 'urn:other', value: 'x' },
                {
                  system:
                    'http://praxishealthplan.example/fhir/identifier/insurance-plan',
                  value: 'praxis-gold-ppo',
                },
              ],
            },
          },
        ],
      }),
    );

    await expect(
      apiClient.findInsurancePlan('Praxis Gold PPO'),
    ).resolves.toEqual({
      id: 'ip1',
      planId: 'praxis-gold-ppo',
      name: 'Praxis Gold PPO',
    });
    expect(calls()[0].url).toBe(
      `${PAYER_HAPI}/InsurancePlan?name:exact=${encodeURIComponent('Praxis Gold PPO')}`,
    );
  });

  it('reads the period of the member coverage already in the payer HAPI', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonResponse({
        entry: [
          { resource: { period: { start: '2025-10-07', end: '2026-10-12' } } },
        ],
      }),
    );

    await expect(
      apiClient.findMemberCoveragePeriod('PHP-10008'),
    ).resolves.toEqual({ start: '2025-10-07', end: '2026-10-12' });
    expect(calls()[0].url).toBe(
      `${PAYER_HAPI}/Coverage?identifier=${encodeURIComponent(`${MEMBER_ID_SYSTEM}|PHP-10008`)}`,
    );
  });

  it('resolves the actual payer beneficiary and insurer for claims history', async () => {
    const beneficiary = { reference: 'Patient/85913' };
    const payor = { reference: 'Organization/7248' };
    fetchMock.mockResolvedValueOnce(
      jsonResponse({
        entry: [
          {
            resource: {
              id: '9423',
              beneficiary,
              payor: [payor],
              period: { start: '2025-10-07' },
            },
          },
        ],
      }),
    );

    await expect(
      apiClient.findClaimHistoryCoverage('PHP-10008'),
    ).resolves.toEqual({
      memberId: 'PHP-10008',
      coverageId: '9423',
      beneficiary,
      payor,
      periodStart: '2025-10-07',
    });
    expect(calls()[0].url).toBe(
      `${PAYER_HAPI}/Coverage?identifier=${encodeURIComponent(`${MEMBER_ID_SYSTEM}|PHP-10008`)}`,
    );
  });

  it('rejects ambiguous or incomplete payer coverage for claims history', async () => {
    fetchMock
      .mockResolvedValueOnce(
        jsonResponse(bundle('coverage-one', 'coverage-two')),
      )
      .mockResolvedValueOnce(jsonResponse(bundle('coverage-one')))
      .mockResolvedValueOnce(jsonResponse({ resourceType: 'Bundle' }));

    for (let response = 0; response < 3; response++) {
      await expect(
        apiClient.findClaimHistoryCoverage('PHP-10001'),
      ).rejects.toThrow(
        'Expected one payer Coverage with member, payer and start for PHP-10001',
      );
    }
  });

  it('leaves the end out of an open member coverage period', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonResponse({
        entry: [{ resource: { period: { start: '2025-11-11' } } }],
      }),
    );

    await expect(
      apiClient.findMemberCoveragePeriod('PHP-10001'),
    ).resolves.toEqual({ start: '2025-11-11' });
  });

  it('has no member coverage period before the first seed run', async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse({ resourceType: 'Bundle' }))
      .mockResolvedValueOnce(jsonResponse({ entry: [{ resource: {} }] }));

    await expect(
      apiClient.findMemberCoveragePeriod('PHP-10001'),
    ).resolves.toBeNull();
    await expect(
      apiClient.findMemberCoveragePeriod('PHP-10001'),
    ).resolves.toBeNull();
  });

  it('fails when the member coverage search is rejected', async () => {
    fetchMock.mockResolvedValueOnce(textResponse('', 503));

    await expect(
      apiClient.findMemberCoveragePeriod('PHP-10001'),
    ).rejects.toThrow('GET /fhir/Coverage failed [503]');
  });

  it('fails when the plan has not been seeded', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ resourceType: 'Bundle' }));

    await expect(
      apiClient.findInsurancePlan('Praxis Gold PPO'),
    ).rejects.toThrow(
      'Insurance plan "Praxis Gold PPO" is not in the payer HAPI; run payer-plans.feature first',
    );
  });

  it('fails when the plan search is rejected', async () => {
    fetchMock.mockResolvedValueOnce(textResponse('', 500));

    await expect(
      apiClient.findInsurancePlan('Praxis Gold PPO'),
    ).rejects.toThrow('GET /fhir/InsurancePlan failed [500]');
  });

  it('reads the provider patient from the provider HAPI', async () => {
    const patient = { id: 'seed-priya-nair', gender: 'female' };
    fetchMock.mockResolvedValueOnce(jsonResponse(patient));

    await expect(
      apiClient.getProviderPatient('seed-priya-nair'),
    ).resolves.toEqual(patient);
    expect(calls()[0].url).toBe(`${HAPI}/Patient/seed-priya-nair`);
  });

  it('fails when the provider patient is missing', async () => {
    fetchMock.mockResolvedValueOnce(textResponse('', 404));

    await expect(apiClient.getProviderPatient('nobody')).rejects.toThrow(
      'GET /fhir/Patient/nobody failed [404]',
    );
  });
});

describe('PUT to HAPI FHIR', () => {
  it('upserts a patient with telecom when phone and email are present', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));

    await apiClient.upsertPatient({
      id: 'p1',
      firstName: 'Ada',
      lastName: 'Lovelace',
      dateOfBirth: '1815-12-10',
      gender: 'female',
      phone: '555-0100',
      email: 'ada@example.com',
    });

    const [{ url, init }] = calls();
    expect(url).toBe(`${HAPI}/Patient/p1`);
    expect(init?.method).toBe('PUT');
    expect(init?.headers).toEqual({ 'Content-Type': 'application/fhir+json' });
    expect(JSON.parse(init?.body as string)).toEqual({
      resourceType: 'Patient',
      id: 'p1',
      active: true,
      name: [{ family: 'Lovelace', given: ['Ada'] }],
      birthDate: '1815-12-10',
      gender: 'female',
      telecom: [
        { system: 'phone', value: '555-0100' },
        { system: 'email', value: 'ada@example.com' },
      ],
    });
  });

  it('omits telecom when the patient has no contact details', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));

    await apiClient.upsertPatient({
      id: 'p2',
      firstName: 'Alan',
      lastName: 'Turing',
      dateOfBirth: '1912-06-23',
      gender: 'male',
    });

    const body = JSON.parse(calls()[0].init?.body as string);
    expect(body).not.toHaveProperty('telecom');
  });

  it('keeps only the contact details that are present', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));

    await apiClient.upsertPatient({
      id: 'p3',
      firstName: 'Grace',
      lastName: 'Hopper',
      dateOfBirth: '1906-12-09',
      gender: 'female',
      email: 'grace@example.com',
    });

    const body = JSON.parse(calls()[0].init?.body as string);
    expect(body.telecom).toEqual([
      { system: 'email', value: 'grace@example.com' },
    ]);
  });

  it('adds the MRN identifier when the patient has one', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));

    await apiClient.upsertPatient({
      id: 'p4',
      firstName: 'Katherine',
      lastName: 'Johnson',
      dateOfBirth: '1918-08-26',
      gender: 'female',
      mrn: 'PX-10000009',
    });

    const body = JSON.parse(calls()[0].init?.body as string);
    expect(body.identifier).toEqual([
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
        system: 'http://praxis.clinic/fhir/identifier/mrn',
        value: 'PX-10000009',
      },
    ]);
  });

  it('upserts the practitioner and organization under the given ids', async () => {
    fetchMock.mockImplementation(async () => jsonResponse({}));

    await apiClient.upsertPractitioner('pr1');
    await apiClient.upsertOrganization('org1', {
      npi: '1987654328',
      phone: '5550100100',
    });

    const [practitioner, organization] = calls();
    expect(practitioner.url).toBe(`${HAPI}/Practitioner/pr1`);
    expect(JSON.parse(practitioner.init?.body as string)).toMatchObject({
      resourceType: 'Practitioner',
      id: 'pr1',
    });
    expect(organization.url).toBe(`${HAPI}/Organization/org1`);
    expect(JSON.parse(organization.init?.body as string)).toMatchObject({
      resourceType: 'Organization',
      id: 'org1',
      telecom: [{ system: 'phone', value: '5550100100', use: 'work' }],
      identifier: [
        { system: 'http://hl7.org/fhir/sid/us-npi', value: '1987654328' },
      ],
    });
  });

  it('includes status and a truncated response body in the error', async () => {
    fetchMock.mockResolvedValueOnce(textResponse('y'.repeat(400), 422));

    await expect(apiClient.upsertOrganization('org1')).rejects.toThrow(
      `PUT ${HAPI}/Organization/org1 failed [422]: ${'y'.repeat(300)}`,
    );
  });
});

describe('cascadeDeletePatient', () => {
  const searchOrder = [
    'QuestionnaireResponse',
    'Coverage',
    'Flag',
    'CarePlan',
    'Goal',
    'DiagnosticReport',
    'ServiceRequest',
    'Appointment',
    'MedicationStatement',
    'Condition',
    'Observation',
    'Encounter',
  ];

  function routeFetch(
    found: Record<string, unknown>,
    deleteStatus: (url: string) => number = () => 204,
  ) {
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      if (init?.method === 'DELETE')
        return new Response(null, { status: deleteStatus(url) });
      const type = url.slice(`${HAPI}/`.length).split('?')[0];
      return jsonResponse(found[type] ?? { resourceType: 'Bundle' });
    });
  }

  it('searches each type with _count=100, id-only elements and the patient filter', async () => {
    routeFetch({});

    await apiClient.cascadeDeletePatient('p1');

    const searches = calls().filter(({ init }) => init?.method !== 'DELETE');
    expect(searches.map(({ url }) => url)).toEqual([
      `${HAPI}/Communication?_count=100&_elements=id&patient=p1&_sort=-sent`,
      ...searchOrder.map(
        (type) => `${HAPI}/${type}?_count=100&_elements=id&patient=p1`,
      ),
    ]);
    for (const { init } of searches) {
      expect(init?.headers).toEqual({ Accept: 'application/fhir+json' });
    }
  });

  it('deletes referencing resources before the resources they reference', async () => {
    routeFetch({
      Communication: bundle('m2', 'm1'),
      QuestionnaireResponse: bundle('qr1'),
      Coverage: bundle('cov1'),
      Flag: bundle('f1'),
      CarePlan: bundle('cp1'),
      Goal: bundle('g1', 'g2'),
      DiagnosticReport: bundle('dr1'),
      ServiceRequest: bundle('sr1'),
      Appointment: bundle('ap1'),
      MedicationStatement: bundle('ms1'),
      Condition: bundle('c1'),
      Observation: bundle('o1', 'o2'),
      Encounter: bundle('e1'),
    });

    await apiClient.cascadeDeletePatient('p1');

    const deletes = calls()
      .filter(({ init }) => init?.method === 'DELETE')
      .map(({ url }) => url.slice(`${HAPI}/`.length));
    expect(deletes).toEqual([
      'Communication/m2',
      'Communication/m1',
      'QuestionnaireResponse/qr1',
      'Coverage/cov1',
      'Flag/f1',
      'CarePlan/cp1',
      'Goal/g1',
      'Goal/g2',
      'DiagnosticReport/dr1',
      'ServiceRequest/sr1',
      'Appointment/ap1',
      'MedicationStatement/ms1',
      'Condition/c1',
      'Observation/o1',
      'Observation/o2',
      'Encounter/e1',
      'Patient/p1',
    ]);
  });

  it('skips entries without an id', async () => {
    routeFetch({
      Observation: {
        entry: [{ resource: { id: 'o1' } }, { resource: { id: '' } }],
      },
    });

    await apiClient.cascadeDeletePatient('p1');

    const deletes = calls()
      .filter(({ init }) => init?.method === 'DELETE')
      .map(({ url }) => url.slice(`${HAPI}/`.length));
    expect(deletes).toEqual(['Observation/o1', 'Patient/p1']);
  });

  it('treats an already deleted resource as success', async () => {
    routeFetch({ Goal: bundle('g1') }, () => 404);

    await expect(apiClient.cascadeDeletePatient('p1')).resolves.toBeUndefined();
  });

  it('fails when a delete is rejected', async () => {
    routeFetch({ Goal: bundle('g1') }, (url) =>
      url.endsWith('/Goal/g1') ? 409 : 204,
    );

    await expect(apiClient.cascadeDeletePatient('p1')).rejects.toThrow(
      'DELETE /fhir/Goal/g1 failed [409]',
    );
    expect(calls().some(({ url }) => url.includes('/Encounter'))).toBe(false);
  });

  it('fails when the patient delete is rejected', async () => {
    routeFetch({}, (url) => (url.endsWith('/Patient/p1') ? 500 : 204));

    await expect(apiClient.cascadeDeletePatient('p1')).rejects.toThrow(
      'DELETE /fhir/Patient/p1 failed [500]',
    );
  });

  it('fails when a search is rejected', async () => {
    fetchMock.mockImplementation(async (input) =>
      String(input).includes('/Goal?')
        ? textResponse('', 503)
        : jsonResponse({ resourceType: 'Bundle' }),
    );

    await expect(apiClient.cascadeDeletePatient('p1')).rejects.toThrow(
      'GET /fhir/Goal failed [503]',
    );
    expect(calls().every(({ init }) => init?.method !== 'DELETE')).toBe(true);
  });
});

describe('DTR questionnaires', () => {
  const PSG =
    'http://praxishealthplan.example/fhir/Questionnaire/polysomnography';
  const order = { system: 'http://snomed.info/sct', code: '60554003' };

  it('PUTs a payer resource under its own id', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    const questionnaire = {
      resourceType: 'Questionnaire',
      id: 'polysomnography',
    };

    await apiClient.putPayerResource(questionnaire);

    const [{ url, init }] = calls();
    expect(url).toBe(`${PAYER_HAPI}/Questionnaire/polysomnography`);
    expect(init?.method).toBe('PUT');
    expect(JSON.parse(init?.body as string)).toEqual(questionnaire);
  });

  it('retries the cold SDC snapshot failure once and reports a persistent failure', async () => {
    const message =
      'Slicing cannot be evaluated in http://hl7.org/fhir/uv/sdc/StructureDefinition/sdc-questionnaire-launchContext';
    fetchMock
      .mockResolvedValueOnce(textResponse(message, 422))
      .mockResolvedValueOnce(textResponse(message, 422));
    await expect(
      apiClient.putPayerResource({ resourceType: 'Questionnaire', id: 'mri' }),
    ).rejects.toThrow(message);
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it('retries the cold snapshot failure of any complex SDC extension', async () => {
    fetchMock
      .mockResolvedValueOnce(
        textResponse(
          'Slicing cannot be evaluated: Could not match discriminator (url) for slice Extension.extension:label in profile http://hl7.org/fhir/uv/sdc/StructureDefinition/sdc-questionnaire-contextExpression|4.0.0',
          422,
        ),
      )
      .mockResolvedValueOnce(textResponse('', 200));
    await apiClient.putPayerResource({
      resourceType: 'Questionnaire',
      id: 'echocardiogram',
    });
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it('loads the clinic, Network and directory Endpoint cycle into an empty server', async () => {
    const stored = new Set<string>();
    fetchMock.mockImplementation(async (url, init) => {
      const body = JSON.parse(init?.body as string) as FhirResource;
      const written =
        body.resourceType === 'Bundle'
          ? (body['entry'] as Array<{ resource: FhirResource }>).map(
              ({ resource }) => resource,
            )
          : [body];
      const known = new Set([
        ...stored,
        ...written.map((r) => `${r.resourceType}/${r['id']}`),
      ]);
      const missing = [
        ...JSON.stringify(written).matchAll(
          /"reference":"((?:Organization|Endpoint)\/[^"]+)"/g,
        ),
      ].find(([, reference]) => !known.has(reference));
      if (missing) return textResponse(`${missing[1]} not found`, 400);
      known.forEach((reference) => stored.add(reference));
      return jsonResponse({ resourceType: 'Bundle' });
    });
    const directory = [
      'organization-group',
      'organization-payer',
      'organization-clinic',
      'organization-network',
      'endpoint',
      'organization-licensing-board',
      'organization-specialty-board',
    ].map(
      (name) =>
        JSON.parse(
          readFileSync(
            repoPath('fixtures/davinci/plan-net', `${name}.json`),
            'utf8',
          ),
        ) as FhirResource,
    );

    await expect(apiClient.putPayerResource(directory[2])).rejects.toThrow(
      'not found',
    );
    await apiClient.putPayerTransaction(directory);

    expect(stored).toContain('Endpoint/praxis-clinic-directory');
    const [, { url, init }] = calls();
    expect(url).toBe(PAYER_HAPI);
    expect(init?.method).toBe('POST');
    const transaction = JSON.parse(init?.body as string);
    expect(transaction.type).toBe('transaction');
    expect(transaction.entry[4].request).toEqual({
      method: 'PUT',
      url: 'Endpoint/praxis-clinic-directory',
    });
    expect(transaction.entry[4].fullUrl).toBe(
      `${PAYER_HAPI}/Endpoint/praxis-clinic-directory`,
    );
    expect(transaction.entry[2].resource.endpoint).toEqual([
      { reference: 'Endpoint/praxis-clinic-directory' },
    ]);
  });

  it('refuses a payer transaction entry without an id', async () => {
    await expect(
      apiClient.putPayerTransaction([{ resourceType: 'Library' }]),
    ).rejects.toThrow('The Library has no id to PUT under');
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('refuses to PUT a payer resource without an id', async () => {
    await expect(
      apiClient.putPayerResource({ resourceType: 'Library' }),
    ).rejects.toThrow('The Library has no id to PUT under');
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('asks payer-api for the package of an order and returns each form url', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonResponse({
        resourceType: 'Parameters',
        parameter: [
          {
            name: 'packagebundle',
            resource: { entry: [{ resource: { url: PSG } }] },
          },
          { name: 'outcome', resource: { resourceType: 'OperationOutcome' } },
        ],
      }),
    );

    await expect(
      apiClient.questionnairePackage('t', order, 'PHP-10002'),
    ).resolves.toEqual([PSG]);

    const [{ url, init }] = calls();
    expect(url).toBe(`${PAYER_API}/fhir/Questionnaire/$questionnaire-package`);
    expect(init?.method).toBe('POST');
    expect((init?.headers as Record<string, string>)['Authorization']).toBe(
      'Bearer t',
    );
    const body = JSON.parse(init?.body as string);
    expect(body.parameter[0].resource.identifier).toEqual([
      {
        system: 'http://praxishealthplan.example/fhir/identifier/member-id',
        value: 'PHP-10002',
      },
    ]);
    expect(body.parameter[1].resource.code.coding).toEqual([order]);
  });

  it('returns no forms when the output has no package', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonResponse({ resourceType: 'Parameters' }),
    );

    await expect(
      apiClient.questionnairePackage('t', order, 'PHP-10002'),
    ).resolves.toEqual([]);
  });

  it('fails with the status and body when payer-api rejects the request', async () => {
    fetchMock.mockResolvedValueOnce(textResponse('forbidden', 403));

    await expect(
      apiClient.questionnairePackage('t', order, 'PHP-10002'),
    ).rejects.toThrow('$questionnaire-package failed [403]: forbidden');
  });
});

describe('upsertStaffPractitioner', () => {
  it('PUTs the Practitioner clinic-api writes for a staff login', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));

    await apiClient.upsertStaffPractitioner({
      username: 'clinician',
      firstName: 'Anika',
      lastName: 'Patel',
      title: 'Internal Medicine',
      npi: '1234567893',
    });

    const [call] = calls();
    expect(call.url).toBe(`${HAPI}/Practitioner/user-clinician`);
    expect(call.init?.method).toBe('PUT');
    expect(JSON.parse(String(call.init?.body))).toEqual({
      resourceType: 'Practitioner',
      id: 'user-clinician',
      meta: { profile: [`${US_CORE}/us-core-practitioner`] },
      identifier: [
        {
          use: 'official',
          system: 'http://hl7.org/fhir/sid/us-npi',
          value: '1234567893',
        },
        {
          use: 'secondary',
          system: 'http://praxis.clinic/fhir/identifier/username',
          value: 'clinician',
        },
      ],
      name: [{ family: 'Patel', given: ['Anika'] }],
      qualification: [{ code: { text: 'Internal Medicine' } }],
    });
  });
});

describe('Plan-Net directory', () => {
  it('searches payer-api without a token and returns the matching ids', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse(bundle('aisha-patel')));
    await expect(
      apiClient.publicFhirIds('Practitioner', 'given=Aisha&family=Patel'),
    ).resolves.toEqual(['aisha-patel']);
    expect(calls()).toEqual([
      {
        url: `${PAYER_API}/fhir/Practitioner?given=Aisha&family=Patel`,
        init: { headers: { Accept: 'application/fhir+json' } },
      },
    ]);
  });

  it('returns an empty list for an empty search bundle', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ resourceType: 'Bundle' }));
    await expect(
      apiClient.publicFhirIds('Endpoint', '_id=unknown'),
    ).resolves.toEqual([]);
  });

  it('reports a rejected search', async () => {
    fetchMock.mockResolvedValueOnce(textResponse('invalid', 400));
    await expect(
      apiClient.publicFhirIds('Practitioner', 'unknown=field'),
    ).rejects.toThrow('Public FHIR GET Practitioner failed [400]');
  });
});

describe('clinic prior authorization', () => {
  it('lists active orders and submits one for prior authorization', async () => {
    fetchMock
      .mockResolvedValueOnce(
        jsonResponse({
          items: [{ id: 'sr1', code: '93015', priority: 'routine' }],
          total: 1,
        }),
      )
      .mockResolvedValueOnce(
        jsonResponse({
          status: 'PENDED',
          decisionDueAt: '2026-12-09T09:06:31Z',
        }),
      );

    const orders = await apiClient.activeServiceRequests('seed-priya-nair');
    const result = await apiClient.submitClinicPriorAuth({
      orderId: 'sr1',
      service: { system: 'http://www.ama-assn.org/go/cpt', code: '93015' },
      placeOfService: '11',
      serviceCategory: '1',
    });

    expect(orders).toEqual([{ id: 'sr1', code: '93015', priority: 'routine' }]);
    expect(result.status).toBe('PENDED');
    expect(calls()[0].url).toBe(
      `${SPRING}/service-requests?patientId=seed-priya-nair&status=active`,
    );
    expect(calls()[1].url).toBe(`${SPRING}/prior-auths`);
    expect(JSON.parse(String(calls()[1].init?.body)).orderId).toBe('sr1');
  });

  it('reports a rejected order search', async () => {
    fetchMock.mockResolvedValueOnce(textResponse('down', 503));

    await expect(apiClient.activeServiceRequests('p1')).rejects.toThrow(
      'GET /api/service-requests failed [503]',
    );
  });

  it('finds clinic submission records and payer Claims', async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse(bundle('b1')))
      .mockResolvedValueOnce(jsonResponse({ resourceType: 'Bundle' }));

    expect(await apiClient.clinicPriorAuthRecords()).toEqual([{ id: 'b1' }]);
    expect(await apiClient.payerClaims('PX-PA-sr1')).toEqual([]);
    expect(decodeURIComponent(calls()[0].url)).toBe(
      `${HAPI}/Bundle?identifier=http://praxis.clinic/fhir/identifier/pas-decision|&_count=200`,
    );
    expect(decodeURIComponent(calls()[1].url)).toBe(
      `${PAYER_HAPI}/Claim?identifier=http://praxis.clinic/fhir/identifier/claim|PX-PA-sr1`,
    );
  });

  it('deletes prior authorization ExplanationOfBenefits whose preAuthRef matches no ClaimResponse', async () => {
    fetchMock
      .mockResolvedValueOnce(
        jsonResponse({
          resourceType: 'Bundle',
          entry: [{ resource: { id: 'cr1', preAuthRef: 'PA-2' } }],
        }),
      )
      .mockResolvedValueOnce(
        jsonResponse({
          resourceType: 'Bundle',
          entry: [
            { resource: { id: 'e1', preAuthRef: ['PA-1'] } },
            { resource: { id: 'e2', preAuthRef: ['PA-2'] } },
            { resource: { id: 'e3' } },
          ],
        }),
      )
      .mockResolvedValue(new Response(null, { status: 200 }));

    expect(await apiClient.deleteOrphanPriorAuthEobs('Patient/m1')).toBe(1);

    const sent = calls().map(
      ({ url, init }) => `${init?.method ?? 'GET'} ${decodeURIComponent(url)}`,
    );
    expect(sent).toContain(
      `GET ${PAYER_HAPI}/ClaimResponse?patient=Patient/m1&_count=200`,
    );
    expect(sent).toContain(
      `GET ${PAYER_HAPI}/ExplanationOfBenefit?patient=Patient/m1&_profile=http://hl7.org/fhir/us/davinci-pdex/StructureDefinition/pdex-priorauthorization&_count=200`,
    );
    expect(sent.filter((call) => call.startsWith('DELETE'))).toEqual([
      `DELETE ${PAYER_HAPI}/ExplanationOfBenefit/e1?_cascade=delete`,
    ]);
  });

  it('keeps every prior authorization ExplanationOfBenefit that has a ClaimResponse', async () => {
    fetchMock
      .mockResolvedValueOnce(
        jsonResponse({
          resourceType: 'Bundle',
          entry: [{ resource: { id: 'cr1', preAuthRef: 'PA-1' } }],
        }),
      )
      .mockResolvedValueOnce(
        jsonResponse({
          resourceType: 'Bundle',
          entry: [{ resource: { id: 'e1', preAuthRef: ['PA-1'] } }],
        }),
      );

    expect(await apiClient.deleteOrphanPriorAuthEobs('Patient/m1')).toBe(0);
    expect(calls()).toHaveLength(2);
  });

  it('discards a decided prior authorization with its Claim and PDex record', async () => {
    fetchMock
      .mockResolvedValueOnce(new Response(null, { status: 200 }))
      .mockResolvedValueOnce(jsonResponse({ resourceType: 'Bundle' }))
      .mockResolvedValueOnce(
        jsonResponse({
          resourceType: 'Bundle',
          entry: [{ resource: { id: 'e1', preAuthRef: ['PA-1'] } }],
        }),
      )
      .mockResolvedValue(new Response(null, { status: 200 }));

    await apiClient.discardPriorAuthDecision({
      resourceType: 'ClaimResponse',
      request: { reference: 'Claim/c1' },
      patient: { reference: 'Patient/m1' },
    } as never);

    const sent = calls()
      .map(
        ({ url, init }) =>
          `${init?.method ?? 'GET'} ${decodeURIComponent(url)}`,
      )
      .filter((call) => call.startsWith('DELETE'));
    expect(sent).toEqual([
      `DELETE ${PAYER_HAPI}/Claim/c1?_cascade=delete`,
      `DELETE ${PAYER_HAPI}/ExplanationOfBenefit/e1?_cascade=delete`,
    ]);
  });

  it('refuses to discard a ClaimResponse without its Claim', async () => {
    await expect(
      apiClient.discardPriorAuthDecision({
        resourceType: 'ClaimResponse',
        patient: { reference: 'Patient/m1' },
      } as never),
    ).rejects.toThrow('missing its Claim');
    expect(calls()).toHaveLength(0);
  });

  it('reports a rejected FHIR search', async () => {
    fetchMock.mockResolvedValueOnce(textResponse('down', 500));

    await expect(apiClient.payerClaims('PX-PA-sr1')).rejects.toThrow('[500]');
  });

  it('replaces records in either server and deletes them with their references', async () => {
    fetchMock.mockResolvedValue(new Response(null, { status: 200 }));

    await apiClient.replaceProviderResource({
      resourceType: 'Bundle',
      id: 'b1',
    });
    await apiClient.replacePayerResource({ resourceType: 'Claim', id: 'c1' });
    await apiClient.deleteWithReferences('provider', 'Bundle/b1');
    await apiClient.deleteWithReferences('payer', 'Claim/c1');

    expect(calls().map(({ url, init }) => `${init?.method} ${url}`)).toEqual([
      `PUT ${HAPI}/Bundle/b1`,
      `PUT ${PAYER_HAPI}/Claim/c1`,
      `DELETE ${HAPI}/Bundle/b1?_cascade=delete`,
      `DELETE ${PAYER_HAPI}/Claim/c1?_cascade=delete`,
    ]);
  });

  it('accepts a missing resource on delete and reports other failures', async () => {
    fetchMock
      .mockResolvedValueOnce(new Response(null, { status: 404 }))
      .mockResolvedValueOnce(new Response(null, { status: 409 }));

    await apiClient.deleteWithReferences('provider', 'Bundle/gone');
    await expect(
      apiClient.deleteWithReferences('payer', 'Claim/c1'),
    ).rejects.toThrow('DELETE Claim/c1 failed [409]');
  });
});

describe('appointment seed client', () => {
  it('removes only the appointments with the given description', async () => {
    fetchMock
      .mockResolvedValueOnce(
        jsonResponse({
          items: [
            { id: 'a1', description: 'Lab results' },
            { id: 'a2', description: 'Annual review' },
          ],
        }),
      )
      .mockResolvedValueOnce(jsonResponse({}));

    await apiClient.removeAppointments('p1', 'Lab results');

    expect(calls().map(({ url }) => url)).toEqual([
      `${SPRING}/appointments?patientId=p1`,
      `${HAPI}/Appointment/a1`,
    ]);
  });

  it('fails when the appointments cannot be listed', async () => {
    fetchMock.mockResolvedValueOnce(textResponse('down', 503));

    await expect(apiClient.removeAppointments('p1', 'x')).rejects.toThrow(
      'GET /api/appointments failed [503]',
    );
  });

  it('changes an appointment status through the clinic API', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ id: 'a1' }));

    await apiClient.changeAppointmentStatus('a1', 'arrived');

    expect(calls()[0].url).toBe(`${SPRING}/appointments/a1/status`);
    expect(calls()[0].init?.body).toBe('{"status":"arrived"}');
  });
});

describe('documentation seed client', () => {
  it('saves answers for an order through the clinic API', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    const answers = [{ linkId: 'q1', values: [{ valueBoolean: true }] }];

    await apiClient.saveDocumentation('o1', answers);

    const [{ url, init }] = calls();
    expect(url).toBe(`${SPRING}/service-requests/o1/documentation`);
    expect(init?.method).toBe('PUT');
    expect(init?.headers).toMatchObject({
      'Content-Type': 'application/json',
    });
    expect(init?.body).toBe(JSON.stringify({ answers }));
  });
});

describe('upsertProviderByIdentifier', () => {
  const identifier = { system: 'http://example.test/id', value: 'a1' };

  it('conditionally updates by identifier and returns the stored id', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ id: '41' }, 201));

    await expect(
      apiClient.upsertProviderByIdentifier(
        { resourceType: 'Communication' },
        identifier,
      ),
    ).resolves.toEqual({ id: '41' });

    const [{ url, init }] = calls();
    expect(url).toBe(
      `${HAPI}/Communication?identifier=${encodeURIComponent('http://example.test/id|a1')}`,
    );
    expect(init?.method).toBe('PUT');
  });

  it('reports a rejected write', async () => {
    fetchMock.mockResolvedValueOnce(textResponse('nope', 412));

    await expect(
      apiClient.upsertProviderByIdentifier(
        { resourceType: 'Communication' },
        identifier,
      ),
    ).rejects.toThrow('[412]: nope');
  });
});
