import { HttpClient } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import {
  EMPTY,
  Subject,
  catchError,
  exhaustMap,
  expand,
  map,
  of,
  startWith,
  switchMap,
  timer,
} from 'rxjs';

interface ImportResult {
  retryAfterSeconds: number | null;
  imported: number;
  unchanged: number;
  unmatched: number;
}

type ImportState =
  | { phase: 'idle' | 'running' | 'error' }
  | { phase: 'complete'; result: ImportResult };

const IMPORTS = '/api/provider-imports';

@Component({
  selector: 'cp-provider-import',
  imports: [MatButtonModule, MatCardModule],
  templateUrl: './provider-import.component.html',
  styleUrl: './provider-import.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CpProviderImportComponent {
  private readonly http = inject(HttpClient);
  protected readonly start = new Subject<void>();
  protected readonly state = toSignal(
    this.start.pipe(
      exhaustMap(() =>
        this.http.post<{ jobId: string }>(IMPORTS, null).pipe(
          switchMap(({ jobId }) => this.poll(jobId)),
          map(
            (result): ImportState =>
              result.retryAfterSeconds == null
                ? { phase: 'complete', result }
                : { phase: 'running' },
          ),
          startWith<ImportState>({ phase: 'running' }),
          catchError(() => of<ImportState>({ phase: 'error' })),
        ),
      ),
    ),
    { initialValue: { phase: 'idle' } as ImportState },
  );

  private poll(jobId: string) {
    const request = this.http.post<ImportResult>(
      `${IMPORTS}/${jobId}/poll`,
      null,
    );
    return request.pipe(
      expand((result, attempt) => {
        if (result.retryAfterSeconds == null) return EMPTY;
        if (attempt >= 12) throw new Error('The payer export is still pending');
        return timer(result.retryAfterSeconds * 1000).pipe(
          switchMap(() => request),
        );
      }),
    );
  }
}
