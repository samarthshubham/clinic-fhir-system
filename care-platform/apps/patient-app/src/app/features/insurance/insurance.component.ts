import { CurrencyPipe, DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { toObservable, toSignal } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { InsuranceOverview } from '@shared/models/patient-app.models';
import { PatientAppService } from '@shared/services/patient-app.service';
import { PatientSelectService } from '@shared/services/patient-select.service';
import {
  catchError,
  combineLatest,
  map,
  of,
  startWith,
  Subject,
  switchMap,
} from 'rxjs';

type InsuranceView =
  | { kind: 'loading' | 'error' }
  | { kind: 'ready'; insurance: InsuranceOverview };

@Component({
  selector: 'cp-insurance',
  templateUrl: './insurance.component.html',
  styleUrl: './insurance.component.scss',
  imports: [
    CurrencyPipe,
    DatePipe,
    MatButtonModule,
    MatCardModule,
    MatProgressBarModule,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CpInsuranceComponent {
  private readonly patientService = inject(PatientAppService);
  private readonly patientId = toObservable(
    inject(PatientSelectService).selectedId,
  );
  private readonly reload = new Subject<void>();

  readonly view = toSignal(
    combineLatest([
      this.patientId,
      this.reload.pipe(startWith(undefined)),
    ]).pipe(
      switchMap(([patientId]) =>
        patientId
          ? this.patientService.getInsurance(patientId).pipe(
              map((insurance): InsuranceView => ({ kind: 'ready', insurance })),
              catchError(() => of<InsuranceView>({ kind: 'error' })),
              startWith<InsuranceView>({ kind: 'loading' }),
            )
          : of<InsuranceView>({ kind: 'error' }),
      ),
    ),
    { initialValue: { kind: 'loading' } },
  );

  readonly coverageLabels: Partial<Record<string, string>> = {
    active: 'Active',
    cancelled: 'Cancelled',
    draft: 'Draft',
    inactive: 'Inactive',
  };

  readonly authorizationLabels: Partial<Record<string, string>> = {
    approved: 'Approved',
    'partially-approved': 'Partially approved',
    denied: 'Denied',
    pending: 'Pending',
    'not-required': 'No authorization required',
    cancelled: 'Cancelled',
    mixed: 'Multiple decisions',
  };

  readonly claimLabels: Partial<Record<string, string>> = {
    queued: 'Pending',
    complete: 'Processed',
    error: 'Processing error',
    partial: 'Partially processed',
    cancelled: 'Cancelled',
  };

  retry(): void {
    this.reload.next();
  }
}
