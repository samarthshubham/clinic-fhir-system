import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of, throwError } from 'rxjs';
import { PatientAppService } from '@shared/services/patient-app.service';
import { PatientSelectService } from '@shared/services/patient-select.service';
import { HomeComponent } from './home.component';

describe(HomeComponent.name, () => {
  const authorization = (status: string, services: string[]) => ({
    id: `${status}-${services.join()}`,
    reference: null,
    services,
    status,
    updatedOn: null,
  });

  async function render({
    spo2 = 98,
    min = 95 as number | undefined,
    authorizations = [] as ReturnType<typeof authorization>[],
    insurance = undefined as unknown,
  } = {}): Promise<HTMLElement> {
    const service = {
      getDashboard: () =>
        of({
          patient: { id: 'p1', firstName: 'Priya', lastName: 'Nair' },
          snapshot: {
            activeConditions: [],
            currentMedications: [],
            alerts: [],
            latestVitals: { spo2Percent: { value: spo2 } },
          },
        }),
      getTrends: vi.fn(() =>
        of({
          series: { spo2: { values: [], referenceRange: { min } } },
        }),
      ),
      getAppointments: () => of([]),
      getInsurance: () =>
        insurance ??
        of({
          coverage: null,
          priorAuthorizations: authorizations,
          claims: [],
        }),
    };
    TestBed.configureTestingModule({
      imports: [HomeComponent],
      providers: [
        provideRouter([]),
        { provide: PatientAppService, useValue: service },
        { provide: PatientSelectService, useValue: { selectedId: () => 'p1' } },
      ],
    });
    const fixture = TestBed.createComponent(HomeComponent);
    await fixture.whenStable();
    return fixture.nativeElement;
  }

  const banner = (element: HTMLElement) =>
    element
      .querySelector('.pa-status-banner')
      ?.textContent?.replace(/\s+/g, ' ');

  const oxygenCard = (element: HTMLElement) =>
    Array.from(element.querySelectorAll('cp-vital-snapshot-card')).find(
      (card) => card.textContent?.includes('Oxygen'),
    )?.textContent;

  it('lists each pending prior authorization with a link to My insurance', async () => {
    const element = await render({
      authorizations: [
        authorization('pending', ['Cardiac stress test']),
        authorization('approved', ['Polysomnography']),
      ],
    });

    expect(banner(element)).toContain('1 thing in progress');
    expect(banner(element)).not.toContain('Polysomnography');
    const link = element.querySelector('.pa-pending-row');
    expect(link?.textContent).toContain('Cardiac stress test');
    expect(link?.textContent).toContain('Waiting for insurer approval');
    expect(link?.getAttribute('href')).toBe('/insurance');
  });

  it('counts several pending requests and names one without a service', async () => {
    const element = await render({
      authorizations: [
        authorization('pending', ['Overnight oximetry study']),
        authorization('pending', []),
      ],
    });

    expect(banner(element)).toContain('2 things in progress');
    expect(banner(element)).toContain('Prior authorization');
  });

  it.each([
    ['nothing is pending', {}],
    [
      'the payer is unavailable',
      { insurance: throwError(() => new Error('503')) },
    ],
  ])('keeps the usual status when %s', async (_, options) => {
    const element = await render(options);

    expect(banner(element)).toContain("All clear. You're trending well.");
    expect(element.querySelector('.pa-pending-row')).toBeNull();
  });

  it.each([
    [94, 95, 'Low'],
    [95, 95, 'In range'],
    [94, 94, 'In range'],
    [94, undefined, 'Low'],
  ])(
    'rates %s%% oxygen against the API minimum %s as %s',
    async (spo2, min, pill) => {
      const element = await render({ spo2, min });

      expect(oxygenCard(element)).toContain(pill);
    },
  );
});
