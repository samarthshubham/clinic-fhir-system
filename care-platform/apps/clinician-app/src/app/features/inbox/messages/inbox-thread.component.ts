import { TextFieldModule } from '@angular/cdk/text-field';
import { DatePipe } from '@angular/common';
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
import { MatInputModule } from '@angular/material/input';
import { RouterLink } from '@angular/router';
import {
  catchError,
  exhaustMap,
  map,
  merge,
  Observable,
  of,
  scan,
  startWith,
  Subject,
  switchMap,
  tap,
  timer,
} from 'rxjs';
import { MessageThread } from '@core/message.models';
import { MESSAGE_POLL_MS, MessageService } from '@core/message.service';
import { PatientService } from '@features/patients/services/patient.service';

type ThreadView =
  | { kind: 'loading' | 'error'; id: string }
  | { kind: 'ready'; id: string; thread: MessageThread };
type ActionState = { status: 'idle' | 'busy' | 'error'; id: string };

@Component({
  selector: 'cp-inbox-thread',
  imports: [
    DatePipe,
    MatButtonModule,
    MatFormFieldModule,
    MatInputModule,
    ReactiveFormsModule,
    RouterLink,
    TextFieldModule,
  ],
  templateUrl: './inbox-thread.component.html',
  styleUrl: './inbox-thread.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CpInboxThreadComponent {
  readonly threadId = input.required<string>();
  private readonly messages = inject(MessageService);
  private readonly patients = inject(PatientService);
  private readonly changed$ = new Subject<void>();
  private readonly send$ = new Subject<string>();
  private readonly resolve$ = new Subject<void>();
  private readonly end = viewChild<ElementRef<HTMLElement>>('end');

  readonly message = new FormControl('', {
    nonNullable: true,
    validators: [Validators.pattern(/\S/), Validators.maxLength(2000)],
  });

  private readonly loaded = toSignal(
    toObservable(this.threadId).pipe(
      tap(() => this.message.reset()),
      switchMap((id) =>
        merge(timer(0, MESSAGE_POLL_MS), this.changed$).pipe(
          switchMap(() =>
            this.messages.openThread(id).pipe(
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
  protected readonly view = computed((): ThreadView => {
    const loaded = this.loaded();
    return loaded?.id === this.threadId()
      ? loaded
      : { kind: 'loading', id: this.threadId() };
  });

  private readonly patientId = computed(() => {
    const view = this.view();
    return view.kind === 'ready' ? view.thread.patientId : null;
  });
  protected readonly patient = toSignal(
    toObservable(this.patientId).pipe(
      switchMap((id) =>
        id
          ? this.patients.getPatient(id).pipe(
              catchError(() => of(null)),
              startWith(null),
            )
          : of(null),
      ),
    ),
    { initialValue: null },
  );

  private readonly sendState = toSignal(
    this.send$.pipe(
      exhaustMap((text) => {
        const id = this.threadId();
        return this.act(id, this.messages.reply(id, text), () => {
          if (id === this.threadId()) this.message.reset();
        });
      }),
      takeUntilDestroyed(),
    ),
  );
  private readonly resolveState = toSignal(
    this.resolve$.pipe(
      exhaustMap(() => {
        const id = this.threadId();
        return this.act(id, this.messages.resolve(id));
      }),
      takeUntilDestroyed(),
    ),
  );
  protected readonly sending = computed(
    () => this.sendState()?.status === 'busy',
  );
  protected readonly sendFailed = computed(() =>
    this.failedHere(this.sendState()),
  );
  protected readonly resolving = computed(
    () => this.resolveState()?.status === 'busy',
  );
  protected readonly resolveFailed = computed(() =>
    this.failedHere(this.resolveState()),
  );

  private readonly messageCount = computed(() => {
    const view = this.view();
    return view.kind === 'ready' ? view.thread.messages.length : 0;
  });

  constructor() {
    afterRenderEffect(() => {
      if (this.messageCount()) {
        this.end()?.nativeElement.scrollIntoView?.({ block: 'nearest' });
      }
    });
  }

  protected send(): void {
    if (!this.message.value.trim() || this.message.invalid) {
      this.message.markAsTouched();
      return;
    }
    this.send$.next(this.message.value.trim());
  }

  protected resolve(): void {
    this.resolve$.next();
  }

  private act(
    id: string,
    request: Observable<unknown>,
    done: () => void = () => undefined,
  ): Observable<ActionState> {
    return request.pipe(
      tap(() => {
        done();
        this.changed$.next();
      }),
      map((): ActionState => ({ status: 'idle', id })),
      catchError(() => of<ActionState>({ status: 'error', id })),
      startWith<ActionState>({ status: 'busy', id }),
    );
  }

  private failedHere(state: ActionState | undefined): boolean {
    return state?.status === 'error' && state.id === this.threadId();
  }
}
