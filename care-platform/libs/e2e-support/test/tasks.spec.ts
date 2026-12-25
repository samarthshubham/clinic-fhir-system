import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const { cascadeDeletePatient, upsertPatient, execFileSync, payer } = vi.hoisted(
  () => ({
    cascadeDeletePatient: vi.fn<(id: string) => Promise<void>>(),
    upsertPatient: vi.fn<(patient: object) => Promise<void>>(),
    execFileSync: vi.fn(),
    payer: {
      upsertOrganization: vi.fn(),
      ensurePayerOrganization: vi.fn(),
      ensureInsurancePlan: vi.fn(),
      findInsurancePlan: vi.fn(),
      ensureMemberPatient: vi.fn(),
      ensureMemberCoverage: vi.fn(),
      findClaimHistoryCoverage: vi.fn(),
      putPayerResource: vi.fn(),
      putPayerTransaction: vi.fn(),
    },
  }),
);

vi.mock('@seed-support/api-client', () => ({
  apiClient: { cascadeDeletePatient, upsertPatient, ...payer },
  SEED_CLINIC: { id: 'seed-default-org' },
}));
const { seedPasDemoValueSets, seedTerminology, waitForFragmentLookups } =
  vi.hoisted(() => ({
    seedPasDemoValueSets: vi.fn(),
    seedTerminology: vi.fn(),
    waitForFragmentLookups: vi.fn(),
  }));
vi.mock('@seed-support/payer-terminology', () => ({
  seedPasDemoValueSets,
  seedTerminology,
  waitForFragmentLookups,
}));
vi.mock('node:child_process', () => ({ execFileSync }));

const HAPI = 'http://localhost:8080/fhir';
const PAYER_HAPI = 'http://localhost:8081/fhir';

const fetchMock = vi.fn<typeof fetch>();

function bundle(...ids: string[]): Response {
  return new Response(
    JSON.stringify({ entry: ids.map((id) => ({ resource: { id } })) }),
    { status: 200 },
  );
}

function status(code: number): Response {
  return new Response(null, { status: code });
}

function priorAuthRecord(id: string, patient: string) {
  return {
    resource: {
      id,
      entry: [
        {
          resource: {
            entry: [{ resource: { patient: { reference: patient } } }],
          },
        },
      ],
    },
  };
}

function priorAuthRecords(
  records: ReturnType<typeof priorAuthRecord>[],
  next?: string,
): Response {
  return new Response(
    JSON.stringify({
      entry: records,
      link: next ? [{ relation: 'next', url: next }] : [],
    }),
    { status: 200 },
  );
}

const PRIOR_AUTH_SEARCH = `${HAPI}/Bundle?identifier=http%3A%2F%2Fpraxis.clinic%2Ffhir%2Fidentifier%2Fpas-decision%7C&_count=100`;

function requests(): string[] {
  return fetchMock.mock.calls.map(
    ([url, init]) => `${init?.method ?? 'GET'} ${String(url)}`,
  );
}

async function loadTasks() {
  vi.resetModules();
  return import('../src/tasks');
}

beforeEach(() => {
  fetchMock.mockReset();
  cascadeDeletePatient.mockReset().mockResolvedValue();
  upsertPatient.mockReset().mockResolvedValue();
  execFileSync.mockReset();
  vi.stubGlobal('fetch', fetchMock);
  vi.spyOn(console, 'log').mockImplementation(() => undefined);
});

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

