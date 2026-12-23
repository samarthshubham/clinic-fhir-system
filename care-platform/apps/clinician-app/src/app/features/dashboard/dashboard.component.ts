import {
  AfterViewInit,
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  HostListener,
  computed,
  DestroyRef,
  inject,
  linkedSignal,
  signal,
  viewChild,
} from '@angular/core';
import { ActivatedRoute } from '@angular/router';
import {
  Subject,
  catchError,
  combineLatest,
  distinctUntilChanged,
  exhaustMap,
  map,
  of,
  scan,
  shareReplay,
  startWith,
  switchMap,
} from 'rxjs';
import { takeUntilDestroyed, toSignal } from '@angular/core/rxjs-interop';
import { DashboardService } from './dashboard.service';
import { OrderDialogLauncher } from './order-dialog-launcher.service';
import {
  ActiveCarePlan,
  CoverageResponse,
  DashboardResponse,
  PatientHeaderData,
  PendingOrder,
  ServiceRequestResponse,
  SnapshotResponse,
  TimelineEvent,
  TrendsResponse,
  extractPatientHeader,
  toPendingOrder,
} from './dashboard.model';
import { DatePipe } from '@angular/common';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { OverduePriorAuth } from './prior-auth.service';
import { CpPatientHeaderComponent } from './components/cp-patient-header/cp-patient-header.component';
import { CpPatientHeaderSkeletonComponent } from './components/cp-patient-header-skeleton/cp-patient-header-skeleton.component';
import { CpPanelErrorComponent } from './components/cp-panel-error/cp-panel-error.component';
import { CpSnapshotPanelComponent } from './components/cp-snapshot-panel/cp-snapshot-panel.component';
import { CpSnapshotSkeletonComponent } from './components/cp-snapshot-skeleton/cp-snapshot-skeleton.component';
import { CpTimelinePanelComponent } from './components/cp-timeline-panel/cp-timeline-panel.component';
import { CpTimelineSkeletonComponent } from './components/cp-timeline-skeleton/cp-timeline-skeleton.component';
import { CpCarePanelComponent } from './components/cp-care-panel/cp-care-panel.component';
import { CpCareSkeletonComponent } from './components/cp-care-skeleton/cp-care-skeleton.component';

type AsyncState<T> = T | null | 'error';

