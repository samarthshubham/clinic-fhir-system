import { DatePipe } from '@angular/common';
import { HttpClient } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  Component,
  computed,
  inject,
  signal,
} from '@angular/core';
import { toObservable, toSignal } from '@angular/core/rxjs-interop';
import { Router, RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatTableModule } from '@angular/material/table';
import { EmptyStateComponent } from '@shared/empty-state/empty-state.component';
import {
  FilterPill,
  FilterPillsComponent,
} from '@shared/filter-pills/filter-pills.component';
import { initials } from '@shared/initials';
import { serviceCodeLabel } from '@shared/service-code';
import {
  Observable,
  Subject,
  catchError,
  combineLatest,
  distinctUntilChanged,
  map,
  of,
  startWith,
  switchMap,
} from 'rxjs';

interface PriorAuthQueueItem {
  claimId: string;
  authorizationReference: string | null;
  memberId: string | null;
  memberName: string | null;
  service: string | null;
  expedited: boolean;
  decisionDeadline: string;
  secondsRemaining: number;
  breached: boolean;
  serviceCode?: string | null;
  serviceCodeSystem?: string | null;
  providerName?: string | null;
  outcome?: 'approved' | 'denied' | null;
  decidedAt?: string | null;
}

interface QueuePage {
  items: PriorAuthQueueItem[];
  total: number;
}

type QueueFilter = 'pended' | 'expedited' | 'decided';
type Loaded = QueuePage | 'error' | null;

function byDeadline(a: PriorAuthQueueItem, b: PriorAuthQueueItem): number {
  return (
    Date.parse(a.decisionDeadline) - Date.parse(b.decisionDeadline) ||
    a.claimId.localeCompare(b.claimId)
  );
}

@Component({
  selector: 'cp-queue',
  imports: [
    DatePipe,
    EmptyStateComponent,
    FilterPillsComponent,
    MatButtonModule,
    MatIconModule,
    MatProgressBarModule,
    MatTableModule,
    RouterLink,
  ],
  templateUrl: './queue.component.html',
  styleUrl: './queue.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class QueueComponent {
  private readonly http = inject(HttpClient);
  private readonly router = inject(Router);
  private readonly reload$ = new Subject<void>();

  readonly pills: readonly FilterPill<QueueFilter>[] = [
    { value: 'pended', label: 'Pended' },
    { value: 'expedited', label: 'Expedited' },
    { value: 'decided', label: 'Decided' },
  ];
  readonly filter = signal<QueueFilter>('pended');
  readonly initials = initials;
  readonly codeLabel = serviceCodeLabel;

  private readonly pended = toSignal(
    this.reload$.pipe(
      startWith(undefined),
      switchMap(() =>
        this.load('pended').pipe(
          map((state) =>
            state && state !== 'error'
              ? { ...state, items: [...state.items].sort(byDeadline) }
              : state,
          ),
        ),
      ),
    ),
    { initialValue: null },
  );

  private readonly decided = toSignal(
    combineLatest([
      toObservable(this.filter).pipe(
        map((filter) => filter === 'decided'),
        distinctUntilChanged(),
      ),
      this.reload$.pipe(startWith(undefined)),
    ]).pipe(switchMap(([show]) => (show ? this.load('decided') : of(null)))),
    { initialValue: null },
  );

  readonly summary = computed(() => {
    const state = this.pended();
    if (!state || state === 'error') return null;
    return {
      pending: state.items.length,
      pastDeadline: state.items.filter((item) => item.breached).length,
    };
  });

  readonly view = computed(() => {
    const filter = this.filter();
    const state = filter === 'decided' ? this.decided() : this.pended();
    if (!state || state === 'error') return state;
    if (filter !== 'expedited') return state;
    const items = state.items.filter((item) => item.expedited);
    return { items, total: items.length };
  });

  readonly columns = computed(() => [
    'member',
    'service',
    'provider',
    'priority',
    ...(this.filter() === 'decided'
      ? ['outcome', 'decidedAt']
      : ['deadline', 'time']),
    'open',
  ]);

  reload(): void {
    this.reload$.next();
  }

  open(item: PriorAuthQueueItem, event: Event): void {
    if (!(event.target as Element).closest('a')) {
      this.router.navigate(['/queue', item.claimId]);
    }
  }

  remaining(item: PriorAuthQueueItem): string {
    if (item.secondsRemaining === 0) return 'Due now';
    const minutes = Math.floor(Math.abs(item.secondsRemaining) / 60);
    const days = Math.floor(minutes / 1440);
    const hours = Math.floor((minutes % 1440) / 60);
    const duration =
      days > 0
        ? `${days}d ${hours}h`
        : hours > 0
          ? `${hours}h ${minutes % 60}m`
          : minutes > 0
            ? `${minutes} min`
            : 'Under 1 min';
    return `${duration} ${item.breached ? 'overdue' : 'left'}`;
  }

  private load(status: 'pended' | 'decided'): Observable<Loaded> {
    return this.http
      .get<QueuePage>('/api/prior-auths', { params: { status } })
      .pipe(
        catchError(() => of('error' as const)),
        startWith(null),
      );
  }
}
