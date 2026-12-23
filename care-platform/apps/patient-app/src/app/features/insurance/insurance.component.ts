import { CurrencyPipe, DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { toObservable, toSignal } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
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

interface AuthorizationStatus {
  label: string;
  pill: string;
  sentence: string;
}

type InsuranceView =
  | { kind: 'loading' | 'error' }
  | { kind: 'ready'; insurance: InsuranceOverview };

@Component({
  selector: 'cp-insurance',
  templateUrl: './insurance.component.html',
  styleUrl: './insurance.component.scss',
  imports: [CurrencyPipe, DatePipe, MatButtonModule, MatProgressBarModule],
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

  readonly authorizationStatuses: Partial<Record<string, AuthorizationStatus>> =
    {
      approved: {
        label: 'Approved',
        pill: 'pa-pill-ok',
        sentence: 'Your insurer approved this request.',
      },
      'partially-approved': {
        label: 'Partially approved',
        pill: 'pa-pill-warn',
        sentence: 'Your insurer approved part of this request.',
      },
      denied: {
        label: 'Denied',
        pill: 'pa-pill-crit',
        sentence: 'Your insurer did not approve this request.',
      },
      pending: {
        label: 'Pending',
        pill: 'pa-pill-warn',
        sentence: 'Your insurer is reviewing this request.',
      },
      'not-required': {
        label: 'No authorization required',
        pill: 'pa-pill-ok',
        sentence: 'Your plan does not need to approve this.',
      },
      cancelled: {
        label: 'Cancelled',
        pill: 'pa-pill-muted',
        sentence: 'This request was cancelled.',
      },
      mixed: {
        label: 'Multiple decisions',
        pill: 'pa-pill-warn',
        sentence: 'Your insurer decided parts of this request differently.',
      },
    };

  readonly unknownAuthorizationStatus: AuthorizationStatus = {
    label: 'Decision unavailable',
    pill: 'pa-pill-muted',
    sentence: 'Your insurer has not shared a decision.',
  };

  readonly claimPills: Partial<Record<string, string>> = {
    queued: 'pa-pill-warn',
    complete: 'pa-pill-ok',
    error: 'pa-pill-crit',
    partial: 'pa-pill-warn',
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
