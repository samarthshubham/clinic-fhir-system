import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of, Subject, throwError } from 'rxjs';
import { MessageThread } from '@core/message.models';
import { MessageService } from '@core/message.service';
import { PatientService } from '@features/patients/services/patient.service';
import { CpInboxThreadComponent } from './inbox-thread.component';

const conversation: MessageThread = {
  id: 't1',
  patientId: 'p1',
  patientName: 'Priya Nair',
  topic: 'Cetirizine with my new medication',
  status: 'open',
  lastMessageAt: '2026-11-30T09:00:00',
  lastMessagePreview: 'Yes.',
  lastSenderType: 'practitioner',
  unreadCount: 0,
  careTeamName: 'Anika Patel',
  messages: [
    {
      id: 'm1',
      senderType: 'patient',
      senderName: 'Priya Nair',
      text: 'Can I keep taking it?',
      sentAt: '2026-11-30T08:00:00',
      readAt: '2026-11-30T08:30:00',
    },
    {
      id: 'm2',
      senderType: 'practitioner',
      senderName: 'Anika Patel',
      text: 'Yes.',
      sentAt: '2026-11-30T09:00:00',
      readAt: '2026-11-30T09:30:00',
    },
  ],
};

describe(CpInboxThreadComponent.name, () => {
  let messages: {
    openThread: ReturnType<typeof vi.fn>;
    reply: ReturnType<typeof vi.fn>;
    resolve: ReturnType<typeof vi.fn>;
  };
  let fixture: ComponentFixture<CpInboxThreadComponent>;
  let el: HTMLElement;

  beforeEach(async () => {
    messages = {
      openThread: vi.fn(() => of(conversation)),
      reply: vi.fn(() => of({ id: 'm3' })),
      resolve: vi.fn(() => of(conversation)),
    };
    await TestBed.configureTestingModule({
      imports: [CpInboxThreadComponent],
      providers: [
        provideRouter([]),
        { provide: MessageService, useValue: messages },
        {
          provide: PatientService,
          useValue: {
            getPatient: () =>
              of({ id: 'p1', firstName: 'Priya', mrn: 'PX-00010001' }),
          },
        },
      ],
    }).compileComponents();
  });

  async function render(): Promise<void> {
    fixture = TestBed.createComponent(CpInboxThreadComponent);
    fixture.componentRef.setInput('threadId', 't1');
    el = fixture.nativeElement;
    await vi.waitFor(async () => {
      await fixture.whenStable();
      expect(el.textContent).not.toContain('Loading conversation');
    });
  }

  const text = (node: Element | null) =>
    node?.textContent?.replace(/\s+/g, ' ').trim() ?? '';
  const button = (label: string) =>
    Array.from(el.querySelectorAll('button')).find(
      (candidate) => text(candidate) === label,
    )!;

  async function send(value: string): Promise<void> {
    const textarea = el.querySelector('textarea')!;
    textarea.value = value;
    textarea.dispatchEvent(new Event('input'));
    button('Send').click();
    await fixture.whenStable();
  }

  it('should show the topic, patient, chart links and messages', async () => {
    await render();

    expect(text(el.querySelector('h2'))).toBe(
      'Cetirizine with my new medication',
    );
    expect(text(el.querySelector('.thread__patient'))).toBe(
      'Priya Nair · PX-00010001',
    );
    const links = Array.from(el.querySelectorAll('a')).map((link) =>
      link.getAttribute('href'),
    );
    expect(links).toEqual(['/patients/p1', '/patients/p1']);
    const items = Array.from(el.querySelectorAll('.thread__item'));
    expect(text(items[0])).toBe(
      'Can I keep taking it? Priya Nair · Nov 30, 8:00 AM',
    );
    expect(text(items[1])).toBe('Yes. Anika Patel · Nov 30, 9:00 AM · Read');
    expect(items[1].classList).toContain('thread__item--team');
    expect(text(el.querySelector('mat-label'))).toBe('Reply to Priya');
    expect(text(el)).toContain(
      'Patients see replies in the Vitalist app. Not for urgent issues.',
    );
  });

  it('should send a trimmed reply, clear the box and reload', async () => {
    await render();

    await send('  Yes, keep taking it.  ');

    expect(messages.reply).toHaveBeenCalledWith('t1', 'Yes, keep taking it.');
    expect(el.querySelector('textarea')!.value).toBe('');
    expect(messages.openThread).toHaveBeenCalledTimes(2);
  });

  it('should keep the reply and say so when it is not sent', async () => {
    messages.reply.mockReturnValue(throwError(() => new Error('down')));
    await render();

    await send('Yes.');

    expect(el.querySelector('textarea')!.value).toBe('Yes.');
    expect(text(el.querySelector('[role="alert"]'))).toContain("wasn't sent");
  });

  it('should not send a blank reply', async () => {
    await render();

    await send('   ');

    expect(messages.reply).not.toHaveBeenCalled();
    expect(text(el)).toContain('Write a reply first');
  });

  it('should mark the conversation resolved', async () => {
    const resolved = new Subject<MessageThread>();
    messages.resolve.mockReturnValue(resolved);
    await render();

    button('Mark resolved').click();
    await fixture.whenStable();
    expect(button('Mark resolved').disabled).toBe(true);

    messages.openThread.mockReturnValue(
      of({ ...conversation, status: 'resolved' }),
    );
    resolved.next(conversation);
    resolved.complete();
    await fixture.whenStable();

    expect(messages.resolve).toHaveBeenCalledWith('t1');
    expect(button('Mark resolved')).toBeUndefined();
    expect(text(el.querySelector('.cp-status-badge'))).toBe('Resolved');
  });

  it('should say when resolving or loading fails', async () => {
    messages.resolve.mockReturnValue(throwError(() => new Error('down')));
    await render();

    button('Mark resolved').click();
    await fixture.whenStable();
    expect(text(el.querySelector('[role="alert"]'))).toContain(
      'Could not mark this conversation resolved.',
    );

    messages.openThread.mockReturnValue(throwError(() => new Error('gone')));
    fixture.componentRef.setInput('threadId', 't9');
    await vi.waitFor(async () => {
      await fixture.whenStable();
      expect(text(el)).toContain("This conversation couldn't be loaded.");
    });
    expect(el.querySelector('textarea')).toBeNull();
  });
});
