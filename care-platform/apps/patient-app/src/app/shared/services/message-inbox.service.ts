import { inject, Injectable } from '@angular/core';
import { toObservable } from '@angular/core/rxjs-interop';
import {
  catchError,
  EMPTY,
  merge,
  Observable,
  of,
  shareReplay,
  Subject,
  switchMap,
  timer,
} from 'rxjs';
import { PatientAppService } from './patient-app.service';
import { PatientSelectService } from './patient-select.service';

export const MESSAGE_POLL_MS = 30_000;

@Injectable({ providedIn: 'root' })
export class MessageInboxService {
  private readonly patientService = inject(PatientAppService);
  private readonly changed$ = new Subject<void>();

  readonly unreadCount$: Observable<number> = toObservable(
    inject(PatientSelectService).selectedId,
  ).pipe(
    switchMap((patientId) =>
      patientId
        ? this.refreshes().pipe(
            switchMap(() =>
              this.patientService
                .getUnreadMessageCount()
                .pipe(catchError(() => EMPTY)),
            ),
          )
        : of(0),
    ),
    shareReplay({ bufferSize: 1, refCount: true }),
  );

  refreshes(): Observable<unknown> {
    return merge(timer(0, MESSAGE_POLL_MS), this.changed$);
  }

  refresh(): void {
    this.changed$.next();
  }
}
