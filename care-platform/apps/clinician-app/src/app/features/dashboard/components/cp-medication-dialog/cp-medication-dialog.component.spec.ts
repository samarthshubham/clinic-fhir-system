import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { MAT_DIALOG_DATA, MatDialogRef } from '@angular/material/dialog';
import { CpMedicationDialogComponent } from './cp-medication-dialog.component';

describe('CpMedicationDialogComponent', () => {
  let fixture: ComponentFixture<CpMedicationDialogComponent>;
  let http: HttpTestingController;
  const close = vi.fn();

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [CpMedicationDialogComponent],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        {
          provide: MAT_DIALOG_DATA,
          useValue: { patientId: 'patient-example' },
        },
        { provide: MatDialogRef, useValue: { close } },
      ],
    }).compileComponents();
    close.mockClear();
    fixture = TestBed.createComponent(CpMedicationDialogComponent);
    fixture.detectChanges();
    http = TestBed.inject(HttpTestingController);
    vi.useFakeTimers();
  });

  afterEach(() => {
    http.verify();
    vi.useRealTimers();
  });

  function type(field: string, value: string) {
    const input: HTMLInputElement = fixture.nativeElement.querySelector(
      `[formControlName="${field}"]`,
    );
    input.value = value;
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
  }

  function lookup(name: string) {
    return http.expectOne(
      (request) =>
        request.method === 'GET' &&
        request.url === '/api/formulary' &&
        request.params.get('patientId') === 'patient-example' &&
        request.params.get('drugName') === name,
    );
  }

  function content(): string {
    fixture.detectChanges();
    return (fixture.nativeElement as HTMLElement).textContent ?? '';
  }

  it('shows the exact matching drug and all three benefit hints for the plan', async () => {
    type('medicationName', 'dapagliflozin');
    expect(content()).toContain('Checking the formulary');
    await vi.advanceTimersByTimeAsync(250);
    lookup('dapagliflozin').flush({
      planName: 'Praxis Gold PPO',
      drugs: [
        {
          name: 'dapagliflozin 10 MG Oral Tablet',
          tiers: ['non-preferred'],
          priorAuthorization: true,
          quantityLimit: true,
          quantityLimitDetails: ['30 tablets per 30 days'],
        },
      ],
    });

    expect(content()).toContain('Praxis Gold PPO formulary');
    expect(content()).toContain('dapagliflozin 10 MG Oral Tablet');
    expect(content()).toContain('non-preferred');
    expect(content()).toContain('Required');
    expect(content()).toContain('30 tablets per 30 days');
    type('medicationName', '');
    expect(content()).not.toContain('30 tablets per 30 days');
  });

  it('cancels stale searches as the name changes', async () => {
    type('medicationName', 'amlodipine');
    await vi.advanceTimersByTimeAsync(250);
    const stale = lookup('amlodipine');
    type('medicationName', 'metformin');
    expect(stale.cancelled).toBe(true);
    await vi.advanceTimersByTimeAsync(250);
    lookup('metformin').flush({ planName: 'Praxis Gold PPO', drugs: [] });
    expect(content()).toContain('No matching drugs');
  });

  it('records the medication when the lookup is unavailable', async () => {
    type('medicationName', 'lisinopril');
    type('dosageText', 'One tablet daily');
    type('startDate', '2026-10-24');
    await vi.advanceTimersByTimeAsync(250);
    lookup('lisinopril').flush({}, { status: 503, statusText: 'Unavailable' });
    expect(content()).toContain('Formulary lookup is temporarily unavailable');

    fixture.componentInstance.submit();
    const save = http.expectOne('/api/medications');
    expect(save.request.method).toBe('POST');
    expect(save.request.body).toEqual({
      patientId: 'patient-example',
      medicationName: 'lisinopril',
      status: 'active',
      dosageText: 'One tablet daily',
      startDate: '2026-10-24',
    });
    save.flush({});
    expect(close).toHaveBeenCalledWith(true);
  });

  it('handles unavailable coverage and keeps the form open on a failed save', async () => {
    fixture.componentInstance.submit();
    http.expectNone('/api/medications');
    type('medicationName', 'enalapril');
    await vi.advanceTimersByTimeAsync(250);
    lookup('enalapril').flush({ planName: null, drugs: [] });
    expect(content()).toContain('No formulary is available');
    fixture.componentInstance.submit();
    http.expectOne('/api/medications').flush(
      {},
      {
        status: 503,
        statusText: 'Unavailable',
      },
    );
    expect(content()).toContain('The medication could not be saved');
    expect(close).not.toHaveBeenCalled();
  });
});
