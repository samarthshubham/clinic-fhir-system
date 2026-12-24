import { TextFieldModule } from '@angular/cdk/text-field';
import {
  afterRenderEffect,
  ChangeDetectionStrategy,
  Component,
  computed,
  ElementRef,
  inject,
  input,
  viewChild,
} from '@angular/core';
import {
  takeUntilDestroyed,
  toObservable,
  toSignal,
} from '@angular/core/rxjs-interop';
import { FormControl, ReactiveFormsModule, Validators } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { RouterLink } from '@angular/router';
import {
  catchError,
  exhaustMap,
  map,
  merge,
  of,
  scan,
  startWith,
  Subject,
  switchMap,
  tap,
  timer,
} from 'rxjs';
import { MessageThread } from '@shared/models/patient-app.models';
import {
  MESSAGE_POLL_MS,
  MessageInboxService,
} from '@shared/services/message-inbox.service';
import { PatientAppService } from '@shared/services/patient-app.service';
import { CARE_TEAM } from '../care-team';
import { messageTime } from '../message-time';
import { notBlank } from '../not-blank';

type ThreadView =
  | { kind: 'loading' | 'error'; id: string }
  | { kind: 'ready'; id: string; thread: MessageThread };

type SendState = { status: 'idle' | 'sending' | 'error'; id: string };

@Component({
  selector: 'cp-message-thread',
  templateUrl: './message-thread.component.html',
  styleUrl: './message-thread.component.scss',
  imports: [
    ReactiveFormsModule,
    MatButtonModule,
    MatFormFieldModule,
    MatIconModule,
    MatInputModule,
    MatProgressBarModule,
    RouterLink,
    TextFieldModule,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CpMessageThreadComponent {
  readonly threadId = input.required<string>();

  private readonly patientService = inject(PatientAppService);
  private readonly inbox = inject(MessageInboxService);
  private readonly sent$ = new Subject<void>();
  private readonly send$ = new Subject<string>();
  private readonly end = viewChild<ElementRef<HTMLElement>>('end');
  private readonly threadId$ = toObservable(this.threadId);

  readonly message = new FormControl('', {
    nonNullable: true,
    validators: [notBlank, Validators.maxLength(2000)],
  });

  private readonly loaded = toSignal(
    this.threadId$.pipe(
      tap(() => this.message.reset()),
      switchMap((id) =>
        merge(timer(0, MESSAGE_POLL_MS), this.sent$).pipe(
          switchMap(() =>
            this.patientService.getMessageThread(id).pipe(
              tap(() => this.inbox.refresh()),
              map((thread): ThreadView => ({ kind: 'ready', id, thread })),
              catchError(() => of<ThreadView>({ kind: 'error', id })),
            ),
          ),
          scan(
            (shown: ThreadView, next: ThreadView) =>
              next.kind === 'error' && shown.kind === 'ready' ? shown : next,
            { kind: 'loading', id } as ThreadView,
          ),
          startWith<ThreadView>({ kind: 'loading', id }),
        ),
      ),
    ),
  );

  readonly view = computed((): ThreadView => {
    const loaded = this.loaded();
    return loaded?.id === this.threadId()
      ? loaded
      : { kind: 'loading', id: this.threadId() };
  });

  private readonly sendState = toSignal(
    this.send$.pipe(
      exhaustMap((text) => {
        const id = this.threadId();
        return this.patientService.replyToThread(id, text).pipe(
          tap(() => {
            if (id === this.threadId()) this.message.reset();
            this.sent$.next();
          }),
          map((): SendState => ({ status: 'idle', id })),
          catchError(() => of<SendState>({ status: 'error', id })),
          startWith<SendState>({ status: 'sending', id }),
        );
      }),
      takeUntilDestroyed(),
    ),
  );

  readonly sending = computed(() => this.sendState()?.status === 'sending');

  readonly sendFailed = computed(() => {
    const state = this.sendState();
    return state?.status === 'error' && state.id === this.threadId();
  });

  protected readonly careTeam = CARE_TEAM;

  private readonly messageCount = computed(() => {
    const view = this.view();
    return view.kind === 'ready' ? view.thread.messages.length : 0;
  });

  constructor() {
    afterRenderEffect(() => {
      if (this.messageCount()) {
        this.end()?.nativeElement.scrollIntoView?.({ block: 'end' });
      }
    });
  }

  send(): void {
    if (this.message.invalid) {
      this.message.markAsTouched();
      return;
    }
    this.send$.next(this.message.value.trim());
  }

  sendOnEnter(event: Event): void {
    if ((event as KeyboardEvent).shiftKey) return;
    event.preventDefault();
    this.send();
  }

  bubbleTime(iso: string | null): string {
    return messageTime(iso, 'h:mm a', 'MMM d, h:mm a');
  }
}
