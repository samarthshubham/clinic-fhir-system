import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { takeUntilDestroyed, toSignal } from '@angular/core/rxjs-interop';
import { MatDialog } from '@angular/material/dialog';
import { CpAttachmentDialogComponent } from './attachment-dialog.component';
import { MatButtonModule } from '@angular/material/button';
import { MatTabsModule } from '@angular/material/tabs';
import { ActivatedRoute, RouterLink } from '@angular/router';
import {
  catchError,
  filter,
  map,
  mergeMap,
  of,
  Subject,
  switchMap,
} from 'rxjs';
import { NamedAlert, withPatientNames } from './alert-patients';
import { AlertService } from '@core/alert.service';
import { MessageService } from '@core/message.service';
import { CpInboxMessagesComponent } from './messages/inbox-messages.component';
import { PatientService } from '@features/patients/services/patient.service';

@Component({
  selector: 'cp-inbox',
  imports: [
    CpInboxMessagesComponent,
    DatePipe,
    MatButtonModule,
    MatTabsModule,
    RouterLink,
  ],
  templateUrl: './inbox.component.html',
  styleUrl: './inbox.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class InboxComponent {
  private readonly alerts = inject(AlertService);
  private readonly dialog = inject(MatDialog);
  private readonly attach$ = new Subject<string>();
  private readonly patients = inject(PatientService);
  private readonly acknowledge$ = new Subject<string>();
  private readonly queryParams$ = inject(ActivatedRoute).queryParamMap;

  protected readonly tab = toSignal(
    this.queryParams$.pipe(
      map((params) =>
        params.get('tab') === 'messages' ? 'messages' : 'alerts',
      ),
    ),
    { initialValue: 'alerts' },
  );
  protected readonly threadId = toSignal(
    this.queryParams$.pipe(map((params) => params.get('thread'))),
    { initialValue: null },
  );
  protected readonly alertCount = toSignal(
    this.alerts.activeAlerts$.pipe(map((page) => page?.total ?? 0)),
    { initialValue: 0 },
  );
  protected readonly unreadCount = toSignal(
    inject(MessageService).unreadCount$,
    { initialValue: 0 },
  );

  protected readonly rows = toSignal<NamedAlert[] | null | undefined>(
    this.alerts.activeAlerts$.pipe(
      switchMap((page) =>
        page === null ? of(null) : withPatientNames(this.patients, page.items),
      ),
    ),
    { initialValue: undefined },
  );

  constructor() {
    this.attach$
      .pipe(
        switchMap((id) =>
          this.dialog
            .open(CpAttachmentDialogComponent, { data: id })
            .afterClosed(),
        ),
        filter(Boolean),
        takeUntilDestroyed(),
      )
      .subscribe(() => this.alerts.refresh());
    this.acknowledge$
      .pipe(
        mergeMap((id) =>
          this.alerts.acknowledge(id).pipe(catchError(() => of(null))),
        ),
        takeUntilDestroyed(),
      )
      .subscribe();
  }

  attach(id: string): void {
    this.attach$.next(id);
  }

  acknowledge(id: string): void {
    this.acknowledge$.next(id);
  }
}