@Component({
  selector: 'cp-dashboard',
  imports: [
    CpPatientHeaderComponent,
    CpPatientHeaderSkeletonComponent,
    CpPanelErrorComponent,
    CpSnapshotPanelComponent,
    CpSnapshotSkeletonComponent,
    CpTimelinePanelComponent,
    CpTimelineSkeletonComponent,
    CpCarePanelComponent,
    CpCareSkeletonComponent,
    DatePipe,
    MatButtonModule,
    MatIconModule,
  ],
  templateUrl: './dashboard.component.html',
  styleUrl: './dashboard.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class DashboardComponent implements AfterViewInit {
  private readonly route = inject(ActivatedRoute);
  private readonly svc = inject(DashboardService);
  private readonly orderDialog = inject(OrderDialogLauncher);
  private readonly destroyRef = inject(DestroyRef);

  readonly canOrder = this.orderDialog.canOrder();
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  private readonly patientId$ = this.route.paramMap.pipe(
    map((p) => p.get('id') ?? ''),
    distinctUntilChanged(),
    shareReplay(1),
  );

  readonly patientId = toSignal(this.patientId$, { initialValue: '' });

  readonly overdue = linkedSignal<string, OverduePriorAuth | null>({
    source: this.patientId,
    computation: () => null,
  });

  private readonly reload$ = new Subject<void>();
  private readonly loadMoreTimeline$ = new Subject<void>();

  private makeFetch$<T>(fetch: (id: string) => import('rxjs').Observable<T>) {
    return combineLatest([
      this.patientId$,
      this.reload$.pipe(startWith(undefined)),
    ]).pipe(
      switchMap(([id]) =>
        fetch(id).pipe(
          catchError(() => of('error' as const)),
          startWith(null),
        ),
      ),
      shareReplay(1),
    );
  }

  // Timeline uses paginated accumulation instead of makeFetch$
  private timelineFor(patientId: string) {
    let accumulated: TimelineEvent[] = [];
    return this.loadMoreTimeline$.pipe(
      startWith(undefined as void | undefined),
      exhaustMap(() => {
        const before = accumulated.length
          ? accumulated[accumulated.length - 1].date
          : undefined;
        return this.svc.getTimeline(patientId, 20, before).pipe(
          map((page) => {
            accumulated = [...accumulated, ...page];
            return accumulated as AsyncState<TimelineEvent[]>;
          }),
          catchError(() =>
            of(
              (accumulated.length ? accumulated : 'error') as AsyncState<
                TimelineEvent[]
              >,
            ),
          ),
          startWith(
            (accumulated.length ? accumulated : null) as AsyncState<
              TimelineEvent[]
            >,
          ),
        );
      }),
    );
  }

  private readonly dashboard$ = this.makeFetch$<DashboardResponse>((id) =>
    this.svc.getDashboard(id),
  );

  private readonly timeline$ = combineLatest([
    this.patientId$,
    this.reload$.pipe(startWith(undefined)),
  ]).pipe(
    switchMap(([id]) => this.timelineFor(id)),
    shareReplay(1),
  );

  private readonly trends$ = this.makeFetch$<TrendsResponse>((id) =>
    this.svc.getTrends(id),
  );

  readonly dashboard = toSignal<AsyncState<DashboardResponse>>(
    this.dashboard$,
    { initialValue: null },
  );
  readonly timeline = toSignal<AsyncState<TimelineEvent[]>>(this.timeline$, {
    initialValue: null,
  });
  readonly trends = toSignal<AsyncState<TrendsResponse>>(this.trends$, {
    initialValue: null,
  });

  // Patient / snapshot state
  readonly isPatientLoading = computed(() => this.dashboard() === null);
  readonly isPatientError = computed(() => this.dashboard() === 'error');

  private readonly coverageSaved$ = new Subject<CoverageResponse>();

  readonly snapshotData = toSignal<SnapshotResponse | null>(
    this.dashboard$.pipe(
      switchMap((d) =>
        !d || d === 'error'
          ? of(null)
          : this.coverageSaved$.pipe(
              map((coverage) => ({
                ...d.snapshot,
                coverage: coverage.status === 'active' ? coverage : null,
              })),
              startWith(d.snapshot),
            ),
      ),
    ),
    { initialValue: null },
  );

  readonly patientHeader = computed<PatientHeaderData | null>(() => {
    const d = this.dashboard();
    if (!d || d === 'error') return null;
    return extractPatientHeader(d.patient, d.careTeam);
  });

  // Timeline state
  readonly isTimelineLoading = computed(() => this.timeline() === null);
  readonly isTimelineError = computed(() => this.timeline() === 'error');

  readonly timelineData = computed(() => {
    const t = this.timeline();
    return t !== null && t !== 'error' ? (t as TimelineEvent[]) : [];
  });

  // Trends (passed to timeline panel for sparklines)
  readonly trendsData = computed(() => {
    const t = this.trends();
    return t !== null && t !== 'error' ? (t as TrendsResponse) : null;
  });

  // Care panel state
  readonly carePlan = computed<ActiveCarePlan | null>(() => {
    const d = this.dashboard();
    if (!d || d === 'error') return null;
    return d.activeCarePlan;
  });

  private readonly orderPlaced$ = new Subject<ServiceRequestResponse>();

  readonly pendingOrders = toSignal(
    this.dashboard$.pipe(
      switchMap((d) =>
        !d || d === 'error'
          ? of<PendingOrder[]>([])
          : this.orderPlaced$.pipe(
              scan(
                (orders: PendingOrder[], placed) => [
                  toPendingOrder(placed),
                  ...orders,
                ],
                d.pendingServiceRequests,
              ),
              startWith(d.pendingServiceRequests),
            ),
      ),
    ),
    { initialValue: [] as PendingOrder[] },
  );

  // Draggable resizer
  private readonly panelsGrid =
    viewChild.required<ElementRef<HTMLDivElement>>('panelsGrid');
  private readonly STORAGE_KEY = 'cp-right-w';
  private readonly MIN_W = 280;
  private readonly MAX_W = 600;
  readonly isDragging = signal(false);
  private dragStartX = 0;
  private dragStartW = 400;

  ngAfterViewInit(): void {
    const saved = localStorage.getItem(this.STORAGE_KEY);
    if (saved) {
      const w = parseInt(saved, 10);
      if (w >= this.MIN_W && w <= this.MAX_W) {
        this.panelsGrid().nativeElement.style.setProperty(
          '--px-right-w',
          `${w}px`,
        );
      }
    }
  }

  onResizerMousedown(event: MouseEvent): void {
    event.preventDefault();
    this.isDragging.set(true);
    this.dragStartX = event.clientX;
    const raw = getComputedStyle(
      this.panelsGrid().nativeElement,
    ).getPropertyValue('--px-right-w');
    this.dragStartW = parseInt(raw, 10) || 400;
  }

  @HostListener('document:mousemove', ['$event'])
  onMouseMove(event: MouseEvent): void {
    if (!this.isDragging()) return;
    const delta = this.dragStartX - event.clientX;
    const newW = Math.min(
      this.MAX_W,
      Math.max(this.MIN_W, this.dragStartW + delta),
    );
    this.panelsGrid().nativeElement.style.setProperty(
      '--px-right-w',
      `${newW}px`,
    );
  }

  @HostListener('document:mouseup')
  onMouseUp(): void {
    if (!this.isDragging()) return;
    this.isDragging.set(false);
    const raw = getComputedStyle(
      this.panelsGrid().nativeElement,
    ).getPropertyValue('--px-right-w');
    localStorage.setItem(this.STORAGE_KEY, raw.trim().replace('px', ''));
  }

  reload(): void {
    this.reload$.next();
  }

  onCoverageSaved(coverage: CoverageResponse): void {
    this.coverageSaved$.next(coverage);
  }

  onOrderPlaced(order: ServiceRequestResponse): void {
    this.orderPlaced$.next(order);
  }

  openNewOrder(): void {
    this.orderDialog
      .open(this.patientId())
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((order) => this.onOrderPlaced(order));
  }

  viewOrder(orderId: string): void {
    const row = this.host.nativeElement.querySelector<HTMLElement>(
      `[id="order-${orderId}"]`,
    );
    row?.scrollIntoView({ behavior: 'smooth', block: 'center' });
    row?.focus({ preventScroll: true });
  }

  onLoadMore(): void {
    this.loadMoreTimeline$.next();
  }
}
