import { DatePipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  Component,
  computed,
  inject,
  signal,
} from '@angular/core';
import {
  takeUntilDestroyed,
  toObservable,
  toSignal,
} from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MatButtonToggleModule } from '@angular/material/button-toggle';
import { MatDialog } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatTableModule } from '@angular/material/table';
import { Router, RouterLink } from '@angular/router';
import {
  EMPTY,
  Subject,
  catchError,
  combineLatest,
  filter,
  mergeMap,
  of,
  startWith,
  switchMap,
  tap,
} from 'rxjs';
import { AuthService } from '@care-platform/auth';
import { ToastService } from '@core/toast.service';
import {
  CpNewAppointmentDialogComponent,
  NewAppointmentDialogData,
} from './new-appointment-dialog.component';
import { addDays, fromIsoDay, mondayOf, toIsoDay } from './schedule-dates';
import {
  AppointmentStatus,
  ScheduledAppointment,
  SchedulePage,
} from './schedule.model';
import { ScheduleService } from './schedule.service';

export type ScheduleScope = 'mine' | 'all';

interface StatusChange {
  visit: ScheduledAppointment;
  status: AppointmentStatus;
  openChart: boolean;
}

interface Day {
  iso: string;
  date: Date;
  count: number;
}

@Component({
  selector: 'cp-schedule',
  imports: [
    DatePipe,
    RouterLink,
    MatButtonModule,
    MatButtonToggleModule,
    MatIconModule,
    MatTableModule,
  ],
  templateUrl: './schedule.component.html',
  styleUrl: './schedule.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ScheduleComponent {
  private readonly auth = inject(AuthService);
  private readonly schedule = inject(ScheduleService);
  private readonly dialog = inject(MatDialog);
  private readonly router = inject(Router);
  private readonly toast = inject(ToastService);

  protected readonly columns = [
    'time',
    'patient',
    'reason',
    'coverage',
    'status',
    'action',
  ];
  protected readonly canOpenChart = this.auth.hasRole('ADMIN', 'CLINICIAN');
  protected readonly practitionerId = this.auth.user()?.practitionerId ?? null;
  protected readonly userName = this.auth.user()?.name ?? '';
  private readonly today = toIsoDay(new Date());

  protected readonly selected = signal(this.today);
  protected readonly scope = signal<ScheduleScope>(
    this.practitionerId && this.auth.hasRole('CLINICIAN') ? 'mine' : 'all',
  );
  private readonly weekStart = computed(() => mondayOf(this.selected()));
  private readonly reload$ = new Subject<void>();
  private readonly statusChange$ = new Subject<StatusChange>();

  private readonly week = toSignal<SchedulePage | null | 'error'>(
    combineLatest([
      toObservable(this.weekStart),
      toObservable(this.scope),
    ]).pipe(
      switchMap(([monday, scope]) =>
        this.reload$.pipe(
          startWith(undefined),
          switchMap(() =>
            this.schedule
              .list(
                monday,
                addDays(monday, 6),
                scope === 'mine' ? this.practitionerId : null,
              )
              .pipe(catchError(() => of('error' as const))),
          ),
          startWith(null),
        ),
      ),
    ),
    { initialValue: null },
  );

  protected readonly isLoading = computed(() => this.week() === null);
  protected readonly hasError = computed(() => this.week() === 'error');

  private readonly visits = computed(() => {
    const week = this.week();
    return week && week !== 'error' ? week.items : [];
  });

  protected readonly days = computed<Day[]>(() => {
    const visits = this.visits();
    return Array.from({ length: 7 }, (_, index) => {
      const iso = addDays(this.weekStart(), index);
      return {
        iso,
        date: fromIsoDay(iso),
        count: visits.filter(
          (visit) => this.dayOf(visit) === iso && visit.status !== 'cancelled',
        ).length,
      };
    }).filter(
      (day, index) => index < 5 || day.count > 0 || day.iso === this.selected(),
    );
  });

  protected readonly rows = computed(() =>
    this.visits().filter((visit) => this.dayOf(visit) === this.selected()),
  );

  protected readonly visitCount = computed(
    () => this.rows().filter((visit) => visit.status !== 'cancelled').length,
  );

  constructor() {
    this.statusChange$
      .pipe(
        mergeMap((change) =>
          this.schedule.changeStatus(change.visit.id, change.status).pipe(
            tap(() => this.afterStatusChange(change)),
            catchError((error: HttpErrorResponse) => {
              this.toast.show(
                error.error?.message ?? 'Could not update the appointment',
              );
              this.reload$.next();
              return EMPTY;
            }),
          ),
        ),
        takeUntilDestroyed(),
      )
      .subscribe();
  }

  selectDay(iso: string): void {
    this.selected.set(iso);
  }

  shiftWeek(weeks: number): void {
    this.selected.update((day) => addDays(day, weeks * 7));
  }

  setScope(scope: ScheduleScope): void {
    this.scope.set(scope);
  }

  retry(): void {
    this.reload$.next();
  }

  checkIn(visit: ScheduledAppointment): void {
    this.statusChange$.next({ visit, status: 'arrived', openChart: false });
  }

  startVisit(visit: ScheduledAppointment): void {
    this.statusChange$.next({ visit, status: 'fulfilled', openChart: true });
  }

  newAppointment(): void {
    this.dialog
      .open<CpNewAppointmentDialogComponent, NewAppointmentDialogData, string>(
        CpNewAppointmentDialogComponent,
        {
          data: {
            day: this.selected(),
            practitionerId: this.auth.hasRole('CLINICIAN')
              ? this.practitionerId
              : null,
          },
          width: '520px',
        },
      )
      .afterClosed()
      .pipe(filter((day): day is string => !!day))
      .subscribe((day) => {
        this.toast.show('Appointment booked');
        this.selected.set(day);
        this.reload$.next();
      });
  }

  protected minutes(visit: ScheduledAppointment): number | null {
    return visit.start && visit.end
      ? Math.round((Date.parse(visit.end) - Date.parse(visit.start)) / 60_000)
      : null;
  }

  private dayOf(visit: ScheduledAppointment): string | null {
    return visit.start ? toIsoDay(new Date(visit.start)) : null;
  }

  private afterStatusChange(change: StatusChange): void {
    if (change.openChart && change.visit.patientId) {
      this.router.navigate(['/patients', change.visit.patientId]);
      return;
    }
    this.reload$.next();
  }
}
