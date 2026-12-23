import { NamedAlert } from '@features/inbox/alert-patients';
import { WorklistItem } from '@features/orders/orders.model';

export type ActionKind =
  | 'acknowledge'
  | 'view-order'
  | 'attach'
  | 'continue'
  | 'submit';

export interface AttentionItem {
  key: string;
  tone: 'critical' | 'warning' | 'info';
  chip: string;
  title: string;
  patientId: string | null;
  detail: string;
  raisedAt: string | null;
  action: ActionKind;
  alertId: string | null;
  order: WorklistItem | null;
}

export function attentionItems(
  alerts: NamedAlert[],
  orders: WorklistItem[],
): AttentionItem[] {
  const listedAlerts = new Set(alerts.map(({ alert }) => alert.id));
  return [
    ...alerts.map(fromAlert),
    ...orders
      .filter(
        (order) =>
          order.nextStep !== 'VIEW' &&
          !(
            order.nextStep === 'ATTACH_DOCUMENTS' &&
            listedAlerts.has(order.priorAuth.documentRequestAlertId ?? '')
          ),
      )
      .map(fromOrder),
  ];
}

function fromAlert({ alert, patientName }: NamedAlert): AttentionItem {
  const base = {
    key: `alert-${alert.id}`,
    title: alert.reason ?? 'Alert',
    patientId: alert.patientId,
    detail: patientName,
    raisedAt: alert.raisedAt,
    alertId: alert.id,
    order: null,
  };
  switch (alert.type) {
    case 'prior-auth-document-request':
      return {
        ...base,
        tone: 'info',
        chip: 'Document request',
        action: 'attach',
      };
    case 'prior-auth-decision-overdue':
      return {
        ...base,
        tone: 'critical',
        chip: 'Decision overdue',
        action: alert.patientId ? 'view-order' : 'acknowledge',
      };
    case 'prior-auth-decision':
      return {
        ...base,
        tone: 'info',
        chip: 'Prior authorization',
        action: 'acknowledge',
      };
    default:
      return {
        ...base,
        tone: 'critical',
        chip: 'High BP',
        action: 'acknowledge',
      };
  }
}

function fromOrder(order: WorklistItem): AttentionItem {
  const answered = order.documentation.answeredCount;
  const base = {
    key: `order-${order.orderId}`,
    patientId: order.patientId,
    detail: [
      order.patientName ?? 'Unknown patient',
      order.display ?? 'Unnamed order',
      order.nextStep === 'CONTINUE_DOCUMENTATION' && answered !== null
        ? `${answered} answered`
        : null,
    ]
      .filter(Boolean)
      .join(' · '),
    raisedAt: null,
    alertId: order.priorAuth.documentRequestAlertId,
    order,
  };
  switch (order.nextStep) {
    case 'CONTINUE_DOCUMENTATION':
      return {
        ...base,
        tone: 'warning',
        chip: 'Documentation',
        title: 'Order documentation not finished',
        action: 'continue',
      };
    case 'SUBMIT_PRIOR_AUTH':
      return {
        ...base,
        tone: 'warning',
        chip: 'Prior authorization',
        title: 'Prior authorization not sent',
        action: 'submit',
      };
    default:
      return {
        ...base,
        tone: 'info',
        chip: 'Document request',
        title: 'Payer asked for documents',
        action: order.priorAuth.documentRequestAlertId
          ? 'attach'
          : 'view-order',
      };
  }
}
