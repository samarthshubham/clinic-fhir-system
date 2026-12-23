import { Observable, catchError, forkJoin, map, of } from 'rxjs';
import { AlertResponse } from '@core/alert.models';
import { PatientService } from '@features/patients/services/patient.service';

export interface NamedAlert {
  alert: AlertResponse;
  patientName: string;
}

export function withPatientNames(
  patients: PatientService,
  alerts: AlertResponse[],
): Observable<NamedAlert[]> {
  const patientIds = [
    ...new Set(alerts.map((alert) => alert.patientId).filter(Boolean)),
  ] as string[];
  if (patientIds.length === 0) {
    return of(
      alerts.map((alert) => ({ alert, patientName: 'Unknown patient' })),
    );
  }
  return forkJoin(
    patientIds.map((id) =>
      patients.getPatient(id).pipe(
        map(
          (patient) =>
            [patient.firstName, patient.lastName].filter(Boolean).join(' ') ||
            `Patient ${id}`,
        ),
        catchError(() => of(`Patient ${id}`)),
        map((name) => [id, name] as const),
      ),
    ),
  ).pipe(
    map((entries) => new Map(entries)),
    map((names) =>
      alerts.map((alert) => ({
        alert,
        patientName: alert.patientId
          ? (names.get(alert.patientId) ?? `Patient ${alert.patientId}`)
          : 'Unknown patient',
      })),
    ),
  );
}
