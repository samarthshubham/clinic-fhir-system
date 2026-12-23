import { priorAuthChip } from './prior-auth-chip';
import type { PriorAuthStatus, TrackedPriorAuth } from './prior-auth.service';

function auth(status: PriorAuthStatus, overdue = false): TrackedPriorAuth {
  return {
    orderId: 'o1',
    status,
    authorizationNumber: null,
    denialReason: null,
    denialReasonCode: null,
    overdue,
  };
}

describe('priorAuthChip', () => {
  it.each([
    ['SUBMITTED', 'PA submitted', 'warning'],
    ['PENDED', 'PA pended', 'warning'],
    ['DOCUMENTS_REQUESTED', 'Docs requested', 'info'],
    ['APPROVED', 'Approved', 'success'],
    ['DENIED', 'Denied', 'critical'],
    ['NOT_REQUIRED', 'PA not required', 'success'],
    ['MIXED', 'Decision updated', 'info'],
  ] as const)('should label %s as %s', (status, label, tone) => {
    expect(priorAuthChip(auth(status))).toEqual({ label, tone });
  });

  it.each(['SUBMITTED', 'PENDED', 'DOCUMENTS_REQUESTED'] as const)(
    'should show an overdue %s request as PA overdue',
    (status) => {
      expect(priorAuthChip(auth(status, true))).toEqual({
        label: 'PA overdue',
        tone: 'critical',
      });
    },
  );
});
