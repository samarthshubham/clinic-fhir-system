import { DecimalPipe } from '@angular/common';
import { HttpClient } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { EmptyStateComponent } from '@shared/empty-state/empty-state.component';
import {
  FilterPill,
  FilterPillsComponent,
} from '@shared/filter-pills/filter-pills.component';
import { BehaviorSubject, catchError, of, startWith, switchMap } from 'rxjs';

type Period = '7d' | '30d' | '90d';

interface Outcome {
  count: number;
  percent: number;
}

interface PriorAuthMetrics {
  period: Period;
  total: number;
  approved: Outcome;
  denied: Outcome;
  pended: Outcome;
  medianDecisionSeconds: number | null;
}

@Component({
  selector: 'cp-metrics',
  imports: [
    DecimalPipe,
    EmptyStateComponent,
    FilterPillsComponent,
    MatButtonModule,
    MatCardModule,
    MatProgressBarModule,
  ],
  templateUrl: './metrics.component.html',
  styleUrl: './metrics.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CpMetricsComponent {
  private readonly http = inject(HttpClient);
  private readonly period = new BehaviorSubject<Period>('30d');

  readonly periods: readonly FilterPill<Period>[] = [
    { value: '7d', label: '7d', ariaLabel: 'Last 7 days' },
    { value: '30d', label: '30d', ariaLabel: 'Last 30 days' },
    { value: '90d', label: '90d', ariaLabel: 'Last 90 days' },
  ];
  readonly outcomes = [
    { key: 'approved', label: 'Approved' },
    { key: 'denied', label: 'Denied' },
    { key: 'pended', label: 'Pended' },
  ] as const;
  readonly selectedPeriod = toSignal(this.period, { requireSync: true });
  readonly metrics = toSignal(
    this.period.pipe(
      switchMap((period) =>
        this.http
          .get<PriorAuthMetrics>('/api/metrics/prior-auth', {
            params: { period },
          })
          .pipe(
            catchError(() => of('error' as const)),
            startWith(null),
          ),
      ),
    ),
    { initialValue: null },
  );

  selectPeriod(period: Period): void {
    this.period.next(period);
  }

  reload(): void {
    this.period.next(this.period.value);
  }
}
