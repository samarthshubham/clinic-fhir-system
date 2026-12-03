import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { CpProviderImportComponent } from './provider-import.component';

describe('CpProviderImportComponent', () => {
  const imports = '/api/provider-imports';
  const job = '5c166b90-0f41-48d7-a2a4-e31063eb38dd';
  let http: HttpTestingController;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [CpProviderImportComponent],
      providers: [provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents();
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    http.verify();
    vi.useRealTimers();
  });

  it('polls until completion and renders the import counts', async () => {
    const fixture = TestBed.createComponent(CpProviderImportComponent);
    await fixture.whenStable();
    vi.useFakeTimers();
    fixture.nativeElement.querySelector('button').click();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('button').disabled).toBe(true);
    http.expectOne({ method: 'POST', url: imports }).flush({ jobId: job });
    http.expectOne({ method: 'POST', url: `${imports}/${job}/poll` }).flush({
      retryAfterSeconds: 1,
      imported: 0,
      unchanged: 0,
      unmatched: 0,
    });
    await vi.advanceTimersByTimeAsync(1000);
    http.expectOne({ method: 'POST', url: `${imports}/${job}/poll` }).flush({
      retryAfterSeconds: null,
      imported: 8,
      unchanged: 2,
      unmatched: 1,
    });
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelector('[role=status]').textContent,
    ).toContain('Imported 8. Already up to date 2. Unmatched 1.');
    expect(fixture.nativeElement.querySelector('button').disabled).toBe(false);
  });

  it('announces a failure and allows another attempt', async () => {
    const fixture = TestBed.createComponent(CpProviderImportComponent);
    await fixture.whenStable();
    fixture.nativeElement.querySelector('button').click();
    http
      .expectOne(imports)
      .flush(null, { status: 503, statusText: 'Service Unavailable' });
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelector('[role=status]').textContent,
    ).toContain('The import could not be completed');
    expect(fixture.nativeElement.querySelector('button').disabled).toBe(false);
  });
});
