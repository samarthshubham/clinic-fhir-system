import { HttpClient } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  Component,
  inject,
  signal,
} from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MatCheckboxModule } from '@angular/material/checkbox';
import {
  MAT_DIALOG_DATA,
  MatDialogModule,
  MatDialogRef,
} from '@angular/material/dialog';
import { catchError, exhaustMap, map, of, startWith, Subject, tap } from 'rxjs';

interface AttachmentChoice {
  kind: 'NOTE' | 'REPORT';
  id: string;
  title: string;
}

@Component({
  selector: 'cp-attachment-dialog',
  imports: [MatDialogModule, MatCheckboxModule, MatButtonModule],
  templateUrl: './attachment-dialog.component.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CpAttachmentDialogComponent {
  private readonly http = inject(HttpClient);
  private readonly reference = inject(
    MatDialogRef<CpAttachmentDialogComponent>,
  );
  private readonly url =
    '/api/alerts/' +
    encodeURIComponent(inject<string>(MAT_DIALOG_DATA)) +
    '/documents';
  private readonly submit$ = new Subject<AttachmentChoice[]>();

  protected readonly selected = signal<AttachmentChoice[]>([]);
  protected readonly choices = toSignal(
    this.http
      .get<AttachmentChoice[]>(this.url)
      .pipe(catchError(() => of(null))),
  );
  protected readonly result = toSignal(
    this.submit$.pipe(
      exhaustMap((selected) => {
        const documents = selected.map(({ id, kind }) => ({ id, kind }));
        this.reference.disableClose = true;
        return this.http.post<void>(this.url, { documents }).pipe(
          tap(() => this.reference.close(true)),
          map(() => 'success' as const),
          catchError(() => {
            this.reference.disableClose = false;
            return of('error' as const);
          }),
          startWith('sending' as const),
        );
      }),
    ),
  );

  toggle(choice: AttachmentChoice, checked: boolean): void {
    this.selected.update((current) =>
      checked
        ? [...current, choice]
        : current.filter((item) => item !== choice),
    );
  }

  submit(): void {
    const selected = this.selected();
    if (selected.length > 0) {
      this.submit$.next(selected);
    }
  }
}
