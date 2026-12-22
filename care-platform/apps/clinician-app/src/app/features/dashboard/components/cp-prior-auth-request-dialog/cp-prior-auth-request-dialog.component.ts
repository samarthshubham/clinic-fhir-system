import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { MatButtonModule } from '@angular/material/button';
import { MAT_DIALOG_DATA, MatDialogModule } from '@angular/material/dialog';
import {
  PRIOR_AUTH_STATUS_LABEL,
  TrackedPriorAuth,
} from '@features/dashboard/prior-auth.service';

export interface PriorAuthRequestDialogData {
  orderName: string;
  auth: TrackedPriorAuth;
}

@Component({
  selector: 'cp-prior-auth-request-dialog',
  imports: [DatePipe, MatButtonModule, MatDialogModule],
  templateUrl: './cp-prior-auth-request-dialog.component.html',
  styleUrl: './cp-prior-auth-request-dialog.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CpPriorAuthRequestDialogComponent {
  protected readonly data = inject<PriorAuthRequestDialogData>(MAT_DIALOG_DATA);
  protected readonly statusLabels = PRIOR_AUTH_STATUS_LABEL;
}
