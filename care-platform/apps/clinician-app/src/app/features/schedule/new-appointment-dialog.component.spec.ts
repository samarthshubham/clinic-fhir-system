import { HttpErrorResponse } from '@angular/common/http';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { MAT_DIALOG_DATA, MatDialogRef } from '@angular/material/dialog';
import { Subject, of } from 'rxjs';
import { PatientService } from '@features/patients/services/patient.service';
import { CpNewAppointmentDialogComponent } from './new-appointment-dialog.component';
import { ScheduleService } from './schedule.service';

const patient = { id: 'p1', name: 'Priya Nair', dob: '1992-07-28' };

describe('CpNewAppointmentDialogComponent', () => {
  let booking: Subject<{ id: string }>;
  let schedule: { book: ReturnType<typeof vi.fn> };
  let patients: { getPatients: ReturnType<typeof vi.fn> };
  let dialogRef: { close: ReturnType<typeof vi.fn> };
  let fixture: ComponentFixture<CpNewAppointmentDialogComponent>;

  async function render(practitionerId: string | null = 'user-clinician') {
    booking = new Subject();
    schedule = { book: vi.fn(() => booking) };
    patients = { getPatients: vi.fn(() => of([patient])) };
    dialogRef = { close: vi.fn() };
    await TestBed.configureTestingModule({
      imports: [CpNewAppointmentDialogComponent],
      providers: [
        {
          provide: MAT_DIALOG_DATA,
          useValue: { day: '2026-12-23', practitionerId },
        },
        { provide: MatDialogRef, useValue: dialogRef },
        { provide: ScheduleService, useValue: schedule },
        { provide: PatientService, useValue: patients },
      ],
    }).compileComponents();
    fixture = TestBed.createComponent(CpNewAppointmentDialogComponent);
    await fixture.whenStable();
  }

  const element = (): HTMLElement => fixture.nativeElement;

  async function type(name: string, value: string): Promise<void> {
    const input = element().querySelector<HTMLInputElement>(
      `input[formcontrolname="${name}"]`,
    )!;
    input.value = value;
    input.dispatchEvent(new Event('input'));
    await fixture.whenStable();
  }

  async function submit(): Promise<void> {
    element().querySelector('form')!.dispatchEvent(new Event('submit'));
    await fixture.whenStable();
  }

  function pick(): void {
    fixture.componentInstance['form'].controls.patient.setValue(
      patient as never,
    );
  }

  it('should not book until a patient is picked from the list', async () => {
    await render();
    await type('patient', 'Priya');

    await submit();

    expect(schedule.book).not.toHaveBeenCalled();
    expect(element().textContent).toContain('Choose a patient from the list');
  });

  it('should book the slot with the signed-in clinician', async () => {
    await render();
    pick();
    await type('time', '23:45');
    await type('reason', ' Follow-up ');

    await submit();

    expect(schedule.book).toHaveBeenCalledWith({
      patientId: 'p1',
      practitionerId: 'user-clinician',
      start: '2026-12-23T23:45:00',
      end: '2026-12-24T00:15:00',
      description: 'Follow-up',
      status: 'booked',
    });
    booking.next({ id: 'a1' });
    expect(dialogRef.close).toHaveBeenCalledWith('2026-12-23');
  });

  it('should book without a clinician when there is none to offer', async () => {
    await render(null);
    pick();

    await submit();

    expect(element().querySelector('mat-checkbox')).toBeNull();
    expect(schedule.book.mock.calls[0][0]).toMatchObject({
      practitionerId: null,
      description: null,
    });
  });

  it('should show why booking failed', async () => {
    await render();
    pick();

    await submit();
    booking.error(
      new HttpErrorResponse({ status: 422, error: { message: 'Rejected' } }),
    );
    await fixture.whenStable();

    expect(element().querySelector('[role="alert"]')?.textContent?.trim()).toBe(
      'Rejected',
    );
    expect(dialogRef.close).not.toHaveBeenCalled();
  });

  it('should fall back to a generic booking error', async () => {
    await render();
    pick();

    await submit();
    booking.error(new HttpErrorResponse({ status: 0 }));
    await fixture.whenStable();

    expect(element().textContent).toContain('Could not book the appointment');
  });

  it('should display a picked patient by name', async () => {
    await render();
    const display = fixture.componentInstance['patientName'];

    expect(display(patient as never)).toBe('Priya Nair');
    expect(display('Pri')).toBe('Pri');
    expect(display(null)).toBe('');
  });
});
