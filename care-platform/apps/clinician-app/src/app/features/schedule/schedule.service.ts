import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import {
  AppointmentStatus,
  NewAppointmentRequest,
  SchedulePage,
} from './schedule.model';

@Injectable({ providedIn: 'root' })
export class ScheduleService {
  private readonly http = inject(HttpClient);

  list(from: string, to: string, practitionerId: string | null) {
    let params = new HttpParams().set('from', from).set('to', to);
    if (practitionerId) params = params.set('practitionerId', practitionerId);
    return this.http.get<SchedulePage>('/api/appointments', { params });
  }

  book(request: NewAppointmentRequest) {
    return this.http.post<{ id: string }>('/api/appointments', request);
  }

  changeStatus(id: string, status: AppointmentStatus) {
    return this.http.post<unknown>(
      `/api/appointments/${encodeURIComponent(id)}/status`,
      { status },
    );
  }
}
