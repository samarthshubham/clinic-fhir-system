import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { ScheduleService } from './schedule.service';

describe('ScheduleService', () => {
  let service: ScheduleService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(ScheduleService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('should list a date range, optionally for one practitioner', () => {
    service.list('2026-06-01', '2026-06-07', null).subscribe();
    service.list('2026-06-01', '2026-06-07', 'user-clinician').subscribe();

    const [all, mine] = http.match((r) => r.url === '/api/appointments');
    expect(all.request.params.toString()).toBe('from=2026-06-01&to=2026-06-07');
    expect(mine.request.params.get('practitionerId')).toBe('user-clinician');
    all.flush({ items: [], total: 0 });
    mine.flush({ items: [], total: 0 });
  });

  it('should book and change the status of an appointment', () => {
    service
      .book({
        patientId: 'p1',
        practitionerId: null,
        start: '2026-06-01T09:00:00',
        end: '2026-06-01T09:30:00',
        description: null,
        status: 'booked',
      })
      .subscribe();
    service.changeStatus('a1', 'arrived').subscribe();

    expect(http.expectOne('/api/appointments').request.method).toBe('POST');
    const status = http.expectOne('/api/appointments/a1/status');
    expect(status.request.body).toEqual({ status: 'arrived' });
  });
});
