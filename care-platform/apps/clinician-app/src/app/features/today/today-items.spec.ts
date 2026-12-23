import { NamedAlert } from '@features/inbox/alert-patients';
import { WorklistItem } from '@features/orders/orders.model';
import { attentionItems } from './today-items';

function alert(id: string, type: NamedAlert['alert']['type']): NamedAlert {
  return {
    patientName: 'Gerald Horton',
    alert: {
      id,
      patientId: 'p1',
      observationId: null,
      type,
      reason: `Reason ${id}`,
      raisedAt: '2026-12-23T09:04:00',
      status: 'active',
    },
  };
}

function order(
  orderId: string,
  nextStep: WorklistItem['nextStep'],
  alertId: string | null = null,
  answeredCount: number | null = null,
): WorklistItem {
  return {
    orderId,
    patientId: 'p2',
    patientName: 'Ramon Castillo',
    display: 'Glucose monitor',
    codeSystem: null,
    code: null,
    category: null,
    status: 'active',
    priority: null,
    authoredOn: null,
    coverage: null,
    documentation: { status: 'IN_PROGRESS', answeredCount },
    priorAuth: {
      status: 'NOT_SENT',
      decisionDueAt: null,
      overdue: false,
      authorizationNumber: null,
      documentsRequestedOn: null,
      documentRequestAlertId: alertId,
    },
    nextStep,
  };
}

describe('attentionItems', () => {
  it('should give each alert its chip and action', () => {
    const items = attentionItems(
      [
        alert('bp', 'high-systolic-bp'),
        alert('late', 'prior-auth-decision-overdue'),
        alert('docs', 'prior-auth-document-request'),
        alert('done', 'prior-auth-decision'),
      ],
      [],
    );

    expect(items.map((item) => [item.chip, item.action])).toEqual([
      ['High BP', 'acknowledge'],
      ['Decision overdue', 'view-order'],
      ['Document request', 'attach'],
      ['Prior authorization', 'acknowledge'],
    ]);
  });

  it('should cope with an alert without a patient or a reason', () => {
    const late = alert('late', 'prior-auth-decision-overdue');
    late.alert.patientId = null;
    late.alert.reason = null;

    const [item] = attentionItems([late], []);

    expect(item.title).toBe('Alert');
    expect(item.action).toBe('acknowledge');
  });

  it('should add the orders that need action', () => {
    const items = attentionItems(
      [],
      [
        order('a', 'CONTINUE_DOCUMENTATION', null, 3),
        order('b', 'SUBMIT_PRIOR_AUTH'),
        order('c', 'ATTACH_DOCUMENTS', 'flag'),
        order('d', 'ATTACH_DOCUMENTS'),
        order('e', 'VIEW'),
      ],
    );

    expect(items.map((item) => item.action)).toEqual([
      'continue',
      'submit',
      'attach',
      'view-order',
    ]);
    expect(items[0].detail).toBe(
      'Ramon Castillo · Glucose monitor · 3 answered',
    );
    expect(items[1].detail).toBe('Ramon Castillo · Glucose monitor');
  });

  it('should list a document request once', () => {
    const items = attentionItems(
      [alert('flag', 'prior-auth-document-request')],
      [order('c', 'ATTACH_DOCUMENTS', 'flag')],
    );

    expect(items).toHaveLength(1);
  });
});
