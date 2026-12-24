import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { MessageInboxService } from './message-inbox.service';
import { PatientSelectService } from './patient-select.service';

describe(MessageInboxService.name, () => {
  const patientId = signal<string | null>('p1');
  const url = '/api/messages/unread-count';
  let http: HttpTestingController;
  let counts: number[];

  beforeEach(() => {
    vi.useFakeTimers();
    patientId.set('p1');
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: PatientSelectService, useValue: { selectedId: patientId } },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    counts = [];
    TestBed.inject(MessageInboxService).unreadCount$.subscribe((count) =>
      counts.push(count),
    );
    TestBed.tick();
    vi.advanceTimersByTime(0);
  });

  afterEach(() => {
    http.verify();
    vi.useRealTimers();
  });

  it('reads the unread count now, every 30 seconds and after a change', () => {
    http.expectOne(url).flush({ unreadCount: 2 });
    vi.advanceTimersByTime(30_000);
    http.expectOne(url).flush({ unreadCount: 1 });
    TestBed.inject(MessageInboxService).refresh();
    http.expectOne(url).flush({ unreadCount: 0 });

    expect(counts).toEqual([2, 1, 0]);
  });

  it('keeps the last count when a refresh fails', () => {
    http.expectOne(url).flush({ unreadCount: 2 });
    vi.advanceTimersByTime(30_000);
    http.expectOne(url).flush(null, { status: 503, statusText: 'Down' });
    vi.advanceTimersByTime(30_000);
    http.expectOne(url).flush({ unreadCount: 3 });

    expect(counts).toEqual([2, 3]);
  });

  it('drops the count and stops polling after sign-out', () => {
    http.expectOne(url).flush({ unreadCount: 2 });
    patientId.set(null);
    TestBed.tick();
    vi.advanceTimersByTime(60_000);

    expect(counts).toEqual([2, 0]);
  });
});
