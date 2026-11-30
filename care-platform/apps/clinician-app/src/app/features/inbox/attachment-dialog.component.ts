import { HttpClient } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  Component,
  inject,
  signal,
} from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import {
  MAT_DIALOG_DATA,
  MatDialogModule,
  MatDialogRef,
} from '@angular/material/dialog';
import { catchError, exhaustMap, map, of, startWith, Subject, tap } from 'rxjs';

import {
  CpDocumentPickerComponent,
  DocumentChoice,
  DocumentSelection,
} from '@shared/cp-document-picker/cp-document-picker.component';

@Component({
  selector: 'cp-attachment-dialog',
  imports: [MatDialogModule, CpDocumentPickerComponent, MatButtonModule],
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
  private readonly submit$ = new Subject<DocumentSelection[]>();

  protected readonly selected = signal<DocumentSelection[]>([]);
  protected readonly choices = toSignal(
    this.http.get<DocumentChoice[]>(this.url).pipe(catchError(() => of(null))),
  );
  protected readonly result = toSignal(
    this.submit$.pipe(
      exhaustMap((documents) => {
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

  submit(): void {
    const selected = this.selected();
    if (selected.length > 0) {
      this.submit$.next(selected);
    }
  }
}
