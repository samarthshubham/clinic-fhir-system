import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { InsuranceOverview } from '@shared/models/patient-app.models';
import { PatientSelectService } from '@shared/services/patient-select.service';
import { CpInsuranceComponent } from './insurance.component';

const response: InsuranceOverview = {
  coverage: {
    payerName: 'Praxis Health Plan',
    planName: 'Praxis Gold PPO',
    memberId: 'PHP-10001',
    status: 'active',
    periodStart: '2026-01-01',
    periodEnd: null,
  },
  priorAuthorizations: [
    {
      id: 'pa-1',
      reference: 'PHP-10001-PA',
      services: ['Polysomnography'],
      status: 'approved',
      updatedOn: '2026-02-15',
    },
  ],
  claims: [
    {
      id: 'claim-1',
      services: ['Laboratory services'],
      serviceDate: '2026-02-17',
      status: 'complete',
      billed: { value: 30, currency: 'USD' },
      paid: { value: 0, currency: 'USD' },
    },
  ],
};

describe(CpInsuranceComponent.name, () => {
  const patientId = signal<string | null>('p1');
  let fixture: ComponentFixture<CpInsuranceComponent>;
  let http: HttpTestingController;

  beforeEach(async () => {
    patientId.set('p1');
    TestBed.configureTestingModule({
      imports: [CpInsuranceComponent],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: PatientSelectService, useValue: { selectedId: patientId } },
      ],
    });
    fixture = TestBed.createComponent(CpInsuranceComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('loads the signed-in patient’s insurance through clinic-api', () => {
    expect(
      fixture.nativeElement.querySelector(
        '[aria-label="Loading insurance details"]',
      ),
    ).toBeTruthy();
    const request = http.expectOne('/api/patients/p1/insurance');
    expect(request.request.method).toBe('GET');
    request.flush(response);
    fixture.detectChanges();

    const text = fixture.nativeElement.textContent;
    expect(text).toContain('Praxis Gold PPO');
    expect(text).toContain('Approved');
    expect(text).toContain('Processed');
    expect(text).toContain('$0.00');
  });

  it('keeps empty sections legible when no payer membership is linked', () => {
    http.expectOne('/api/patients/p1/insurance').flush({
      coverage: null,
      priorAuthorizations: [],
      claims: [],
    });
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain(
      'No linked insurance coverage.',
    );
    expect(fixture.nativeElement.textContent).toContain(
      'No prior authorizations on file.',
    );
    expect(fixture.nativeElement.textContent).toContain('No claims on file.');
  });

  it('offers a retry when payer data is unavailable', () => {
    http.expectOne('/api/patients/p1/insurance').flush(null, {
      status: 503,
      statusText: 'Service unavailable',
    });
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('[role="alert"]')).toBeTruthy();
    fixture.nativeElement.querySelector('button').click();
    http.expectOne('/api/patients/p1/insurance').flush(response);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[role="alert"]')).toBeFalsy();
    expect(fixture.nativeElement.textContent).toContain('Praxis Gold PPO');
  });

  it('clears the previous results if the authenticated patient changes', async () => {
    http.expectOne('/api/patients/p1/insurance').flush(response);
    fixture.detectChanges();
    patientId.set('p2');
    fixture.detectChanges();
    await fixture.whenStable();
    expect(fixture.nativeElement.textContent).not.toContain('PHP-10001');
    http.expectOne('/api/patients/p2/insurance').flush({
      coverage: null,
      priorAuthorizations: [],
      claims: [],
    });
  });
});
