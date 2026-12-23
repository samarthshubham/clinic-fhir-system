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
import { MatDialog, MatDialogRef } from '@angular/material/dialog';
import { MatTableModule } from '@angular/material/table';
import { RouterLink } from '@angular/router';
import { Subject, catchError, of, startWith, switchMap } from 'rxjs';
import { AlertService } from '@core/alert.service';
import {
  CpDocumentationDialogComponent,
  DocumentationDialogData,
} from '@features/dashboard/components/cp-documentation-dialog/cp-documentation-dialog.component';
import { CpPriorAuthDialogComponent } from '@features/dashboard/components/cp-prior-auth-dialog/cp-prior-auth-dialog.component';
import { PendingOrder } from '@features/dashboard/dashboard.model';
import { CpAttachmentDialogComponent } from '@features/inbox/attachment-dialog.component';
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
  private readonly dialog = inject(MatDialog);
  private readonly alerts = inject(AlertService);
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
    this.reloadAfter(
      this.dialog.open<CpDocumentationDialogComponent, DocumentationDialogData>(
        CpDocumentationDialogComponent,
        {
          data: { orderId: item.orderId },
          width: '680px',
        },
      ),
    );
  }

  submitPriorAuth(item: WorklistItem): void {
    this.reloadAfter(
      this.dialog.open<CpPriorAuthDialogComponent, PendingOrder>(
        CpPriorAuthDialogComponent,
        {
          data: {
            id: item.orderId,
            code: item.display,
            category: item.category,
            orderedOn: item.authoredOn,
            priority: item.priority ?? 'routine',
            status: item.status,
            orderedBy: null,
            coverage: item.coverage,
          },
          width: '480px',
        },
      ),
    );
  }

  attachDocuments(alertId: string): void {
    this.reloadAfter(
      this.dialog.open(CpAttachmentDialogComponent, { data: alertId }),
    );
  }

  private reloadAfter<T>(dialog: MatDialogRef<T>): void {
    dialog
      .afterClosed()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => {
        this.reload$.next();
        this.alerts.refresh();
      });
  }
}
