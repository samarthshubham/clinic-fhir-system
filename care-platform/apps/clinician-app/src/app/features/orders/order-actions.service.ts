import { Injectable, inject } from '@angular/core';
import { MatDialog } from '@angular/material/dialog';
import { Observable, tap } from 'rxjs';
import { AlertService } from '@core/alert.service';
import {
  CpDocumentationDialogComponent,
  DocumentationDialogData,
} from '@features/dashboard/components/cp-documentation-dialog/cp-documentation-dialog.component';
import { CpPriorAuthDialogComponent } from '@features/dashboard/components/cp-prior-auth-dialog/cp-prior-auth-dialog.component';
import { PendingOrder } from '@features/dashboard/dashboard.model';
import { CpAttachmentDialogComponent } from '@features/inbox/attachment-dialog.component';
import { WorklistItem } from './orders.model';

@Injectable({ providedIn: 'root' })
export class OrderActions {
  private readonly dialog = inject(MatDialog);
  private readonly alerts = inject(AlertService);

  continueDocumentation(item: WorklistItem): Observable<unknown> {
    return this.closed(
      this.dialog.open<CpDocumentationDialogComponent, DocumentationDialogData>(
        CpDocumentationDialogComponent,
        {
          data: { orderId: item.orderId },
          width: '680px',
        },
      ),
    );
  }

  submitPriorAuth(item: WorklistItem): Observable<unknown> {
    return this.closed(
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

  attachDocuments(alertId: string): Observable<unknown> {
    return this.closed(
      this.dialog.open(CpAttachmentDialogComponent, { data: alertId }),
    );
  }

  private closed(dialog: {
    afterClosed(): Observable<unknown>;
  }): Observable<unknown> {
    return dialog.afterClosed().pipe(tap(() => this.alerts.refresh()));
  }
}
