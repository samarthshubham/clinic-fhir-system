import { DatePipe } from '@angular/common';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  inject,
  linkedSignal,
  signal,
} from '@angular/core';
import {
  takeUntilDestroyed,
  toObservable,
  toSignal,
} from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MatButtonToggleModule } from '@angular/material/button-toggle';
import { MatTableModule } from '@angular/material/table';
import { RouterLink } from '@angular/router';
import {
  Observable,
  Subject,
  catchError,
  of,
  startWith,
  switchMap,
} from 'rxjs';
import { OrderActions } from './order-actions.service';
import { toRow } from './orders-row';
import {
  Worklist,
  WorklistCounts,
  WorklistItem,
  WorklistView,
} from './orders.model';
import { OrdersService } from './orders.service';

@Component({
  selector: 'cp-orders',
  imports: [
    DatePipe,
    RouterLink,
    MatButtonModule,
    MatButtonToggleModule,
    MatTableModule,
  ],
  templateUrl: './orders.component.html',
  styleUrl: './orders.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class OrdersComponent {
  private readonly orders = inject(OrdersService);
  private readonly actions = inject(OrderActions);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly columns = [
    'order',
    'patient',
    'ordered',
    'priority',
    'coverage',
    'documentation',
    'priorAuth',
    'next',
  ];
  protected readonly views: {
    value: WorklistView;
    label: string;
    count: keyof WorklistCounts | null;
  }[] = [
    { value: 'needs-action', label: 'Needs action', count: 'needsAction' },
    {
      value: 'awaiting-payer',
      label: 'Awaiting payer',
      count: 'awaitingPayer',
    },
    { value: 'open', label: 'All open', count: 'open' },
    { value: 'completed', label: 'Completed', count: null },
  ];

  protected readonly view = signal<WorklistView>('needs-action');
  private readonly reload$ = new Subject<void>();

  private readonly worklist = toSignal<Worklist | null | 'error'>(
    toObservable(this.view).pipe(
      switchMap((view) =>
        this.reload$.pipe(
          startWith(undefined),
          switchMap(() =>
            this.orders
              .worklist(view)
              .pipe(catchError(() => of('error' as const))),
          ),
          startWith(null),
        ),
      ),
    ),
    { initialValue: null },
  );

  protected readonly isLoading = computed(() => this.worklist() === null);
  protected readonly hasError = computed(() => this.worklist() === 'error');

  protected readonly counts = linkedSignal<
    Worklist | null | 'error',
    WorklistCounts | null
  >({
    source: this.worklist,
    computation: (worklist, previous) =>
      worklist && worklist !== 'error'
        ? worklist.counts
        : (previous?.value ?? null),
  });

  protected readonly rows = computed(() => {
    const worklist = this.worklist();
    return worklist && worklist !== 'error' ? worklist.items.map(toRow) : [];
  });

  setView(view: WorklistView): void {
    this.view.set(view);
  }

  retry(): void {
    this.reload$.next();
  }

  continueDocumentation(item: WorklistItem): void {
    this.reloadAfter(this.actions.continueDocumentation(item));
  }

  submitPriorAuth(item: WorklistItem): void {
    this.reloadAfter(this.actions.submitPriorAuth(item));
  }

  attachDocuments(alertId: string): void {
    this.reloadAfter(this.actions.attachDocuments(alertId));
  }

  private reloadAfter(closed: Observable<unknown>): void {
    closed
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => this.reload$.next());
  }
}
