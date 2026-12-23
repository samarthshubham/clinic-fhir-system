export type AppointmentStatus =
  | 'proposed'
  | 'pending'
  | 'booked'
  | 'arrived'
  | 'fulfilled'
  | 'cancelled'
  | 'noshow'
  | 'entered-in-error'
  | 'checked-in'
  | 'waitlist';

export interface ScheduledAppointment {
  id: string;
  patientId: string | null;
  practitionerId: string | null;
  start: string | null;
  end: string | null;
  description: string | null;
  status: AppointmentStatus | null;
  patientName: string | null;
  mrn: string | null;
  coverageStatus: 'active' | null;
}

export interface SchedulePage {
  items: ScheduledAppointment[];
  total: number;
}

export interface NewAppointmentRequest {
  patientId: string;
  practitionerId: string | null;
  start: string;
  end: string;
  description: string | null;
  status: 'booked';
}
