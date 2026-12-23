import { HttpErrorResponse } from '@angular/common/http';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { provideRouter, Router } from '@angular/router';
import { Subject, of, throwError } from 'rxjs';
import { AuthService, AuthUser, Role } from '@care-platform/auth';
import { ToastService } from '@core/toast.service';
import { ScheduleComponent } from './schedule.component';
import { ScheduledAppointment, SchedulePage } from './schedule.model';
import { ScheduleService } from './schedule.service';

function visit(
  overrides: Partial<ScheduledAppointment> = {},
): ScheduledAppointment {
  return {
    id: 'a1',
    patientId: 'p1',
    practitionerId: 'user-clinician',
    start: '2026-12-23T09:00:00',
    end: '2026-12-23T09:45:00',
    description: 'Annual review',
    status: 'booked',
    patientName: 'Priya Nair',
    mrn: 'PX-10000001',
    coverageStatus: 'active',
    ...overrides,
  };
}

describe('ScheduleComponent', () => {
  let visits: ScheduledAppointment[];
  let service: {
    list: ReturnType<typeof vi.fn>;
    changeStatus: ReturnType<typeof vi.fn>;
    book: ReturnType<typeof vi.fn>;
  };
  let dialogClosed: Subject<string | undefined>;
  let dialog: { open: ReturnType<typeof vi.fn> };
  let fixture: ComponentFixture<ScheduleComponent>;

  async function render(
    roles: Role[] = ['CLINICIAN'],
    practitionerId: string | null = 'user-clinician',
  ): Promise<HTMLElement> {
    const user: AuthUser = {
      username: 'u',
      name: 'Anika Patel',
      title: null,
      practitionerId,
      patientId: null,
      roles,
    };
    await TestBed.configureTestingModule({
      imports: [ScheduleComponent],
      providers: [
        provideRouter([]),
        { provide: ScheduleService, useValue: service },
        { provide: MatDialog, useValue: dialog },
        {
          provide: AuthService,
          useValue: {
            user: () => user,
            hasRole: (...wanted: Role[]) =>
              wanted.some((role) => roles.includes(role)),
          },
        },
      ],
    }).compileComponents();
    fixture = TestBed.createComponent(ScheduleComponent);
    await fixture.whenStable();
    return fixture.nativeElement;
  }

  const text = (el: Element | null) =>
    el?.textContent?.replace(/\s+/g, ' ').trim() ?? '';
  const rows = (el: HTMLElement) =>
    Array.from(el.querySelectorAll('tr[mat-row]')).map((row) =>
      Array.from(row.querySelectorAll('td span, td a, td button'))
        .filter((node) => node.childElementCount === 0)
        .concat(row.querySelector('.mat-column-reason') ?? [])
        .map(text)
        .join(' | '),
    );
  const button = (el: HTMLElement, label: string) =>
    Array.from(el.querySelectorAll<HTMLElement>('button, a[mat-button]')).find(
      (candidate) => text(candidate).includes(label),
    )!;

  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(new Date('2026-12-23T00:30:00'));
    visits = [visit()];
    service = {
      list: vi.fn(() => of({ items: visits, total: visits.length })),
      changeStatus: vi.fn(() => of({})),
      book: vi.fn(),
    };
    dialogClosed = new Subject();
    dialog = { open: vi.fn(() => ({ afterClosed: () => dialogClosed })) };
  });

  afterEach(() => vi.useRealTimers());

  it("should show the clinician's visits for today", async () => {
    const el = await render();

    expect(service.list).toHaveBeenCalledWith(
      '2026-12-21',
      '2026-12-27',
      'user-clinician',
    );
    expect(text(el.querySelector('.schedule__summary'))).toBe(
      'Anika Patel · 1 visit',
    );
    const cells = Array.from(el.querySelectorAll('tr[mat-row] td')).map(text);
    expect(cells).toEqual([
      expect.stringMatching(/^09:00\s*45 min$/),
      expect.stringMatching(/^Priya Nair\s*PX-10000001$/),
      'Annual review',
      'Active',
      'booked',
      'Check in',
    ]);
    expect(el.querySelector('a[href="/patients/p1"]')).not.toBeNull();
    const days = Array.from(
      el.querySelectorAll('.schedule__days mat-button-toggle'),
    ).map(text);
    expect(days).toEqual([
      'Mon 21 · 0',
      'Tue 22 · 0',
      'Wed 23 · 1',
      'Thu 24 · 0',
      'Fri 25 · 0',
    ]);
  });

  it('should list all clinicians and another day', async () => {
    visits = [
      visit(),
      visit({
        id: 'a2',
        start: '2026-12-26T10:00:00',
        end: null,
        status: 'cancelled',
        coverageStatus: null,
        patientName: null,
        mrn: null,
        description: null,
      }),
      visit({
        id: 'a3',
        start: '2026-12-27T10:00:00',
        end: null,
        status: 'noshow',
      }),
    ];
    const el = await render();

    button(el, 'All clinicians').click();
    await fixture.whenStable();

    expect(service.list).toHaveBeenLastCalledWith(
      '2026-12-21',
      '2026-12-27',
      null,
    );
    expect(text(el.querySelector('.schedule__days'))).toContain('Sun 27 · 1');
    expect(text(el.querySelector('.schedule__days'))).not.toContain('Sat');

    button(el, 'Sun').click();
    await fixture.whenStable();

    expect(rows(el)[0]).toContain('No show');
    expect(button(el, 'Open chart')).toBeDefined();
  });

  it('should move between weeks', async () => {
    const el = await render();

    el.querySelector<HTMLElement>('[aria-label="Next week"]')!.click();
    await fixture.whenStable();
    expect(service.list).toHaveBeenLastCalledWith(
      '2026-12-28',
      '2027-01-03',
      'user-clinician',
    );
    expect(text(el)).toContain('No visits on 30 Dec.');

    el.querySelector<HTMLElement>('[aria-label="Previous week"]')!.click();
    await fixture.whenStable();
    expect(rows(el)).toHaveLength(1);
  });

  it('should check a booked visit in and reload', async () => {
    const el = await render();
    visits = [visit({ status: 'arrived' })];

    button(el, 'Check in').click();
    await fixture.whenStable();

    expect(service.changeStatus).toHaveBeenCalledWith('a1', 'arrived');
    expect(rows(el)[0]).toContain('arrived');
    expect(button(el, 'Start visit')).toBeDefined();
    expect(el.querySelector('.schedule__row--arrived')).not.toBeNull();
  });

  it('should mark an arrived visit fulfilled and open the chart', async () => {
    visits = [visit({ status: 'arrived' })];
    const el = await render();
    const navigate = vi
      .spyOn(TestBed.inject(Router), 'navigate')
      .mockResolvedValue(true);

    button(el, 'Start visit').click();
    await fixture.whenStable();

    expect(service.changeStatus).toHaveBeenCalledWith('a1', 'fulfilled');
    expect(navigate).toHaveBeenCalledWith(['/patients', 'p1']);
  });

  it("should show the server's message when a change is refused", async () => {
    const el = await render();
    const show = vi.spyOn(TestBed.inject(ToastService), 'show');
    service.changeStatus.mockReturnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 422,
            error: { message: 'Already arrived' },
          }),
      ),
    );

    button(el, 'Check in').click();
    service.changeStatus.mockReturnValue(
      throwError(() => new HttpErrorResponse({ status: 0 })),
    );
    button(el, 'Check in').click();
    await fixture.whenStable();

    expect(show.mock.calls.map((call) => call[0])).toEqual([
      'Already arrived',
      'Could not update the appointment',
    ]);
    expect(service.list).toHaveBeenCalledTimes(3);
  });

  it('should give the front desk check-in but no chart access', async () => {
    visits = [
      visit(),
      visit({ id: 'a2', status: 'arrived' }),
      visit({ id: 'a3', status: 'fulfilled' }),
    ];
    const el = await render(['FRONT_DESK'], 'user-frontdesk');

    expect(service.list).toHaveBeenCalledWith('2026-12-21', '2026-12-27', null);
    expect(el.querySelector('a[href^="/patients"]')).toBeNull();
    expect(text(el)).not.toContain('Start visit');
    expect(text(el)).not.toContain('Open chart');
    expect(button(el, 'Check in')).toBeDefined();

    button(el, 'New appointment').click();
    expect(dialog.open.mock.calls[0][1].data).toEqual({
      day: '2026-12-23',
      practitionerId: null,
    });
  });

  it('should show the day of a newly booked appointment', async () => {
    const el = await render();

    button(el, 'New appointment').click();
    expect(dialog.open.mock.calls[0][1].data.practitionerId).toBe(
      'user-clinician',
    );
    dialogClosed.next(undefined);
    dialogClosed.next('2027-01-04');
    await fixture.whenStable();

    expect(service.list).toHaveBeenLastCalledWith(
      '2027-01-04',
      '2027-01-10',
      'user-clinician',
    );
  });

  it('should hide the scope pills without a practitioner', async () => {
    const el = await render(['ADMIN'], null);

    expect(el.querySelector('.schedule__scope')).toBeNull();
    expect(text(el.querySelector('.schedule__summary'))).toContain(
      'All clinicians',
    );
  });

  it('should offer a retry when the schedule cannot be loaded', async () => {
    const pending = new Subject<SchedulePage>();
    service.list.mockReturnValueOnce(pending);
    const el = await render();
    expect(text(el)).toContain('Loading schedule…');

    pending.error(new HttpErrorResponse({ status: 503 }));
    await fixture.whenStable();
    expect(text(el)).toContain('Could not load the schedule.');

    button(el, 'Try again').click();
    await fixture.whenStable();
    expect(rows(el)).toHaveLength(1);
  });
});
