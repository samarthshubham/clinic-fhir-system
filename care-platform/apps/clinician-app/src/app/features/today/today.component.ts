import { DatePipe } from '@angular/common';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  inject,
} from '@angular/core';
import { takeUntilDestroyed, toSignal } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { RouterLink } from '@angular/router';
import {
  Observable,
  Subject,
  catchError,
  combineLatest,
  distinctUntilChanged,
  forkJoin,
  map,
  mergeMap,
  of,
  shareReplay,
  startWith,
  switchMap,
} from 'rxjs';
import { AuthService } from '@care-platform/auth';
import { AlertService } from '@core/alert.service';
import { MessageService } from '@core/message.service';
import { DashboardService } from '@features/dashboard/dashboard.service';
import { withPatientNames } from '@features/inbox/alert-patients';
import { OrderActions } from '@features/orders/order-actions.service';
import { WorklistItem } from '@features/orders/orders.model';
import { OrdersService } from '@features/orders/orders.service';
import { listTime } from '@features/inbox/messages/message-time';
import { PatientService } from '@features/patients/services/patient.service';
import { toIsoDay } from '@features/schedule/schedule-dates';
import { ScheduledAppointment } from '@features/schedule/schedule.model';
import { ScheduleService } from '@features/schedule/schedule.service';
import {
  NextPatientDetails,
  nextPatientDetails,
  nextVisit,
} from './next-patient';
import { initials } from '@shared/initials';
import { AttentionItem, attentionItems } from './today-items';

interface Attention {
  items: AttentionItem[];
  alertsFailed: boolean;
  ordersFailed: boolean;
}

interface NextPatient {
  visit: ScheduledAppointment;
  details: NextPatientDetails | null;
}

@Component({
  selector: 'cp-today',
  imports: [DatePipe, RouterLink, MatButtonModule],
  templateUrl: './today.component.html',
  styleUrl: './today.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TodayComponent {
  private readonly auth = inject(AuthService);
  private readonly schedule = inject(ScheduleService);
  private readonly orders = inject(OrdersService);
  private readonly alerts = inject(AlertService);
  private readonly patients = inject(PatientService);
  private readonly dashboard = inject(DashboardService);
  private readonly actions = inject(OrderActions);
  private readonly destroyRef = inject(DestroyRef);
  private readonly messages = inject(MessageService);

  protected readonly isClinical = this.auth.hasRole('ADMIN', 'CLINICIAN');
  protected readonly now = new Date();
  private readonly today = toIsoDay(this.now);

  private readonly reloadVisits$ = new Subject<void>();
  private readonly reloadOrders$ = new Subject<void>();
  private readonly acknowledge$ = new Subject<string>();

  private readonly visits$ = this.reloadVisits$.pipe(
    startWith(undefined),
    switchMap(() =>
      this.schedule
        .list(
          this.today,
          this.today,
          this.auth.hasRole('CLINICIAN')
            ? (this.auth.user()?.practitionerId ?? null)
            : null,
        )
        .pipe(
          map((page) => page.items),
          catchError(() => of('error' as const)),
        ),
    ),
    shareReplay({ bufferSize: 1, refCount: true }),
  );

  private readonly openOrders$: Observable<WorklistItem[] | null> =
    this.reloadOrders$.pipe(
      startWith(undefined),
      switchMap(() =>
        this.orders.worklist('open').pipe(
          map((worklist) => worklist.items),
          catchError(() => of(null)),
        ),
      ),
      shareReplay({ bufferSize: 1, refCount: true }),
    );

  private readonly visits = toSignal(this.visits$, { initialValue: null });

  protected readonly isLoading = computed(() => this.visits() === null);
  protected readonly hasError = computed(() => this.visits() === 'error');
  protected readonly rows = computed(() => {
    const visits = this.visits();
    return Array.isArray(visits) ? visits : [];
  });
  protected readonly visitCount = computed(
    () => this.rows().filter((visit) => visit.status !== 'cancelled').length,
  );
  protected readonly nextId = computed(
    () => nextVisit(this.rows(), this.now)?.id,
  );

  protected readonly attention = toSignal<Attention | null>(
    this.isClinical
      ? combineLatest([
          this.alerts.activeAlerts$.pipe(
            switchMap((page) =>
              page === null
                ? of(null)
                : withPatientNames(this.patients, page.items),
            ),
          ),
          this.openOrders$,
        ]).pipe(
          map(
            ([alerts, orders]): Attention => ({
              items: attentionItems(alerts ?? [], orders ?? []),
              alertsFailed: alerts === null,
              ordersFailed: orders === null,
            }),
          ),
        )
      : of(null),
    { initialValue: null },
  );

  protected readonly next = toSignal<NextPatient | null>(
    this.isClinical
      ? this.visits$.pipe(
          map((visits) =>
            Array.isArray(visits) ? nextVisit(visits, this.now) : null,
          ),
          distinctUntilChanged((a, b) => a?.id === b?.id),
          switchMap((visit) => this.nextPatient(visit)),
        )
      : of(null),
    { initialValue: null },
  );

  private readonly threads = toSignal(this.messages.threads$);
  protected readonly unreadThreads = computed(() =>
    this.threads()?.filter((thread) => thread.unreadCount > 0),
  );
  protected readonly unreadCount = computed(() =>
    (this.unreadThreads() ?? []).reduce(
      (total, thread) => total + thread.unreadCount,
      0,
    ),
  );
  protected readonly messagesFailed = computed(() => this.threads() === null);
  protected readonly initials = initials;
  protected readonly listTime = listTime;

  constructor() {
    this.acknowledge$
      .pipe(
        mergeMap((id) =>
          this.alerts.acknowledge(id).pipe(catchError(() => of(null))),
        ),
        takeUntilDestroyed(),
      )
      .subscribe();
  }

  retry(): void {
    this.reloadVisits$.next();
  }

  act(item: AttentionItem): void {
    if (item.action === 'acknowledge' && item.alertId) {
      this.acknowledge$.next(item.alertId);
    } else if (item.action === 'attach' && item.alertId) {
      this.reloadAfter(this.actions.attachDocuments(item.alertId));
    } else if (item.action === 'continue' && item.order) {
      this.reloadAfter(this.actions.continueDocumentation(item.order));
    } else if (item.action === 'submit' && item.order) {
      this.reloadAfter(this.actions.submitPriorAuth(item.order));
    }
  }

  private nextPatient(
    visit: ScheduledAppointment | null,
  ): Observable<NextPatient | null> {
    const id = visit?.patientId;
    if (!visit || !id) return of(null);
    const optional = <T>(source: Observable<T>) =>
      source.pipe(catchError(() => of(null)));
    return combineLatest([
      forkJoin({
        patient: optional(this.patients.getPatient(id)),
        snapshot: optional(this.dashboard.getSnapshot(id)),
        timeline: optional(
          this.dashboard.getTimeline(id, 1, undefined, 'encounter'),
        ),
      }),
      this.openOrders$,
    ]).pipe(
      map(([sources, orders]) => ({
        visit,
        details: nextPatientDetails(id, { ...sources, orders }, this.now),
      })),
      startWith({ visit, details: null }),
    );
  }

  private reloadAfter(closed: Observable<unknown>): void {
    closed
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => this.reloadOrders$.next());
  }
}
