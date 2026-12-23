import { toRow } from './orders-row';
import { WorklistItem } from './orders.model';

function worklistItem(overrides: Partial<WorklistItem> = {}): WorklistItem {
  return {
    orderId: 'o1',
    patientId: 'p1',
    patientName: 'Ramon Castillo',
    display: 'Continuous glucose monitor',
    codeSystem: 'http://www.cms.gov/Medicare/Coding/HCPCSReleaseCodeSets',
    code: 'E2103',
    category: 'equipment',
    status: 'active',
    priority: 'routine',
    authoredOn: '2026-12-08',
    coverage: null,
    documentation: { status: 'NOT_NEEDED', answeredCount: null },
    priorAuth: {
      status: 'NOT_NEEDED',
      decisionDueAt: null,
      overdue: false,
      authorizationNumber: null,
      documentsRequestedOn: null,
      documentRequestAlertId: null,
    },
    nextStep: 'VIEW',
    ...overrides,
  };
}

describe('toRow', () => {
  const priorAuth = worklistItem().priorAuth;

  it('should label the code with its system', () => {
    expect(toRow(worklistItem()).code).toBe('HCPCS E2103');
    expect(toRow(worklistItem({ codeSystem: 'urn:local' })).code).toBe('E2103');
    expect(toRow(worklistItem({ codeSystem: null })).code).toBe('E2103');
    expect(toRow(worklistItem({ code: null })).code).toBeNull();
  });

  it('should fill what an order does not say', () => {
    const row = toRow(
      worklistItem({ display: null, patientName: null, priority: null }),
    );

    expect(row.name).toBe('Unnamed order');
    expect(row.patient).toBe('Unknown patient');
    expect(row.priority).toEqual({ label: 'routine', tone: 'mute' });
    expect(row.coverage.label).toBe('Coverage unknown');
  });

  it('should tone urgent priorities', () => {
    expect(toRow(worklistItem({ priority: 'stat' })).priority.tone).toBe(
      'critical',
    );
    expect(toRow(worklistItem({ priority: 'urgent' })).priority.tone).toBe(
      'warning',
    );
  });

  it('should show the documentation progress', () => {
    const label = (
      status: WorklistItem['documentation']['status'],
      answeredCount: number | null = null,
    ) =>
      toRow(worklistItem({ documentation: { status, answeredCount } }))
        .documentation.label;

    expect(label('NOT_NEEDED')).toBe('Not needed');
    expect(label('NOT_STARTED')).toBe('Not started');
    expect(label('IN_PROGRESS', 3)).toBe('In progress · 3 answered');
    expect(label('IN_PROGRESS')).toBe('In progress · 0 answered');
    expect(label('COMPLETE')).toBe('Complete');
  });

  it('should show the prior authorization state', () => {
    const label = (change: Partial<WorklistItem['priorAuth']>) =>
      toRow(worklistItem({ priorAuth: { ...priorAuth, ...change } })).priorAuth
        .label;

    expect(label({})).toBe('Not needed');
    expect(label({ status: 'NOT_SENT' })).toBe('Not sent');
    expect(label({ status: 'PENDED' })).toBe('PA pended');
    expect(label({ status: 'PENDED', overdue: true })).toBe('PA overdue');
    expect(label({ status: 'DOCUMENTS_REQUESTED' })).toBe('Docs requested');
  });
});
