import { HttpClient } from '@angular/common/http';
import { computed, inject, Injectable } from '@angular/core';
import { toObservable } from '@angular/core/rxjs-interop';
import {
  catchError,
  distinctUntilChanged,
  map,
  merge,
  Observable,
  of,
  scan,
  shareReplay,
  Subject,
  switchMap,
  tap,
  timer,
} from 'rxjs';
import { AuthService } from '@care-platform/auth';
import {
  Message,
  MessageThread,
  MessageThreadPage,
  MessageThreadSummary,
} from './message.models';

export const MESSAGE_POLL_MS = 30_000;

const THREADS = '/api/messages/threads';

@Injectable({ providedIn: 'root' })
export class MessageService {
  private readonly http = inject(HttpClient);
  private readonly auth = inject(AuthService);
  private readonly refresh$ = new Subject<void>();

  private readonly canReadMessages = computed(() =>
    this.auth.hasRole('ADMIN', 'CLINICIAN'),
  );

  /** Null until a load succeeds; a failed refresh keeps the last list. */
  readonly threads$: Observable<MessageThreadSummary[] | null> = toObservable(
    this.canReadMessages,
  ).pipe(
    distinctUntilChanged(),
    switchMap((allowed) =>
      allowed
        ? merge(timer(0, MESSAGE_POLL_MS), this.refresh$).pipe(
            switchMap(() => this.fetchThreads()),
            scan(
              (shown: MessageThreadSummary[] | null, next) => next ?? shown,
              null,
            ),
          )
        : of([]),
    ),
    shareReplay({ bufferSize: 1, refCount: true }),
  );

  readonly unreadCount$: Observable<number> = this.threads$.pipe(
    map((threads) =>
      (threads ?? []).reduce((total, thread) => total + thread.unreadCount, 0),
    ),
  );

  /** Also marks the patient's unread messages in the conversation as read. */
  openThread(id: string): Observable<MessageThread> {
    return this.http
      .get<MessageThread>(this.threadUrl(id))
      .pipe(tap(() => this.refresh()));
  }

  reply(id: string, text: string): Observable<Message> {
    return this.http
      .post<Message>(`${this.threadUrl(id)}/replies`, { text })
      .pipe(tap(() => this.refresh()));
  }

  resolve(id: string): Observable<MessageThread> {
    return this.http
      .post<MessageThread>(`${this.threadUrl(id)}/resolve`, null)
      .pipe(tap(() => this.refresh()));
  }

  refresh(): void {
    this.refresh$.next();
  }

  private threadUrl(id: string): string {
    return `${THREADS}/${encodeURIComponent(id)}`;
  }

  private fetchThreads(): Observable<MessageThreadSummary[] | null> {
    return this.http.get<MessageThreadPage>(THREADS).pipe(
      map((page) => page.items),
      catchError(() => of(null)),
    );
  }
}
