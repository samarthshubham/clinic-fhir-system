import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { MatSnackBar } from '@angular/material/snack-bar';
import { of } from 'rxjs';
import { PatientAppService } from '@shared/services/patient-app.service';
import { PatientSelectService } from '@shared/services/patient-select.service';
import { RecordVitalsComponent } from './record-vitals.component';

describe('RecordVitalsComponent', () => {
  let postVitals: ReturnType<typeof vi.fn>;
  let getTrends: ReturnType<typeof vi.fn<(...args: unknown[]) => unknown>>;

  beforeEach(async () => {
    postVitals = vi.fn(() => of([]));
    getTrends = vi.fn(() =>
      of({ series: { spo2: { values: [], referenceRange: { min: 95 } } } }),
    );
    await TestBed.configureTestingModule({
      imports: [RecordVitalsComponent],
      providers: [
        provideRouter([]),
        {
          provide: PatientAppService,
          useValue: {
            postVitals,
            getTrends: (...args: unknown[]) => getTrends(...args),
          },
        },
        { provide: PatientSelectService, useValue: { selectedId: () => 'p1' } },
        { provide: MatSnackBar, useValue: { open: vi.fn() } },
      ],
    }).compileComponents();
    vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllEnvs();
  });

  async function render(): Promise<ComponentFixture<RecordVitalsComponent>> {
    const fixture = TestBed.createComponent(RecordVitalsComponent);
    await fixture.whenStable();
    return fixture;
  }

  function primaryButton(fixture: ComponentFixture<RecordVitalsComponent>) {
    return fixture.nativeElement.querySelector(
      '.pa-btn-primary',
    ) as HTMLButtonElement;
  }

  async function typeInto(
    fixture: ComponentFixture<RecordVitalsComponent>,
    id: string,
    value: string,
  ) {
    const input: HTMLInputElement = fixture.nativeElement.querySelector(
      `#${id}`,
    );
    input.value = value;
    input.dispatchEvent(new Event('input'));
    await fixture.whenStable();
  }

  async function clickThroughAllSteps(
    fixture: ComponentFixture<RecordVitalsComponent>,
  ) {
    for (let i = 0; i < 4; i++) {
      primaryButton(fixture).click();
      await fixture.whenStable();
    }
  }

  it('saves every reading in one request under the local date', async () => {
    vi.stubEnv('TZ', 'Asia/Kolkata');
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(new Date('2026-11-16T00:30:00+05:30'));
    const fixture = await render();

    await clickThroughAllSteps(fixture);

    expect(postVitals).toHaveBeenCalledTimes(1);
    expect(postVitals).toHaveBeenCalledWith({
      patientId: 'p1',
      effectiveDate: '2026-11-16',
      systolicBp: 120,
      diastolicBp: 80,
      weightKg: 70,
      spo2Percent: 97,
    });
  });

  it('does not leave the blood pressure step while a value is missing', async () => {
    const fixture = await render();
    await typeInto(fixture, 'systolic', '');

    primaryButton(fixture).click();
    await fixture.whenStable();

    expect(fixture.componentInstance.step()).toBe(0);
    expect(primaryButton(fixture).disabled).toBe(true);
  });

  it('warns when the blood pressure typed is high', async () => {
    const fixture = await render();
    expect(fixture.nativeElement.querySelector('.pa-step-warn')).toBeNull();

    await typeInto(fixture, 'systolic', '150');

    expect(
      fixture.nativeElement.querySelector('.pa-step-warn')?.textContent,
    ).toContain("That's a bit high");
  });

  it.each([
    ['below', 94, 95, true],
    ['at', 95, 95, false],
    ['below a configured', 92, 93, true],
  ])(
    'warns about oxygen %s the API minimum',
    async (_, reading, min, warned) => {
      getTrends.mockReturnValue(
        of({ series: { spo2: { values: [], referenceRange: { min } } } }),
      );
      const fixture = await render();
      fixture.componentInstance.step.set(2);
      fixture.componentInstance.spo2.set(reading);
      await fixture.whenStable();

      const step = fixture.nativeElement.textContent;
      expect(step).toContain(`Healthy is ${min}% or higher.`);
      expect(step.includes('short of breath')).toBe(warned);
    },
  );
});
