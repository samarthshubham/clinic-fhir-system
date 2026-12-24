import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { BehaviorSubject } from 'rxjs';
import { AuthService } from '@care-platform/auth';
import { MessageThreadSummary } from '@core/message.models';
import { MessageService } from '@core/message.service';
import { CpInboxMessagesComponent } from './inbox-messages.component';

const thread = (
  over: Partial<MessageThreadSummary> = {},
): MessageThreadSummary => ({
  id: 't1',
  patientId: 'p1',
  patientName: 'Priya Nair',
  topic: 'Cetirizine with my new medication',
  status: 'open',
  lastMessageAt: '2026-11-30T09:00:00',
  lastMessagePreview: 'Yes, that is fine.',
  lastSenderType: 'practitioner',
  unreadCount: 0,
  careTeamName: 'Anika Patel',
  ...over,
});

describe(CpInboxMessagesComponent.name, () => {
  let threads: BehaviorSubject<MessageThreadSummary[] | null>;
  let refresh: ReturnType<typeof vi.fn>;
  let fixture: ComponentFixture<CpInboxMessagesComponent>;
  let el: HTMLElement;

  beforeEach(async () => {
    threads = new BehaviorSubject<MessageThreadSummary[] | null>([
      thread(),
      thread({
        id: 't2',
        patientName: 'Gerald Horton',
        topic: 'Home BP readings',
        lastSenderType: 'patient',
        lastMessagePreview: 'Should I change anything?',
        unreadCount: 1,
        careTeamName: null,
      }),
      thread({ id: 't3', patientName: null, careTeamName: 'Sam Rivera' }),
    ]);
    refresh = vi.fn();
    await TestBed.configureTestingModule({
      imports: [CpInboxMessagesComponent],
      providers: [
        provideRouter([]),
        {
          provide: MessageService,
          useValue: { threads$: threads, refresh },
        },
        {
          provide: AuthService,
          useValue: { user: () => ({ name: 'Anika Patel' }) },
        },
      ],
    }).compileComponents();
    fixture = TestBed.createComponent(CpInboxMessagesComponent);
    await fixture.whenStable();
    el = fixture.nativeElement;
  });

  const rows = () =>
    Array.from(el.querySelectorAll<HTMLAnchorElement>('.messages__thread'));
  const text = (node: Element) => node.textContent!.replace(/\s+/g, ' ').trim();

  async function type(term: string): Promise<void> {
    const input = el.querySelector<HTMLInputElement>('input[type="search"]')!;
    input.value = term;
    input.dispatchEvent(new Event('input'));
    await fixture.whenStable();
  }

  it('should list who wrote what, with unread conversations marked', () => {
    expect(rows().map(text)).toEqual([
      'PNPriya NairNov 30Cetirizine with my new medicationYou: Yes, that is fine.',
      'GHGerald HortonNov 30Home BP readingsShould I change anything?Unread',
      expect.stringContaining('Unknown patient'),
    ]);
    expect(text(rows()[2])).toContain('Sam Rivera: Yes, that is fine.');
    expect(rows()[0].querySelector('.messages__avatar')?.textContent).toBe(
      'PN',
    );
    expect(rows()[1].classList).toContain('messages__thread--unread');
    expect(rows()[0].classList).not.toContain('messages__thread--unread');
    expect(rows()[1].getAttribute('href')).toContain('tab=messages&thread=t2');
  });

  it('should search patients, topics and messages', async () => {
    await type('gerald');
    expect(rows()).toHaveLength(1);
    await type('CETIRIZINE');
    expect(rows()).toHaveLength(2);
    await type('change anything');
    expect(rows()).toHaveLength(1);
    await type('zzz');
    expect(el.textContent).toContain('No conversations match your search.');
  });

  it('should say when there are no conversations', async () => {
    threads.next([]);
    await fixture.whenStable();

    expect(el.textContent).toContain('No conversations yet.');
    expect(el.textContent).toContain('Select a conversation');
  });

  it('should offer a retry when the conversations cannot be loaded', async () => {
    threads.next(null);
    await fixture.whenStable();

    el.querySelector<HTMLButtonElement>('[role="alert"] button')!.click();

    expect(refresh).toHaveBeenCalled();
  });
});
