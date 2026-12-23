import type { CoverageInformation } from '@features/dashboard/dashboard.model';
import type { PriorAuthStatus } from '@features/dashboard/prior-auth.service';

export type WorklistView =
  | 'needs-action'
  | 'awaiting-payer'
  | 'open'
  | 'completed';

export type NextStep =
  | 'CONTINUE_DOCUMENTATION'
  | 'SUBMIT_PRIOR_AUTH'
  | 'ATTACH_DOCUMENTS'
  | 'VIEW';

export interface WorklistDocumentation {
  status: 'NOT_NEEDED' | 'NOT_STARTED' | 'IN_PROGRESS' | 'COMPLETE';
  answeredCount: number | null;
}

export interface WorklistPriorAuth {
  status: 'NOT_NEEDED' | 'NOT_SENT' | PriorAuthStatus;
  decisionDueAt: string | null;
  overdue: boolean;
  authorizationNumber: string | null;
  documentsRequestedOn: string | null;
  documentRequestAlertId: string | null;
}

export interface WorklistItem {
  orderId: string;
  patientId: string | null;
  patientName: string | null;
  display: string | null;
  codeSystem: string | null;
  code: string | null;
  category: string | null;
  status: string;
  priority: string | null;
  authoredOn: string | null;
  coverage: CoverageInformation | null;
  documentation: WorklistDocumentation;
  priorAuth: WorklistPriorAuth;
  nextStep: NextStep;
}

export interface WorklistCounts {
  needsAction: number;
  awaitingPayer: number;
  open: number;
  completed: number;
}

export interface Worklist {
  items: WorklistItem[];
  counts: WorklistCounts;
}
