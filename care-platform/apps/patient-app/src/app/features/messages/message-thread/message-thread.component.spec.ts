import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { MessageThread } from '@shared/models/patient-app.models';
import { PatientSelectService } from '@shared/services/patient-select.service';
import { CpMessageThreadComponent } from './message-thread.component';

const URL = '/api/messages/threads/t1';

const conversation: MessageThread = {
  id: 't1',
  topic: 'Cetirizine with my new medication',
  status: 'open',
  lastMessageAt: '2026-11-30T09:00:00Z',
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
      sentAt: '2026-11-30T08:00:00Z',
    },
    {
      id: 'm2',
      senderType: 'practitioner',
      senderName: 'Anika Patel',
      text: 'Yes.',
      sentAt: '2026-11-30T09:00:00Z',
    },
  ],
};

describe(CpMessageThreadComponent.name, () => {
  let fixture: ComponentFixture<CpMessageThreadComponent>;
  let component: CpMessageThreadComponent;
  let http: HttpTestingController;
  let el: HTMLElement;

  beforeEach(() => {
    vi.useFakeTimers();
    TestBed.configureTestingModule({
      imports: [CpMessageThreadComponent],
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
    fixture = TestBed.createComponent(CpMessageThreadComponent);
    fixture.componentRef.setInput('threadId', 't1');
    component = fixture.componentInstance;
    fixture.detectChanges();
    vi.advanceTimersByTime(0);
    http = TestBed.inject(HttpTestingController);
    el = fixture.nativeElement;
  });

  afterEach(() => vi.useRealTimers());

  function load(thread = conversation): void {
    http.expectOne(URL).flush(thread);
    fixture.detectChanges();
  }

  function send(text: string): void {
    component.message.setValue(text);
    el.querySelector<HTMLButtonElement>('[aria-label="Send"]')!.click();
    fixture.detectChanges();
  }

  it('shows the patient on the right and the care team on the left', () => {
    load();

    const items = Array.from(el.querySelectorAll('.app-thread__item'));
    expect(items.length).toBe(2);
    expect(items[0].classList).toContain('app-thread__item--own');
    expect(items[0].textContent).toContain('You');
    expect(items[1].classList).not.toContain('app-thread__item--own');
    expect(items[1].textContent).toContain('Anika Patel');
    expect(el.querySelector('h2')?.textContent).toContain(
      'Cetirizine with my new medication',
    );
  });

  it('sends a reply, clears the box and reloads the conversation', () => {
    load();
    send('  Thank you  ');

    const request = http.expectOne(`${URL}/replies`);
    expect(request.request.body).toEqual({ text: 'Thank you' });
    request.flush({ id: 'm3' });
    fixture.detectChanges();

    expect(component.message.value).toBe('');
    load();
  });

  it('keeps the text and says so when a reply fails', () => {
    load();
    send('Thank you');

    http
      .expectOne(`${URL}/replies`)
      .flush(null, { status: 503, statusText: 'Down' });
    fixture.detectChanges();

    expect(component.message.value).toBe('Thank you');
    expect(el.querySelector('[role="alert"]')?.textContent).toContain(
      "wasn't sent",
    );
  });

  it('does not send a blank message', () => {
    load();
    send('   ');

    http.expectNone(`${URL}/replies`);
    expect(el.textContent).toContain('Write a message first');
  });

  it('sends on Enter but not on Shift+Enter', () => {
    load();
    component.message.setValue('Hello');
    const textarea = el.querySelector('textarea')!;

    textarea.dispatchEvent(
      new KeyboardEvent('keydown', { key: 'Enter', shiftKey: true }),
    );
    http.expectNone(`${URL}/replies`);

    textarea.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter' }));
    http.expectOne(`${URL}/replies`).flush({ id: 'm3' });
  });

  it('reports a conversation that cannot be loaded', () => {
    http.expectOne(URL).flush(null, { status: 404, statusText: 'Not found' });
    fixture.detectChanges();

    expect(el.querySelector('[role="alert"]')?.textContent).toContain(
      "couldn't be loaded",
    );
    expect(el.querySelector('textarea')).toBeNull();
  });

  it('loads the next conversation when another one is opened', () => {
    load();
    component.message.setValue('draft');

    fixture.componentRef.setInput('threadId', 't2');
    fixture.detectChanges();
    vi.advanceTimersByTime(0);

    expect(component.message.value).toBe('');
    expect(el.querySelector('.app-thread__item')).toBeNull();
    http.expectOne('/api/messages/threads/t2').flush(conversation);
  });
});
