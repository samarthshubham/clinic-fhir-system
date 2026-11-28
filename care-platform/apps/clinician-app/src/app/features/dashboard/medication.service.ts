import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';

export interface FormularyDrug {
  name: string;
  tiers: string[];
  priorAuthorization: boolean | null;
  quantityLimit: boolean | null;
  quantityLimitDetails: string[];
}

export interface FormularyResponse {
  planName: string | null;
  drugs: FormularyDrug[];
}

export interface MedicationRequest {
  patientId: string;
  medicationName: string;
  status: 'active';
  dosageText: string | null;
  startDate: string;
}

@Injectable({ providedIn: 'root' })
export class MedicationService {
  private readonly http = inject(HttpClient);

  lookup(patientId: string, drugName: string) {
    return this.http.get<FormularyResponse>('/api/formulary', {
      params: { patientId, drugName },
    });
  }

  record(request: MedicationRequest) {
    return this.http.post('/api/medications', request);
  }
}
