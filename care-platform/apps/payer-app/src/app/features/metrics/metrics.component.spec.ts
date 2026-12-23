import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { CpMetricsComponent } from './metrics.component';

describe('CpMetricsComponent', () => {
  const path = '/api/metrics/prior-auth';
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('displays the period outcome shares and decision median from the API', async () => {
    const fixture = TestBed.createComponent(CpMetricsComponent);
    await fixture.whenStable();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('mat-progress-bar')).not.toBeNull();

    http.expectOne(`${path}?period=30d`).flush({
      period: '30d',
      total: 4,
      approved: { count: 1, percent: 25 },
      denied: { count: 1, percent: 25 },
      pended: { count: 2, percent: 50 },
      medianDecisionSeconds: 395,
    });
    await fixture.whenStable();
    const cards = Array.from(
      el.querySelectorAll('mat-card'),
      (card) => card.textContent,
    );
    expect(cards[0]).toMatch(/Approved\s*25%\s*1 of 4/);
    expect(cards[1]).toMatch(/Denied\s*25%\s*1 of 4/);
    expect(cards[2]).toMatch(/Pended\s*50%\s*2 of 4/);
    expect(cards[3]).toMatch(/Median decision time\s*395 s/);
    expect(cards[4]).toMatch(/Outcome mix\s*Approved 1\s*Denied 1\s*Pended 2/);
    expect(
      el.querySelector<HTMLElement>('.app-metrics__segment--pended')?.style
        .width,
    ).toBe('50%');
  });

  it('cancels the old request when the reporting period changes', async () => {
    const fixture = TestBed.createComponent(CpMetricsComponent);
    const initial = http.expectOne(`${path}?period=30d`);
    await fixture.whenStable();
    (fixture.nativeElement as HTMLElement)
      .querySelector<HTMLButtonElement>('button[aria-label="Last 7 days"]')!
      .click();
    expect(initial.cancelled).toBe(true);

    http.expectOne(`${path}?period=7d`).flush({
      period: '7d',
      total: 0,
      approved: { count: 0, percent: 0 },
      denied: { count: 0, percent: 0 },
      pended: { count: 0, percent: 0 },
      medianDecisionSeconds: null,
    });
    await fixture.whenStable();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('[role="status"]')?.textContent).toContain(
      'No prior authorization requests in this period',
    );
  });

  it('retries a failed report and shows when there are no final decisions', async () => {
    const fixture = TestBed.createComponent(CpMetricsComponent);
    http
      .expectOne(`${path}?period=30d`)
      .flush({}, { status: 503, statusText: 'Unavailable' });
    await fixture.whenStable();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('[role="alert"]')?.textContent).toContain(
      'Could not load',
    );
    el.querySelector<HTMLButtonElement>('[role="alert"] button')?.click();
    http.expectOne(`${path}?period=30d`).flush({
      period: '30d',
      total: 1,
      approved: { count: 0, percent: 0 },
      denied: { count: 0, percent: 0 },
      pended: { count: 1, percent: 100 },
      medianDecisionSeconds: null,
    });
    await fixture.whenStable();
    expect(el.textContent).toContain('No final decisions');
    expect(el.textContent).toContain('1 request');
  });
});
