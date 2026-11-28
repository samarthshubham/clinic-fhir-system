import { formatDate } from '@angular/common';
import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import {
  FormControl,
  FormGroup,
  ReactiveFormsModule,
  Validators,
} from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import {
  MAT_DIALOG_DATA,
  MatDialogModule,
  MatDialogRef,
} from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import {
  Subject,
  catchError,
  distinctUntilChanged,
  exhaustMap,
  map,
  of,
  startWith,
  switchMap,
  tap,
  timer,
} from 'rxjs';
import {
  FormularyResponse,
  MedicationRequest,
  MedicationService,
} from '@features/dashboard/medication.service';

type LookupState =
  | { status: 'idle' | 'loading' | 'error' }
  | { status: 'ready'; data: FormularyResponse };

@Component({
  selector: 'cp-medication-dialog',
  imports: [
    ReactiveFormsModule,
    MatButtonModule,
    MatDialogModule,
    MatFormFieldModule,
    MatInputModule,
  ],
  templateUrl: './cp-medication-dialog.component.html',
  styleUrl: './cp-medication-dialog.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CpMedicationDialogComponent {
  private readonly data = inject<{ patientId: string }>(MAT_DIALOG_DATA);
  private readonly dialogRef =
    inject<MatDialogRef<CpMedicationDialogComponent, boolean>>(MatDialogRef);
  private readonly medications = inject(MedicationService);
  private readonly submissions = new Subject<MedicationRequest>();

  protected readonly form = new FormGroup({
    medicationName: new FormControl('', {
      nonNullable: true,
      validators: [
        Validators.required,
        Validators.pattern(/\S/),
        Validators.maxLength(120),
      ],
    }),
    dosageText: new FormControl('', { nonNullable: true }),
    startDate: new FormControl(formatDate(new Date(), 'yyyy-MM-dd', 'en-US'), {
      nonNullable: true,
      validators: [Validators.required],
    }),
  });

  protected readonly lookup = toSignal(
    this.form.controls.medicationName.valueChanges.pipe(
      map((name) => name.trim()),
      distinctUntilChanged(),
      switchMap((name) =>
        name.length < 2 || this.form.controls.medicationName.invalid
          ? of<LookupState>({ status: 'idle' })
          : timer(250).pipe(
              switchMap(() =>
                this.medications.lookup(this.data.patientId, name),
              ),
              map((data): LookupState => ({ status: 'ready', data })),
              catchError(() => of<LookupState>({ status: 'error' })),
              startWith<LookupState>({ status: 'loading' }),
            ),
      ),
    ),
    { initialValue: { status: 'idle' } as LookupState },
  );

  protected readonly saveState = toSignal(
    this.submissions.pipe(
      exhaustMap((request) =>
        this.medications.record(request).pipe(
          tap(() => this.dialogRef.close(true)),
          map(() => 'idle' as const),
          catchError(() => of('error' as const)),
          startWith('saving' as const),
        ),
      ),
    ),
    { initialValue: 'idle' as const },
  );

  submit(): void {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }
    const { medicationName, dosageText, startDate } = this.form.getRawValue();
    this.submissions.next({
      patientId: this.data.patientId,
      medicationName: medicationName.trim(),
      status: 'active',
      dosageText: dosageText.trim() || null,
      startDate,
    });
  }
}
