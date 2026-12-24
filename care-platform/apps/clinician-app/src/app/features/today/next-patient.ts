import {
  SnapshotResponse,
  TimelineEvent,
} from '@features/dashboard/dashboard.model';
import { PRIOR_AUTH_STATUS_LABEL } from '@features/dashboard/prior-auth.service';
import { WorklistItem } from '@features/orders/orders.model';
import { PatientResponse } from '@features/patients/models/patient-response.model';
import { ScheduledAppointment } from '@features/schedule/schedule.model';

export interface PendingAuthorization {
  orderName: string;
  status: string;
  decisionDueAt: string | null;
  overdue: boolean;
}

export interface NextPatientDetails {
  about: string;
  bloodPressure: { reading: string; date: string } | null;
  lastNote: { text: string; date: string } | null;
  pending: PendingAuthorization[];
  failed: boolean;
}

export function nextVisit(
  visits: ScheduledAppointment[],
  now: Date,
): ScheduledAppointment | null {
  const booked = visits.filter((visit) => visit.status === 'booked');
  return (
    visits.find((visit) => visit.status === 'arrived') ??
    booked.find((visit) => visit.start && new Date(visit.start) >= now) ??
    booked[booked.length - 1] ??
    null
  );
}

export function age(dateOfBirth: string, today: Date): number {
  const [year, month, day] = dateOfBirth.split('-').map(Number);
  const hadBirthday =
    today.getMonth() + 1 > month ||
    (today.getMonth() + 1 === month && today.getDate() >= day);
  return today.getFullYear() - year - (hadBirthday ? 0 : 1);
}

export function nextPatientDetails(
  patientId: string,
  sources: {
    patient: PatientResponse | null;
    snapshot: SnapshotResponse | null;
    timeline: TimelineEvent[] | null;
    orders: WorklistItem[] | null;
  },
  today: Date,
): NextPatientDetails {
  const { patient, snapshot, timeline, orders } = sources;
  const about = [
    patient?.dateOfBirth ? String(age(patient.dateOfBirth, today)) : null,
    patient?.gender ? patient.gender.charAt(0).toUpperCase() : null,
    snapshot?.coverage?.planName,
  ]
    .filter(Boolean)
    .join(' · ');
  const systolic = snapshot?.latestVitals?.systolicBp;
  const diastolic = snapshot?.latestVitals?.diastolicBp;
  const visit = timeline?.find((event) => event.type === 'encounter');
  const note = visit?.note ?? visit?.chiefComplaint;
  return {
    about,
    bloodPressure:
      systolic?.value != null && diastolic?.value != null
        ? {
            reading: `${systolic.value}/${diastolic.value}`,
            date: systolic.date,
          }
        : null,
    lastNote: visit && note ? { text: note, date: visit.date } : null,
    pending: (orders ?? [])
      .filter((order) => order.patientId === patientId)
      .flatMap((order) => {
        const { status, decisionDueAt, overdue } = order.priorAuth;
        return status === 'SUBMITTED' ||
          status === 'PENDED' ||
          status === 'DOCUMENTS_REQUESTED'
          ? [
              {
                orderName: order.display ?? 'Unnamed order',
                status: PRIOR_AUTH_STATUS_LABEL[status],
                decisionDueAt,
                overdue,
              },
            ]
          : [];
      }),
    failed: !patient || !snapshot || !timeline || !orders,
  };
}