describe('sweepBeforeRun', () => {
  it('removes login patients and E2E- patients and practitioners from the provider HAPI only', async () => {
    const { sweepBeforeRun } = await loadTasks();
    fetchMock
      .mockResolvedValueOnce(bundle('p1'))
      .mockResolvedValueOnce(bundle('pr1'))
      .mockResolvedValueOnce(priorAuthRecords([]))
      .mockResolvedValueOnce(status(204));

    await sweepBeforeRun();

    expect(cascadeDeletePatient.mock.calls.map(([id]) => id)).toEqual([
      'e2e-patient-1',
      'e2e-patient-2',
      'p1',
    ]);
    expect(requests()).toEqual([
      `GET ${HAPI}/Patient?family=E2E-&_count=100&_elements=id`,
      `GET ${HAPI}/Practitioner?family=E2E-&_count=100&_elements=id`,
      `GET ${PRIOR_AUTH_SEARCH}`,
      `DELETE ${HAPI}/Practitioner/pr1`,
    ]);
  });

  it('removes prior authorization records whose patient no longer exists', async () => {
    const { sweepBeforeRun } = await loadTasks();
    const nextPage = `${HAPI}?_getpages=abc&_getpagesoffset=100`;
    fetchMock
      .mockResolvedValueOnce(bundle())
      .mockResolvedValueOnce(bundle())
      .mockResolvedValueOnce(
        priorAuthRecords(
          [
            priorAuthRecord('b1', `${HAPI}/Patient/removed`),
            priorAuthRecord('b2', 'Patient/kept'),
          ],
          nextPage,
        ),
      )
      .mockResolvedValueOnce(
        priorAuthRecords([priorAuthRecord('b3', 'Patient/removed')]),
      )
      .mockResolvedValueOnce(status(410))
      .mockResolvedValueOnce(status(200))
      .mockResolvedValue(status(200));

    await sweepBeforeRun();

    expect(requests().slice(2)).toEqual([
      `GET ${PRIOR_AUTH_SEARCH}`,
      `GET ${nextPage}`,
      `GET ${HAPI}/Patient/removed?_elements=id`,
      `GET ${HAPI}/Patient/kept?_elements=id`,
      `DELETE ${HAPI}/Bundle/b1?_cascade=delete`,
      `DELETE ${HAPI}/Bundle/b3?_cascade=delete`,
    ]);
    expect(console.log).toHaveBeenCalledWith(
      'Removed 2 prior authorization record(s) of deleted patients',
    );
  });

  it('keeps the records and fails when a patient cannot be checked', async () => {
    const { sweepBeforeRun } = await loadTasks();
    fetchMock
      .mockResolvedValueOnce(bundle())
      .mockResolvedValueOnce(bundle())
      .mockResolvedValueOnce(
        priorAuthRecords([priorAuthRecord('b1', 'Patient/p9')]),
      )
      .mockResolvedValueOnce(status(503));

    await expect(sweepBeforeRun()).rejects.toThrow(
      'GET Patient/p9 failed [503]',
    );
    expect(requests()).toHaveLength(4);
  });

  it('fails when the prior authorization search fails', async () => {
    const { sweepBeforeRun } = await loadTasks();
    fetchMock
      .mockResolvedValueOnce(bundle())
      .mockResolvedValueOnce(bundle())
      .mockResolvedValueOnce(status(500));

    await expect(sweepBeforeRun()).rejects.toThrow(
      'Prior authorization record search failed [500]',
    );
  });

  it('also cascade-deletes E2E- members on the payer HAPI when asked', async () => {
    const { sweepBeforeRun } = await loadTasks();
    fetchMock
      .mockResolvedValueOnce(bundle())
      .mockResolvedValueOnce(bundle())
      .mockResolvedValueOnce(priorAuthRecords([]))
      .mockResolvedValueOnce(bundle('m1', 'm2'))
      .mockResolvedValueOnce(status(200))
      .mockResolvedValueOnce(status(404));

    await sweepBeforeRun({ payer: true });

    expect(requests().slice(3)).toEqual([
      `GET ${PAYER_HAPI}/Patient?family=E2E-&_count=100&_elements=id`,
      `DELETE ${PAYER_HAPI}/Patient/m1?_cascade=delete`,
      `DELETE ${PAYER_HAPI}/Patient/m2?_cascade=delete`,
    ]);
  });

  it('fails when a search fails', async () => {
    const { sweepBeforeRun } = await loadTasks();
    fetchMock.mockResolvedValueOnce(status(500));

    await expect(sweepBeforeRun()).rejects.toThrow(
      'GET Patient?family=E2E- failed [500]',
    );
  });

  it('fails when a practitioner delete fails', async () => {
    const { sweepBeforeRun } = await loadTasks();
    fetchMock
      .mockResolvedValueOnce(bundle())
      .mockResolvedValueOnce(bundle('pr1'))
      .mockResolvedValueOnce(priorAuthRecords([]))
      .mockResolvedValueOnce(status(500));

    await expect(sweepBeforeRun()).rejects.toThrow(
      'DELETE Practitioner/pr1 failed [500]',
    );
  });
});

