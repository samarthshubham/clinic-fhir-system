import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { provideRouter, Router } from '@angular/router';
import { of } from 'rxjs';
import { MessageThreadSummary } from '@shared/models/patient-app.models';
import { PatientSelectService } from '@shared/services/patient-select.service';
import { MessagesComponent } from './messages.component';

const thread = (
  over: Partial<MessageThreadSummary> = {},
): MessageThreadSummary => ({
  id: 't1',
  topic: 'Cetirizine with my new medication',
  status: 'open',
  lastMessageAt: '2026-11-30T09:00:00Z',
  lastMessagePreview: 'Yes, that is fine.',
  lastSenderType: 'practitioner',
  unreadCount: 1,
  careTeamName: 'Anika Patel',
  ...over,
});

const LIST = '/api/messages/threads';

describe(MessagesComponent.name, () => {
  let fixture: ComponentFixture<MessagesComponent>;
  let http: HttpTestingController;
  let el: HTMLElement;

  beforeEach(() => {
    vi.useFakeTimers();
    TestBed.configureTestingModule({
      imports: [MessagesComponent],
      providers: [
        provideRouter([]),
        provideHttpClient(),
        provideHttpClientTesting(),
        {
          provide: PatientSelectService,
          useValue: { selectedId: signal('p1') },
        },
      ],
    });
    fixture = TestBed.createComponent(MessagesComponent);
    fixture.detectChanges();
    vi.advanceTimersByTime(0);
    http = TestBed.inject(HttpTestingController);
    el = fixture.nativeElement;
  });

  afterEach(() => vi.useRealTimers());

  function answer(items: MessageThreadSummary[]): void {
    http.expectOne(LIST).flush({ items, total: items.length });
    fixture.detectChanges();
  }

  it('lists conversations in the order the API gives them, with an unread dot', () => {
    answer([
      thread(),
      thread({ id: 't2', topic: 'Visit summary', unreadCount: 0 }),
    ]);

    const cards = Array.from(el.querySelectorAll('.pa-msg-card'));
    expect(cards.length).toBe(2);
    expect(cards[0].textContent).toContain('Anika Patel');
    expect(cards[0].textContent).toContain('Cetirizine with my new medication');
    expect(cards[0].textContent).toContain('Yes, that is fine.');
    expect(cards[0].textContent).toContain('Nov 30');
    expect(cards[0].querySelector('.pa-thread-avatar')?.textContent).toContain(
      'AP',
    );
    expect(cards[0].querySelector('[aria-label="Unread"]')).toBeTruthy();
    expect(cards[1].querySelector('[aria-label="Unread"]')).toBeNull();
    expect(cards[0].getAttribute('href')).toContain('thread=t1');
  });

  it('names an unanswered conversation after the care team', () => {
    answer([thread({ careTeamName: null })]);

    expect(el.querySelector('.pa-thread-name')?.textContent).toContain(
      'Care team',
    );
  });

  it('keeps the emergency banner and the empty state without conversations', () => {
    answer([]);

    expect(el.textContent).toContain('For emergencies, call 911.');
    expect(el.textContent).toContain('No messages yet');
  });

  it('refreshes every 30 seconds and keeps the list when a refresh fails', () => {
    answer([thread()]);

    vi.advanceTimersByTime(30_000);
    http.expectOne(LIST).flush(null, { status: 503, statusText: 'Down' });
    fixture.detectChanges();
    expect(el.querySelectorAll('.pa-msg-card').length).toBe(1);

    vi.advanceTimersByTime(30_000);
    answer([thread(), thread({ id: 't2' })]);
    expect(el.querySelectorAll('.pa-msg-card').length).toBe(2);
  });

  it('offers a retry when the first load fails', () => {
    http.expectOne(LIST).flush(null, { status: 503, statusText: 'Down' });
    fixture.detectChanges();

    el.querySelector<HTMLButtonElement>('[role="alert"] button')!.click();
    answer([thread()]);

    expect(el.querySelector('[role="alert"]')).toBeNull();
  });

  it('opens the conversation started from New message', () => {
    answer([]);
    const open = vi
      .spyOn(fixture.debugElement.injector.get(MatDialog), 'open')
      .mockReturnValue({ afterClosed: () => of('t9') } as never);
    const navigate = vi
      .spyOn(TestBed.inject(Router), 'navigate')
      .mockResolvedValue(true);

    el.querySelector<HTMLButtonElement>('[aria-label="New message"]')!.click();

    expect(open).toHaveBeenCalled();
    expect(navigate).toHaveBeenCalledWith(
      [],
      expect.objectContaining({ queryParams: { thread: 't9' } }),
    );
  });
});
