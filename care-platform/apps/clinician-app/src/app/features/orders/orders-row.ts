import { CoverageBadge, coverageBadge } from '@features/dashboard/crd-coverage';
import { priorAuthChip } from '@features/dashboard/prior-auth-chip';
import {
  WorklistDocumentation,
  WorklistItem,
  WorklistPriorAuth,
} from './orders.model';

export type ChipTone = CoverageBadge['tone'] | 'mute';

export interface Chip {
  label: string;
  tone: ChipTone;
}

const CODE_SYSTEMS: Record<string, string> = {
  'http://www.ama-assn.org/go/cpt': 'CPT',
  'http://www.cms.gov/Medicare/Coding/HCPCSReleaseCodeSets': 'HCPCS',
  'http://loinc.org': 'LOINC',
  'http://snomed.info/sct': 'SNOMED',
};

const PRIORITY_TONES: Record<string, ChipTone> = {
  stat: 'critical',
  asap: 'warning',
  urgent: 'warning',
};

export interface WorklistRow {
  item: WorklistItem;
  name: string;
  patient: string;
  code: string | null;
  priority: Chip;
  coverage: Chip;
  documentation: Chip;
  priorAuth: Chip;
}

export function toRow(item: WorklistItem): WorklistRow {
  const priority = item.priority ?? 'routine';
  return {
    item,
    name: item.display ?? 'Unnamed order',
    patient: item.patientName ?? 'Unknown patient',
    code: codeLabel(item),
    priority: { label: priority, tone: PRIORITY_TONES[priority] ?? 'mute' },
    coverage: coverageBadge(item.coverage),
    documentation: documentationChip(item.documentation),
    priorAuth: authorizationChip(item.priorAuth),
  };
}

function codeLabel(item: WorklistItem): string | null {
  if (!item.code) return null;
  const system = item.codeSystem ? CODE_SYSTEMS[item.codeSystem] : undefined;
  return system ? `${system} ${item.code}` : item.code;
}

function documentationChip(documentation: WorklistDocumentation): Chip {
  switch (documentation.status) {
    case 'COMPLETE':
      return { label: 'Complete', tone: 'success' };
    case 'IN_PROGRESS':
      return {
        label: `In progress · ${documentation.answeredCount ?? 0} answered`,
        tone: 'warning',
      };
    case 'NOT_STARTED':
      return { label: 'Not started', tone: 'warning' };
    default:
      return { label: 'Not needed', tone: 'mute' };
  }
}

function authorizationChip(auth: WorklistPriorAuth): Chip {
  if (auth.status === 'NOT_NEEDED')
    return { label: 'Not needed', tone: 'mute' };
  if (auth.status === 'NOT_SENT') return { label: 'Not sent', tone: 'mute' };
  return priorAuthChip({
    orderId: '',
    status: auth.status,
    overdue: auth.overdue,
    authorizationNumber: auth.authorizationNumber,
    denialReason: null,
    denialReasonCode: null,
  });
}
