import { CoverageBadge } from './crd-coverage';
import type { PriorAuthStatus, TrackedPriorAuth } from './prior-auth.service';

const CHIPS: Record<PriorAuthStatus, CoverageBadge> = {
  SUBMITTED: { label: 'PA submitted', tone: 'warning' },
  PENDED: { label: 'PA pended', tone: 'warning' },
  DOCUMENTS_REQUESTED: { label: 'Docs requested', tone: 'info' },
  APPROVED: { label: 'Approved', tone: 'success' },
  DENIED: { label: 'Denied', tone: 'critical' },
  NOT_REQUIRED: { label: 'PA not required', tone: 'success' },
  MIXED: { label: 'Decision updated', tone: 'info' },
};

export function priorAuthChip(auth: TrackedPriorAuth): CoverageBadge {
  return auth.overdue
    ? { label: 'PA overdue', tone: 'critical' }
    : CHIPS[auth.status];
}
