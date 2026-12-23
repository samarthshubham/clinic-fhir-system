import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import {
  AbstractControl,
  FormControl,
  FormGroup,
  ReactiveFormsModule,
  ValidationErrors,
  Validators,
} from '@angular/forms';
import { MatAutocompleteModule } from '@angular/material/autocomplete';
import { MatButtonModule } from '@angular/material/button';
import { MatCheckboxModule } from '@angular/material/checkbox';
import {
  MAT_DIALOG_DATA,
  MatDialogModule,
  MatDialogRef,
} from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import {
  Subject,
  catchError,
  debounceTime,
  distinctUntilChanged,
  exhaustMap,
  filter,
  map,
  of,
  startWith,
  switchMap,
  tap,
} from 'rxjs';
import { PatientListItem } from '@features/patients/models/patient-list-item.model';
import { PatientService } from '@features/patients/services/patient.service';
import { NewAppointmentRequest } from './schedule.model';
import { ScheduleService } from './schedule.service';

export interface NewAppointmentDialogData {
  day: string;
  practitionerId: string | null;
}

type SaveState =
  | { status: 'idle' }
  | { status: 'saving' }
  | { status: 'error'; message: string };

function patientPicked(control: AbstractControl): ValidationErrors | null {
  return typeof control.value === 'object' && control.value
    ? null
    : { required: true };
}

function endTime(day: string, time: string, minutes: number): string {
  const end = new Date(`${day}T${time}:00`);
  end.setMinutes(end.getMinutes() + minutes);
  const two = (value: number) => String(value).padStart(2, '0');
  return `${end.getFullYear()}-${two(end.getMonth() + 1)}-${two(end.getDate())}T${two(end.getHours())}:${two(end.getMinutes())}:00`;
}

@Component({
  selector: 'cp-new-appointment-dialog',
  imports: [
    ReactiveFormsModule,
    MatAutocompleteModule,
    MatButtonModule,
    MatCheckboxModule,
    MatDialogModule,
    MatFormFieldModule,
    MatInputModule,
    MatSelectModule,
  ],
  templateUrl: './new-appointment-dialog.component.html',
  styleUrl: './new-appointment-dialog.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CpNewAppointmentDialogComponent {
  protected readonly data = inject<NewAppointmentDialogData>(MAT_DIALOG_DATA);
  private readonly dialogRef =
    inject<MatDialogRef<CpNewAppointmentDialogComponent, string>>(MatDialogRef);
  private readonly patientService = inject(PatientService);
  private readonly schedule = inject(ScheduleService);
  private readonly submit$ = new Subject<NewAppointmentRequest>();

  protected readonly lengths = [15, 30, 45, 60];

  protected readonly form = new FormGroup({
    patient: new FormControl<PatientListItem | string>('', {
      nonNullable: true,
      validators: [patientPicked],
    }),
    day: new FormControl(this.data.day, {
      nonNullable: true,
      validators: [Validators.required],
    }),
    time: new FormControl('09:00', {
      nonNullable: true,
      validators: [Validators.required],
    }),
    minutes: new FormControl(30, { nonNullable: true }),
    reason: new FormControl('', { nonNullable: true }),
    withMe: new FormControl(true, { nonNullable: true }),
  });

  protected readonly matches = toSignal(
    this.form.controls.patient.valueChanges.pipe(
      startWith(''),
      filter((value): value is string => typeof value === 'string'),
      debounceTime(250),
      distinctUntilChanged(),
      switchMap((name) =>
        this.patientService
          .getPatients(name.trim())
          .pipe(catchError(() => of(null))),
      ),
    ),
    { initialValue: [] as PatientListItem[] },
  );

  protected readonly state = toSignal(
    this.submit$.pipe(
      exhaustMap((request) =>
        this.schedule.book(request).pipe(
          tap(() => this.dialogRef.close(request.start.slice(0, 10))),
          map((): SaveState => ({ status: 'idle' })),
          catchError((error) => of(this.failure(error))),
          startWith<SaveState>({ status: 'saving' }),
        ),
      ),
    ),
    { initialValue: { status: 'idle' } as SaveState },
  );

  protected readonly patientName = (
    patient: PatientListItem | string | null,
  ): string =>
    typeof patient === 'string' || !patient ? (patient ?? '') : patient.name;

  submit(): void {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }
    const value = this.form.getRawValue();
    this.submit$.next({
      patientId: (value.patient as PatientListItem).id,
      practitionerId: value.withMe ? this.data.practitionerId : null,
      start: `${value.day}T${value.time}:00`,
      end: endTime(value.day, value.time, value.minutes),
      description: value.reason.trim() || null,
      status: 'booked',
    });
  }

  private failure(error: unknown): SaveState {
    const serverMessage =
      error instanceof HttpErrorResponse ? error.error?.message : undefined;
    return {
      status: 'error',
      message:
        typeof serverMessage === 'string'
          ? serverMessage
          : 'Could not book the appointment. Try again.',
    };
  }
}
