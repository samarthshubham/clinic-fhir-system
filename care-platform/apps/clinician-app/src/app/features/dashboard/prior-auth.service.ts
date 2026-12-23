import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type {
  DocumentChoice,
  DocumentSelection,
} from '@shared/cp-document-picker/cp-document-picker.component';

export type PriorAuthStatus =
  | 'SUBMITTED'
  | 'PENDED'
  | 'DOCUMENTS_REQUESTED'
  | 'APPROVED'
  | 'DENIED'
  | 'NOT_REQUIRED'
  | 'MIXED';

export const PRIOR_AUTH_STATUS_LABEL: Record<PriorAuthStatus, string> = {
  SUBMITTED: 'Submitted',
  PENDED: 'Pended',
  DOCUMENTS_REQUESTED: 'Documents requested',
  APPROVED: 'Approved',
  DENIED: 'Denied',
  NOT_REQUIRED: 'Not required',
  MIXED: 'Decision updated',
};

export interface PriorAuthResponse {
  orderId: string;
  status: PriorAuthStatus;
  authorizationNumber: string | null;
  denialReasonCode: string | null;
  denialReason: string | null;
  decisionDueAt?: string | null;
  payerName?: string | null;
}

export type TrackedPriorAuth = PriorAuthResponse & { overdue: boolean };

export interface OverduePriorAuth {
  orderId: string;
  orderName: string;
  decisionDueAt: string;
}

interface BillingCode {
  system: string;
  code: string;
}

export interface PriorAuthRequest {
  orderId: string;
  service: BillingCode | null;
  placeOfService: string;
  serviceCategory: string;
  diagnoses: BillingCode[];
  documents?: DocumentSelection[];
}

@Injectable({ providedIn: 'root' })
export class PriorAuthService {
  private readonly http = inject(HttpClient);

  list(patientId: string) {
    return this.http.get<PriorAuthResponse[]>('/api/prior-auths', {
      params: { patientId },
    });
  }

  documentChoices(orderId: string) {
    return this.http.get<DocumentChoice[]>(
      `/api/prior-auths/${encodeURIComponent(orderId)}/documents`,
    );
  }

  submit(request: PriorAuthRequest) {
    return this.http.post<PriorAuthResponse>('/api/prior-auths', request);
  }
}
