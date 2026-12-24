import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { takeUntilDestroyed, toSignal } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import {
  catchError,
  exhaustMap,
  filter,
  map,
  of,
  scan,
  startWith,
  Subject,
  switchMap,
} from 'rxjs';
import { MessageThreadSummary } from '@shared/models/patient-app.models';
import { MessageInboxService } from '@shared/services/message-inbox.service';
import { PatientAppService } from '@shared/services/patient-app.service';
import { CARE_TEAM, initialsOf } from './care-team';
import { CpMessageThreadComponent } from './message-thread/message-thread.component';
import { messageTime } from './message-time';
import { CpNewMessageDialogComponent } from './new-message-dialog/new-message-dialog.component';

type ThreadList =
  | { kind: 'loading' | 'error' }
  | { kind: 'ready'; threads: MessageThreadSummary[] };

@Component({
  selector: 'cp-messages',
  templateUrl: './messages.component.html',
  styleUrl: './messages.component.scss',
  imports: [
    CpMessageThreadComponent,
    MatButtonModule,
    MatIconModule,
    MatProgressBarModule,
    RouterLink,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class MessagesComponent {
  private readonly patientService = inject(PatientAppService);
  private readonly inbox = inject(MessageInboxService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly dialog = inject(MatDialog);
  private readonly compose$ = new Subject<void>();

  readonly selectedId = toSignal(
    this.route.queryParamMap.pipe(map((params) => params.get('thread'))),
    { initialValue: null },
  );

  readonly list = toSignal(
    this.inbox.refreshes().pipe(
      switchMap(() =>
        this.patientService.getMessageThreads().pipe(
          map((threads): ThreadList => ({ kind: 'ready', threads })),
          catchError(() => of<ThreadList>({ kind: 'error' })),
        ),
      ),
      scan(
        (shown: ThreadList, next: ThreadList) =>
          next.kind === 'error' && shown.kind === 'ready' ? shown : next,
        { kind: 'loading' } as ThreadList,
      ),
      startWith<ThreadList>({ kind: 'loading' }),
    ),
    { initialValue: { kind: 'loading' } },
  );

  protected readonly careTeam = CARE_TEAM;
  protected readonly initials = initialsOf;

  constructor() {
    this.compose$
      .pipe(
        exhaustMap(() =>
          this.dialog
            .open(CpNewMessageDialogComponent, { width: '480px' })
            .afterClosed(),
        ),
        filter((threadId): threadId is string => !!threadId),
        takeUntilDestroyed(),
      )
      .subscribe((threadId) => {
        this.inbox.refresh();
        this.router.navigate([], {
          relativeTo: this.route,
          queryParams: { thread: threadId },
        });
      });
  }

  newMessage(): void {
    this.compose$.next();
  }

  retry(): void {
    this.inbox.refresh();
  }

  listTime(iso: string | null): string {
    return messageTime(iso, 'h:mm a', 'MMM d');
  }
}
