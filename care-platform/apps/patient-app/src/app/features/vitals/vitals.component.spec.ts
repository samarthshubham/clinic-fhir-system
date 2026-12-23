import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of } from 'rxjs';
import { PatientAppService } from '@shared/services/patient-app.service';
import { PatientSelectService } from '@shared/services/patient-select.service';
import { VitalsComponent } from './vitals.component';

describe(VitalsComponent.name, () => {
  let fixture: ComponentFixture<VitalsComponent>;
  let element: HTMLElement;

  async function render(min = 95) {
    const readings = [
      { date: '2026-12-01', value: 64 },
      { date: '2026-12-08', value: 66 },
    ];
    const service = {
      getTrends: vi.fn(() =>
        of({
          series: {
            spo2: { values: [], referenceRange: { min } },
            hr: { values: readings, unit: '/min' },
          },
        }),
      ),
      getSnapshot: () =>
        of({ latestVitals: { heartRate: { value: 66, date: '2026-12-08' } } }),
    };
    TestBed.configureTestingModule({
      imports: [VitalsComponent],
      providers: [
        provideRouter([]),
        { provide: PatientAppService, useValue: service },
        { provide: PatientSelectService, useValue: { selectedId: () => 'p1' } },
      ],
    });
    fixture = TestBed.createComponent(VitalsComponent);
    await fixture.whenStable();
    element = fixture.nativeElement;
    return service;
  }

  const text = () => element.textContent?.replace(/\s+/g, ' ');

  it('uses the API minimum in the oxygen hint, legend and explanation', async () => {
    await render(93);

    expect(text()).toContain('Aim for 93% or higher');
    expect(text()).toContain('Below 93%');
    expect(text()).toContain('Healthy is 93% or higher.');
    expect(text()).toContain('If yours drops below 93%');
    expect(fixture.componentInstance.spo2Min()).toBe(93);
  });

  it('shows the latest heart rate, its usual range and a chart', async () => {
    const service = await render();

    expect(service.getTrends).toHaveBeenCalledWith(
      'p1',
      'bp,spo2,weight,hr',
      '30d',
    );
    expect(text()).toMatch(/Heart rate Resting, usually 60 to 100 ?66 ?bpm/);
    expect(element.querySelector('[aria-label="bpm chart"]')).toBeTruthy();
  });

  it.each([
    ['1 week', 'Last 7 days'],
    ['1 month', 'Last 30 days'],
    ['3 months', 'Last 90 days'],
  ])('names the %s period in the subtitle', async (button, subtitle) => {
    await render();

    Array.from(element.querySelectorAll<HTMLButtonElement>('.pa-period-btn'))
      .find((b) => b.textContent?.trim() === button)
      ?.click();
    await fixture.whenStable();

    expect(element.querySelector('.pa-header-sub')?.textContent).toContain(
      subtitle,
    );
  });
});
