import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import {
  FormControl,
  FormGroup,
  ReactiveFormsModule,
  Validators,
} from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatDialogModule, MatDialogRef } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { catchError, exhaustMap, map, of, startWith, Subject, tap } from 'rxjs';
import { NewMessageThread } from '@shared/models/patient-app.models';
import { PatientAppService } from '@shared/services/patient-app.service';
import { notBlank } from '../not-blank';

type SendState = 'idle' | 'sending' | 'error';

@Component({
  selector: 'cp-new-message-dialog',
  templateUrl: './new-message-dialog.component.html',
  styleUrl: './new-message-dialog.component.scss',
  imports: [
    ReactiveFormsModule,
    MatButtonModule,
    MatDialogModule,
    MatFormFieldModule,
    MatInputModule,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CpNewMessageDialogComponent {
  private readonly patientService = inject(PatientAppService);
  private readonly dialogRef =
    inject<MatDialogRef<CpNewMessageDialogComponent, string>>(MatDialogRef);
  private readonly submit$ = new Subject<NewMessageThread>();

  readonly form = new FormGroup({
    topic: new FormControl('', {
      nonNullable: true,
      validators: [notBlank, Validators.maxLength(120)],
    }),
    text: new FormControl('', {
      nonNullable: true,
      validators: [notBlank, Validators.maxLength(2000)],
    }),
  });

  readonly state = toSignal(
    this.submit$.pipe(
      exhaustMap((message) =>
        this.patientService.startMessageThread(message).pipe(
          tap((thread) => this.dialogRef.close(thread.id)),
          map((): SendState => 'idle'),
          catchError(() => of<SendState>('error')),
          startWith<SendState>('sending'),
        ),
      ),
    ),
    { initialValue: 'idle' },
  );

  submit(): void {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }
    const { topic, text } = this.form.getRawValue();
    this.submit$.next({ topic: topic.trim(), text: text.trim() });
  }
}
