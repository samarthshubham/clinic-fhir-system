import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { Router, provideRouter } from '@angular/router';
import { TestBed } from '@angular/core/testing';
import { QueueComponent } from './queue.component';

describe('QueueComponent', () => {
  const path = '/api/prior-auths?status=pended';
  const standard = {
    claimId: 'standard',
    authorizationReference: 'PHP-PA-0001',
    memberId: 'PHP-10006',
    memberName: 'Tony Stark',
    service: 'Cardiac stress test',
    expedited: false,
    decisionDeadline: '2026-11-26T15:00:00Z',
    secondsRemaining: -86400,
    breached: true,
  };
  const expedited = {
    ...standard,
    claimId: 'expedited',
    memberName: 'Sooner expedited',
    expedited: true,
    decisionDeadline: '2026-11-28T14:30:00+00:00',
    secondsRemaining: 5400,
    breached: false,
  };
  const later = {
    ...expedited,
    claimId: 'later',
    memberName: 'Later expedited',
    decisionDeadline: '2026-11-28T15:30:00Z',
    secondsRemaining: 0,
  };

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
      ],
    });
  });

  afterEach(() => TestBed.inject(HttpTestingController).verify());

  it('shows loading and an empty queue', async () => {
    const fixture = TestBed.createComponent(QueueComponent);
    await fixture.whenStable();
    const el = fixture.nativeElement as HTMLElement;
    expect(
      el.querySelector('[aria-label="Loading review queue"]'),
    ).not.toBeNull();

    TestBed.inject(HttpTestingController).expectOne(path).flush({ items: [] });
    await fixture.whenStable();
    expect(el.querySelector('h1')?.textContent).toBe('Review queue');
    expect(el.querySelector('[role="status"]')?.textContent).toContain(
      'No prior authorization requests to review',
    );
  });

  it('sorts by deadline, oldest first, and shows the breach', async () => {
    const fixture = TestBed.createComponent(QueueComponent);
    TestBed.inject(HttpTestingController)
      .expectOne(path)
      .flush({
        items: [standard, later, expedited],
      });
    await fixture.whenStable();
    const el = fixture.nativeElement as HTMLElement;
    const rows = Array.from(
      el.querySelectorAll('tbody tr'),
      (row) => row.textContent,
    );

    expect(rows).toHaveLength(3);
    expect(rows[0]).toContain('Tony Stark');
    expect(rows[0]).toContain('Breached');
    expect(rows[0]).toContain('1d 0h overdue');
    expect(rows[1]).toContain('Sooner expedited');
    expect(rows[1]).toContain('1h 30m left');
    expect(rows[2]).toContain('Later expedited');
    expect(rows[2]).toContain('Due now');
    expect(el.querySelector('tbody tr time')?.getAttribute('datetime')).toBe(
      standard.decisionDeadline,
    );
    expect(el.querySelector('.cp-page-header')?.textContent).toContain(
      '3 pending · 1 past deadline',
    );
  });

  function pill(el: HTMLElement, label: string): HTMLButtonElement {
    return Array.from(
      el.querySelectorAll<HTMLButtonElement>('cp-filter-pills button'),
    ).find((button) => button.textContent.trim() === label)!;
  }

  it('shows the initials, service code, reference and provider of each request', async () => {
    const fixture = TestBed.createComponent(QueueComponent);
    TestBed.inject(HttpTestingController)
      .expectOne(path)
      .flush({
        items: [
          {
            ...standard,
            serviceCode: '93015',
            serviceCodeSystem: 'http://www.ama-assn.org/go/cpt',
            providerName: 'Praxis Clinic',
          },
        ],
      });
    await fixture.whenStable();
    const row = (fixture.nativeElement as HTMLElement).querySelector(
      'tbody tr',
    )!;
    expect(row.querySelector('.cp-avatar')?.textContent?.trim()).toBe('TS');
    expect(row.textContent?.replace(/\s+/g, ' ')).toContain(
      'CPT 93015 · PHP-PA-0001',
    );
    expect(row.textContent).toContain('Praxis Clinic');
    expect(row.textContent).toContain('PHP-10006');
  });

  it('opens the review when a row is clicked', async () => {
    const fixture = TestBed.createComponent(QueueComponent);
    const navigate = vi
      .spyOn(TestBed.inject(Router), 'navigate')
      .mockResolvedValue(true);
    TestBed.inject(HttpTestingController)
      .expectOne(path)
      .flush({ items: [standard] });
    await fixture.whenStable();
    (fixture.nativeElement as HTMLElement)
      .querySelector<HTMLElement>('tbody td')!
      .click();
    expect(navigate).toHaveBeenCalledWith(['/queue', 'standard']);
  });

  it('filters the pended list to expedited requests', async () => {
    const fixture = TestBed.createComponent(QueueComponent);
    TestBed.inject(HttpTestingController)
      .expectOne(path)
      .flush({ items: [standard, expedited] });
    await fixture.whenStable();
    const el = fixture.nativeElement as HTMLElement;
    expect(pill(el, 'Pended').getAttribute('aria-pressed')).toBe('true');

    pill(el, 'Expedited').click();
    await fixture.whenStable();

    const rows = el.querySelectorAll('tbody tr');
    expect(rows).toHaveLength(1);
    expect(rows[0].textContent).toContain('Sooner expedited');
  });

  it('loads decided requests with their outcome and decision time', async () => {
    const fixture = TestBed.createComponent(QueueComponent);
    const http = TestBed.inject(HttpTestingController);
    http.expectOne(path).flush({ items: [] });
    await fixture.whenStable();
    const el = fixture.nativeElement as HTMLElement;

    pill(el, 'Decided').click();
    await fixture.whenStable();
    http.expectOne('/api/prior-auths?status=decided').flush({
      items: [
        {
          ...standard,
          outcome: 'approved',
          decidedAt: '2026-11-20T10:00:00Z',
        },
        {
          ...standard,
          claimId: 'denied',
          outcome: 'denied',
          decidedAt: '2026-11-19T10:00:00Z',
        },
      ],
      total: 2,
    });
    await fixture.whenStable();

    const rows = el.querySelectorAll('tbody tr');
    expect(rows[0].textContent).toContain('Approved');
    expect(rows[0].querySelector('time')?.getAttribute('datetime')).toBe(
      '2026-11-20T10:00:00Z',
    );
    expect(rows[1].textContent).toContain('Denied');
    expect(el.textContent).toContain('Newest decision first');
    expect(el.textContent).not.toContain('Time remaining');
  });

  it('says when nothing has been decided', async () => {
    const fixture = TestBed.createComponent(QueueComponent);
    const http = TestBed.inject(HttpTestingController);
    http.expectOne(path).flush({ items: [] });
    await fixture.whenStable();
    const el = fixture.nativeElement as HTMLElement;
    pill(el, 'Decided').click();
    await fixture.whenStable();
    http
      .expectOne('/api/prior-auths?status=decided')
      .flush({ items: [], total: 0 });
    await fixture.whenStable();
    expect(el.textContent).toContain('No decided requests');
  });

  it('can retry a failed queue request', async () => {
    const fixture = TestBed.createComponent(QueueComponent);
    const http = TestBed.inject(HttpTestingController);
    http.expectOne(path).flush({}, { status: 503, statusText: 'Unavailable' });
    await fixture.whenStable();

    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('[role="alert"]')?.textContent).toContain(
      'Could not load',
    );
    el.querySelector<HTMLButtonElement>('[role="alert"] button')?.click();
    http.expectOne(path).flush({
      items: [{ ...standard, secondsRemaining: 120, breached: false }],
    });
    await fixture.whenStable();
    expect(el.querySelector('tbody tr')?.textContent).toContain('2 min left');
    expect(
      fixture.componentInstance.remaining({
        ...standard,
        secondsRemaining: -1,
      }),
    ).toBe('Under 1 min overdue');
  });
});
