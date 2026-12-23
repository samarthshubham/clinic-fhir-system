import { DataTable, Given } from '@cucumber/cucumber';
import { apiClient } from '../support/api-client';
import { localDay } from '../support/date-helpers';
import { SeedWorld } from '../support/world';

const CLINICIAN = 'user-clinician';
const STATUS_PATH: Record<string, string[]> = {
  booked: [],
  arrived: ['arrived'],
  fulfilled: ['arrived', 'fulfilled'],
};

const clockTime = (minutesAfterMidnight: number): string =>
  [Math.floor(minutesAfterMidnight / 60), minutesAfterMidnight % 60]
    .map((part) => String(part).padStart(2, '0'))
    .join(':');

Given(
  "today's visits are booked:",
  { timeout: 120_000 },
  async function (this: SeedWorld, table: DataTable) {
    const day = localDay();
    for (const visit of table.hashes()) {
      const steps = STATUS_PATH[visit['status']];
      if (!steps) throw new Error(`Unknown visit status ${visit['status']}`);
      const [hours, minutes] = visit['time'].split(':').map(Number);
      const end = hours * 60 + minutes + Number(visit['minutes']);
      await apiClient.removeAppointments(
        visit['patientId'],
        visit['description'],
      );
      const { id } = await apiClient.createAppointment({
        patientId: visit['patientId'],
        practitionerId: CLINICIAN,
        start: `${day}T${visit['time']}:00`,
        end: `${day}T${clockTime(end)}:00`,
        description: visit['description'],
        status: 'booked',
      });
      for (const status of steps) {
        await apiClient.changeAppointmentStatus(id, status);
      }
      this.log(`Booked today's visit for ${visit['patientId']} (${id})`);
    }
  },
);
