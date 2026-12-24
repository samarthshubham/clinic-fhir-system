import {
  ChangeDetectionStrategy,
  Component,
  computed,
  inject,
  input,
} from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { FormControl, ReactiveFormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { RouterLink } from '@angular/router';
import { AuthService } from '@care-platform/auth';
import { MessageThreadSummary } from '@core/message.models';
import { MessageService } from '@core/message.service';
import { initials } from '@shared/initials';
import { CpInboxThreadComponent } from './inbox-thread.component';
import { listTime } from './message-time';

@Component({
  selector: 'cp-inbox-messages',
  imports: [
    CpInboxThreadComponent,
    MatButtonModule,
    MatFormFieldModule,
    MatInputModule,
    ReactiveFormsModule,
    RouterLink,
  ],
  templateUrl: './inbox-messages.component.html',
  styleUrl: './inbox-messages.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CpInboxMessagesComponent {
  readonly selectedId = input<string | null>(null);
  private readonly messages = inject(MessageService);
  private readonly auth = inject(AuthService);

  protected readonly search = new FormControl('', { nonNullable: true });
  private readonly term = toSignal(this.search.valueChanges, {
    initialValue: '',
  });
  protected readonly threads = toSignal(this.messages.threads$);
  protected readonly matches = computed(() => {
    const term = this.term().trim().toLowerCase();
    return (this.threads() ?? []).filter((thread) =>
      [thread.patientName, thread.topic, thread.lastMessagePreview].some(
        (value) => value?.toLowerCase().includes(term),
      ),
    );
  });
  protected readonly initials = initials;
  protected readonly listTime = listTime;

  protected retry(): void {
    this.messages.refresh();
  }

  protected previewPrefix(thread: MessageThreadSummary): string {
    if (thread.lastSenderType !== 'practitioner') return '';
    const own = thread.careTeamName === this.auth.user()?.name;
    return `${own ? 'You' : (thread.careTeamName ?? 'Care team')}: `;
  }
}
