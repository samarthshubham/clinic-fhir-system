import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { AuthService, Role } from '@care-platform/auth';
import { MessageThreadSummary } from './message.models';
import { MessageService } from './message.service';

const THREADS = '/api/messages/threads';

const thread = (unreadCount: number) =>
  ({ id: `t${unreadCount}`, unreadCount }) as MessageThreadSummary;

describe(MessageService.name, () => {
  let http: HttpTestingController;
  let service: MessageService;

  function setup(role: Role): void {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        {
          provide: AuthService,
          useValue: { hasRole: (...wanted: Role[]) => wanted.includes(role) },
        },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    service = TestBed.inject(MessageService);
  }

  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  function tick(ms = 0): void {
    TestBed.tick();
    vi.advanceTimersByTime(ms);
  }

  const answer = (items: MessageThreadSummary[]) =>
    http.expectOne(THREADS).flush({ items, total: items.length });

  it('should poll every 30 seconds and add up the unread messages', () => {
    setup('CLINICIAN');
    const counts: number[] = [];
    const sub = service.unreadCount$.subscribe((count) => counts.push(count));
    tick();
    answer([thread(1), thread(2)]);

    tick(30_000);
    answer([thread(0)]);

    expect(counts).toEqual([3, 0]);
    sub.unsubscribe();
  });

  it('should keep the last conversations when a refresh fails', () => {
    setup('ADMIN');
    const lists: (MessageThreadSummary[] | null)[] = [];
    const sub = service.threads$.subscribe((list) => lists.push(list));
    tick();
    http.expectOne(THREADS).flush(null, { status: 503, statusText: 'Down' });
    service.refresh();
    answer([thread(1)]);
    service.refresh();
    http.expectOne(THREADS).flush(null, { status: 503, statusText: 'Down' });

    expect(lists).toEqual([null, [thread(1)], [thread(1)]]);
    sub.unsubscribe();
  });

  it('should ask for nothing on behalf of the front desk', () => {
    setup('FRONT_DESK');
    const counts: number[] = [];
    const sub = service.unreadCount$.subscribe((count) => counts.push(count));
    tick(30_000);

    http.expectNone(THREADS);
    expect(counts).toEqual([0]);
    sub.unsubscribe();
  });

  it('should open, reply to and resolve a conversation', () => {
    setup('CLINICIAN');
    const sub = service.threads$.subscribe();
    tick();
    answer([]);

    service.openThread('t/1').subscribe();
    http.expectOne(`${THREADS}/t%2F1`).flush({});
    answer([]);
    service.reply('t1', 'Yes.').subscribe();
    const reply = http.expectOne(`${THREADS}/t1/replies`);
    expect(reply.request.body).toEqual({ text: 'Yes.' });
    reply.flush({});
    answer([]);
    service.resolve('t1').subscribe();
    const resolve = http.expectOne(`${THREADS}/t1/resolve`);
    expect(resolve.request.method).toBe('POST');
    resolve.flush({});
    answer([]);
    sub.unsubscribe();
  });
});