describe('cleanUpAfterSpec', () => {
  it('deletes tracked provider and payer data after a passing spec', async () => {
    const { cleanUpAfterSpec, e2eTasks } = await loadTasks();
    fetchMock.mockImplementation(async (url) =>
      url === PRIOR_AUTH_SEARCH ? priorAuthRecords([]) : status(200),
    );
    e2eTasks.trackTestData({
      patientIds: ['p1'],
      practitionerIds: ['pr1'],
      providerResources: ['Task/t1', 'Bundle/b1'],
      payerResources: ['Patient/m1', 'Claim/c1'],
    });

    await cleanUpAfterSpec(0);

    expect(cascadeDeletePatient).toHaveBeenCalledWith('p1');
    expect(requests()).toEqual([
      `GET ${PRIOR_AUTH_SEARCH}`,
      `DELETE ${HAPI}/Practitioner/pr1`,
      `DELETE ${HAPI}/Task/t1?_cascade=delete`,
      `DELETE ${HAPI}/Bundle/b1?_cascade=delete`,
      `DELETE ${PAYER_HAPI}/Patient/m1?_cascade=delete`,
      `DELETE ${PAYER_HAPI}/Claim/c1?_cascade=delete`,
    ]);

    fetchMock.mockClear();
    await cleanUpAfterSpec(0);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('keeps tracked data after a failing spec', async () => {
    const { cleanUpAfterSpec, e2eTasks } = await loadTasks();
    e2eTasks.trackTestData({ payerResources: ['Patient/m1'] });

    await cleanUpAfterSpec(1);

    expect(fetchMock).not.toHaveBeenCalled();
    expect(console.log).toHaveBeenCalledWith(
      expect.stringContaining('"payerResources":["Patient/m1"]'),
    );
  });

  it('retries a payer delete that HAPI refuses with 409', async () => {
    vi.useFakeTimers();
    const { cleanUpAfterSpec, e2eTasks } = await loadTasks();
    fetchMock
      .mockResolvedValueOnce(status(409))
      .mockResolvedValueOnce(status(200));
    e2eTasks.trackTestData({ payerResources: ['Patient/m1'] });

    const cleanup = cleanUpAfterSpec(0);
    await vi.advanceTimersByTimeAsync(2000);
    await cleanup;

    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it('gives up on a payer delete after three conflicts', async () => {
    vi.useFakeTimers();
    const { cleanUpAfterSpec, e2eTasks } = await loadTasks();
    fetchMock.mockResolvedValue(status(409));
    e2eTasks.trackTestData({ payerResources: ['Patient/m1'] });

    const cleanup = expect(cleanUpAfterSpec(0)).rejects.toThrow(
      'DELETE payer Patient/m1 failed [409]',
    );
    await vi.advanceTimersByTimeAsync(4000);
    await cleanup;

    expect(fetchMock).toHaveBeenCalledTimes(3);
  });

  it('reports provider artifact cleanup errors', async () => {
    const { cleanUpAfterSpec, e2eTasks } = await loadTasks();
    fetchMock.mockResolvedValue(status(500));
    e2eTasks.trackTestData({ providerResources: ['Task/t1'] });

    await expect(cleanUpAfterSpec(0)).rejects.toThrow(
      'DELETE provider Task/t1 failed [500]',
    );
  });

  it('fails on a payer delete error other than a conflict', async () => {
    const { cleanUpAfterSpec, e2eTasks } = await loadTasks();
    fetchMock.mockResolvedValue(status(500));
    e2eTasks.trackTestData({ payerResources: ['Claim/c1'] });

    await expect(cleanUpAfterSpec(0)).rejects.toThrow(
      'DELETE payer Claim/c1 failed [500]',
    );
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('restarts the provider HAPI first when a scenario stopped it', async () => {
    const { cleanUpAfterSpec, e2eTasks } = await loadTasks();
    fetchMock.mockResolvedValue(status(200));

    await e2eTasks.stopFhir();
    await cleanUpAfterSpec(0);

    expect(execFileSync.mock.calls).toEqual([
      ['docker', ['stop', 'clinic-hapi-fhir']],
      ['docker', ['start', 'clinic-hapi-fhir']],
    ]);
    expect(requests()).toEqual([`GET ${HAPI}/metadata`]);
  });
});

describe('e2eTasks', () => {
  it('upserts the clinic organization that patient messages are addressed to', async () => {
    const { e2eTasks } = await loadTasks();

    await expect(e2eTasks.ensureClinicOrganization()).resolves.toBeNull();

    expect(payer.upsertOrganization).toHaveBeenCalledWith(
      'seed-default-org',
      expect.objectContaining({ id: 'seed-default-org' }),
    );
  });

  it('installs the PAS bindings after the native CodeSystem fragments are ready', async () => {
    const { e2eTasks } = await loadTasks();
    await e2eTasks.ensurePasSubmissionFixtures();

    expect(payer.upsertOrganization).toHaveBeenCalledWith(
      'seed-default-org',
      expect.objectContaining({ id: 'seed-default-org' }),
    );
    expect(seedTerminology).toHaveBeenCalledWith(
      PAYER_HAPI,
      expect.objectContaining({ id: 'x12-1525' }),
    );
    expect(waitForFragmentLookups).toHaveBeenCalledWith(
      PAYER_HAPI,
      expect.arrayContaining([
        expect.objectContaining({ id: 'x12-306' }),
        expect.objectContaining({ id: 'x12-1525' }),
        expect.objectContaining({ id: 'x12-755' }),
        expect.objectContaining({ id: 'loinc-clinical-notes' }),
      ]),
    );
    expect(seedPasDemoValueSets).toHaveBeenCalledWith(PAYER_HAPI);
    expect(seedPasDemoValueSets.mock.invocationCallOrder[0]).toBeGreaterThan(
      waitForFragmentLookups.mock.invocationCallOrder[0],
    );
  });

  it('loads the native code fragments before the payer review binding', async () => {
    seedTerminology.mockClear();
    waitForFragmentLookups.mockClear();
    seedPasDemoValueSets.mockClear();
    const { e2eTasks } = await loadTasks();

    await e2eTasks.ensurePayerReviewTerminology();

    expect(
      seedTerminology.mock.calls.map(([, fragment]) => fragment.id),
    ).toEqual(['cpt', 'x12-306']);
    expect(waitForFragmentLookups.mock.invocationCallOrder[0]).toBeGreaterThan(
      seedTerminology.mock.invocationCallOrder[1],
    );
    expect(seedPasDemoValueSets).toHaveBeenCalledWith(PAYER_HAPI);
    expect(seedPasDemoValueSets.mock.invocationCallOrder[0]).toBeGreaterThan(
      waitForFragmentLookups.mock.invocationCallOrder[0],
    );
  });

  it('replaces a test patient and tracks it for cleanup', async () => {
    const { cleanUpAfterSpec, e2eTasks } = await loadTasks();
    const patient = {
      id: 'e2e-patient-1',
      firstName: 'Test',
      lastName: 'E2E-Patient',
      dateOfBirth: '1980-01-01',
      gender: 'female',
    };

    fetchMock.mockResolvedValue(priorAuthRecords([]));
    await e2eTasks.upsertTestPatient(patient);
    await cleanUpAfterSpec(0);

    expect(upsertPatient).toHaveBeenCalledWith(patient);
    expect(cascadeDeletePatient.mock.calls).toEqual([
      ['e2e-patient-1'],
      ['e2e-patient-1'],
    ]);
  });

  it('writes both insurance benefit types with the test payer member and coverage', async () => {
    const { e2eTasks } = await loadTasks();
    payer.putPayerResource.mockClear();
    payer.findClaimHistoryCoverage.mockResolvedValue({
      memberId: 'PHP-91234',
      coverageId: 'coverage-1',
      beneficiary: { reference: 'Patient/member-1' },
      payor: { reference: 'Organization/payer-1' },
      periodStart: '2026-01-01',
    });

    await e2eTasks.createTestInsuranceBenefits('PHP-91234');

    for (const use of ['claim', 'preauthorization']) {
      expect(payer.putPayerResource).toHaveBeenCalledWith(
        expect.objectContaining({
          use,
          resourceType: 'ExplanationOfBenefit',
          patient: { reference: 'Patient/member-1' },
          insurer: { reference: 'Organization/payer-1' },
          insurance: [
            { focal: true, coverage: { reference: 'Coverage/coverage-1' } },
          ],
        }),
      );
    }
  });

  it('creates a payer member with Gold PPO coverage and tracks it for cleanup', async () => {
    const { cleanUpAfterSpec, e2eTasks } = await loadTasks();
    payer.ensurePayerOrganization.mockResolvedValue({ id: 'org1' });
    payer.ensureInsurancePlan.mockResolvedValue({ id: 'plan1' });
    payer.ensureMemberPatient.mockResolvedValue({ id: 'm1' });
    payer.ensureMemberCoverage.mockResolvedValue({ id: 'cov1' });
    fetchMock.mockResolvedValue(status(200));

    const member = await e2eTasks.createTestMember({
      lastName: 'E2E-member-x',
      memberId: 'PHP-91234',
      birthDate: '1986-04-16',
    });
    await cleanUpAfterSpec(0);

    expect(member).toEqual({ id: 'm1' });
    expect(payer.ensurePayerOrganization).toHaveBeenCalledWith({
      organizationId: 'PHP01',
      name: 'Praxis Health Plan',
    });
    expect(payer.ensureInsurancePlan).toHaveBeenCalledWith(
      expect.objectContaining({
        planId: 'praxis-gold-ppo',
        organizationId: 'org1',
      }),
    );
    expect(payer.ensureMemberPatient).toHaveBeenCalledWith(
      'PHP-91234',
      expect.objectContaining({
        name: [{ family: 'E2E-member-x', given: ['Test'] }],
        birthDate: '1986-04-16',
      }),
    );
    expect(payer.ensureMemberCoverage).toHaveBeenCalledWith(
      expect.objectContaining({
        memberPatientId: 'm1',
        organizationId: 'org1',
        memberId: 'PHP-91234',
        status: 'active',
        plan: {
          id: 'plan1',
          planId: 'praxis-gold-ppo',
          name: 'Praxis Gold PPO',
        },
      }),
    );
    expect(requests()).toEqual([
      `DELETE ${PAYER_HAPI}/Patient/m1?_cascade=delete`,
    ]);
  });

  it('starts the provider HAPI and waits for it', async () => {
    vi.useFakeTimers();
    const { e2eTasks } = await loadTasks();
    fetchMock
      .mockRejectedValueOnce(new TypeError('fetch failed'))
      .mockResolvedValueOnce(status(200));

    const started = e2eTasks.startFhir();
    await vi.advanceTimersByTimeAsync(2000);

    await expect(started).resolves.toBeNull();
    expect(execFileSync).toHaveBeenCalledWith('docker', [
      'start',
      'clinic-hapi-fhir',
    ]);
  });
});

describe('waitForUrls', () => {
  it('fails when a URL does not become healthy in time', async () => {
    vi.useFakeTimers();
    const { waitForUrls } = await loadTasks();
    fetchMock.mockResolvedValue(status(503));

    const waiting = expect(
      waitForUrls(['http://localhost:4200'], 4000),
    ).rejects.toThrow('http://localhost:4200 did not become healthy within 4s');
    await vi.advanceTimersByTimeAsync(4000);
    await waiting;
  });
});

describe('ensureMriDtrFixtures', () => {
  it('upserts the MRI fixture package into the payer HAPI', async () => {
    const { e2eTasks } = await loadTasks();
    payer.putPayerResource.mockClear();
    await expect(e2eTasks.ensureMriDtrFixtures()).resolves.toBeNull();
    for (const id of [
      'dtr-completionTime-codes',
      'dtr-intendedaudience-codes',
    ]) {
      expect(seedTerminology).toHaveBeenCalledWith(
        PAYER_HAPI,
        expect.objectContaining({ id }),
      );
    }
    expect(seedTerminology).toHaveBeenCalledBefore(payer.putPayerResource);
    expect(
      payer.putPayerResource.mock.calls.map(([resource]) => [
        resource.resourceType,
        resource.id,
      ]),
    ).toEqual([
      ['ValueSet', 'lumbar-spine-indications'],
      ['Library', 'mri-lumbar-spine-prepopulation'],
      ['Questionnaire', 'mri-lumbar-spine'],
    ]);
  });
});

describe('ensureEchocardiogramDtrFixtures', () => {
  it('upserts the echocardiogram fixture package into the payer HAPI', async () => {
    const { e2eTasks } = await loadTasks();
    payer.putPayerResource.mockClear();
    await expect(
      e2eTasks.ensureEchocardiogramDtrFixtures(),
    ).resolves.toBeNull();
    expect(
      payer.putPayerResource.mock.calls.map(([resource]) => [
        resource.resourceType,
        resource.id,
      ]),
    ).toEqual([
      ['ValueSet', 'echocardiogram-indications'],
      ['Library', 'echocardiogram-prepopulation'],
      ['Questionnaire', 'echocardiogram'],
    ]);
  });
});

describe('ensurePlanNetFixtures', () => {
  const period = { start: '2020-01-01' };
  const formularyUrl = `${PAYER_HAPI}/InsurancePlan/praxis-formulary-2026`;

  beforeEach(() => {
    payer.ensurePayerOrganization.mockResolvedValue({ id: 'existing-payer' });
    payer.ensureInsurancePlan.mockResolvedValue({ id: 'existing-plan' });
    payer.findInsurancePlan.mockResolvedValue({ period });
    payer.putPayerResource.mockClear();
    payer.putPayerTransaction.mockClear();
  });

  it('publishes the directory while retaining seeded resources and plan identity', async () => {
    const { e2eTasks } = await loadTasks();
    fetchMock.mockResolvedValueOnce(status(200));

    await expect(e2eTasks.ensurePlanNetFixtures()).resolves.toBeNull();
    const taxonomy = expect.objectContaining({
      url: 'http://nucc.org/provider-taxonomy',
    });
    expect(seedTerminology).toHaveBeenCalledWith(PAYER_HAPI, taxonomy);
    expect(waitForFragmentLookups).toHaveBeenCalledWith(PAYER_HAPI, [taxonomy]);
    expect(waitForFragmentLookups).toHaveBeenCalledBefore(
      payer.putPayerTransaction,
    );
    expect(requests()).toEqual([`GET ${formularyUrl}`]);
    expect(payer.putPayerResource).toHaveBeenCalledExactlyOnceWith(
      expect.objectContaining({
        resourceType: 'SearchParameter',
        id: 'Organization-address',
      }),
    );
    expect(payer.putPayerResource).toHaveBeenCalledBefore(
      payer.putPayerTransaction,
    );
    expect(payer.putPayerTransaction).toHaveBeenCalledTimes(1);
    const [[resources]] = payer.putPayerTransaction.mock.calls;
    expect(resources).toHaveLength(16);
    expect(resources).toContainEqual(
      expect.objectContaining({
        resourceType: 'InsurancePlan',
        id: 'existing-plan',
        period,
        ownedBy: { reference: 'Organization/existing-payer' },
      }),
    );
  });

  it.each([404, 410])(
    'publishes the formulary before the directory plan when its read returns %i',
    async (code) => {
      const { e2eTasks } = await loadTasks();
      fetchMock.mockResolvedValueOnce(status(code));

      await expect(e2eTasks.ensurePlanNetFixtures()).resolves.toBeNull();
      expect(payer.putPayerResource).toHaveBeenCalledWith(
        expect.objectContaining({
          resourceType: 'InsurancePlan',
          id: 'praxis-formulary-2026',
        }),
      );
      expect(payer.putPayerResource).toHaveBeenCalledBefore(
        payer.putPayerTransaction,
      );
    },
  );

  it('reports other formulary read failures before publishing the directory', async () => {
    const { e2eTasks } = await loadTasks();
    fetchMock.mockResolvedValueOnce(status(503));

    await expect(e2eTasks.ensurePlanNetFixtures()).rejects.toThrow(
      `GET ${formularyUrl} failed [503]`,
    );
    expect(payer.putPayerResource).not.toHaveBeenCalled();
    expect(payer.putPayerTransaction).not.toHaveBeenCalled();
  });
});
