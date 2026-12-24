import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { BehaviorSubject, of, throwError } from 'rxjs';
import { AuthService, AuthUser, Role } from '@care-platform/auth';
import { AlertPage, AlertResponse } from '@core/alert.models';
import { AlertService } from '@core/alert.service';
import { MessageService } from '@core/message.service';
import { MessageThreadSummary } from '@core/message.models';
import { DashboardService } from '@features/dashboard/dashboard.service';
import { OrderActions } from '@features/orders/order-actions.service';
import { WorklistItem } from '@features/orders/orders.model';
import { OrdersService } from '@features/orders/orders.service';
import { PatientService } from '@features/patients/services/patient.service';
import { ScheduledAppointment } from '@features/schedule/schedule.model';
import { ScheduleService } from '@features/schedule/schedule.service';
import { TodayComponent } from './today.component';

function visit(
  id: string,
  time: string,
  status: ScheduledAppointment['status'],
  name: string,
): ScheduledAppointment {
  return {
    id,
    patientId: `p-${id}`,
    practitionerId: 'user-clinician',
    start: `2026-12-23T${time}:00`,
    end: null,
    description: `Reason ${id}`,
    status,
    patientName: name,
    mrn: null,
    coverageStatus: 'active',
  };
}

const order: WorklistItem = {
  orderId: 'o1',
  patientId: 'p-b',
  patientName: 'Priya Nair',
  display: 'Cardiac stress test',
  codeSystem: null,
  code: null,
  category: null,
  status: 'active',
  priority: null,
  authoredOn: null,
  coverage: null,
  documentation: { status: 'NOT_STARTED', answeredCount: null },
  priorAuth: {
    status: 'PENDED',
    decisionDueAt: '2026-12-28T09:00:00',
    overdue: false,
    authorizationNumber: null,
    documentsRequestedOn: null,
    documentRequestAlertId: null,
  },
  nextStep: 'CONTINUE_DOCUMENTATION',
};

const highBp: AlertResponse = {
  id: 'f1',
  patientId: 'p-a',
  observationId: null,
  type: 'high-systolic-bp',
  reason: 'Systolic 186 mmHg',
  raisedAt: '2026-12-23T09:04:00',
  status: 'active',
};

describe('TodayComponent', () => {
  let visits: ScheduledAppointment[];
  let schedule: { list: ReturnType<typeof vi.fn> };
  let orders: { worklist: ReturnType<typeof vi.fn> };
  let alerts: {
    activeAlerts$: BehaviorSubject<AlertPage | null>;
    acknowledge: ReturnType<typeof vi.fn>;
  };
  let patients: { getPatient: ReturnType<typeof vi.fn> };
  let messages: {
    threads$: BehaviorSubject<MessageThreadSummary[] | null>;
  };
  let dashboard: {
    getSnapshot: ReturnType<typeof vi.fn>;
    getTimeline: ReturnType<typeof vi.fn>;
  };
  let actions: {
    continueDocumentation: ReturnType<typeof vi.fn>;
    submitPriorAuth: ReturnType<typeof vi.fn>;
    attachDocuments: ReturnType<typeof vi.fn>;
  };
  let fixture: ComponentFixture<TodayComponent>;

  async function render(roles: Role[] = ['CLINICIAN']): Promise<HTMLElement> {
    const user: AuthUser = {
      username: 'u',
      name: 'Anika Patel',
      title: null,
      practitionerId: 'user-clinician',
      patientId: null,
      roles,
    };
    await TestBed.configureTestingModule({
      imports: [TodayComponent],
      providers: [
        provideRouter([]),
        {
          provide: AuthService,
          useValue: {
            user: () => user,
            hasRole: (...wanted: Role[]) =>
              wanted.some((role) => roles.includes(role)),
          },
        },
        { provide: ScheduleService, useValue: schedule },
        { provide: OrdersService, useValue: orders },
        { provide: AlertService, useValue: alerts },
        { provide: MessageService, useValue: messages },
        { provide: PatientService, useValue: patients },
        { provide: DashboardService, useValue: dashboard },
        { provide: OrderActions, useValue: actions },
      ],
    }).compileComponents();
    fixture = TestBed.createComponent(TodayComponent);
    await fixture.whenStable();
    return fixture.nativeElement;
  }

  const text = (el: Element | null) =>
    el?.textContent?.replace(/\s+/g, ' ').trim() ?? '';
  const card = (el: HTMLElement, id: string) =>
    el.querySelector<HTMLElement>(`section[aria-labelledby="${id}"]`)!;
  const button = (el: HTMLElement, label: string) =>
    Array.from(el.querySelectorAll('button')).find(
      (candidate) => text(candidate) === label,
    )!;

  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(new Date('2026-12-23T00:30:00'));
    visits = [
      visit('a', '09:00', 'fulfilled', 'Gerald Horton'),
      visit('b', '10:30', 'arrived', 'Priya Nair'),
      visit('c', '11:15', 'booked', 'Marcus Webb'),
      visit('d', '12:00', 'cancelled', 'Robert Osei'),
      visit('e', '13:00', 'noshow', 'Tony Stark'),
    ];
    schedule = {
      list: vi.fn(() => of({ items: visits, total: visits.length })),
    };
    orders = {
      worklist: vi.fn(() =>
        of({
          items: [order],
          counts: { needsAction: 1, awaitingPayer: 1, open: 1, completed: 0 },
        }),
      ),
    };
    alerts = {
      activeAlerts$: new BehaviorSubject<AlertPage | null>({
        items: [highBp],
        total: 1,
      }),
      acknowledge: vi.fn(() => of(highBp)),
    };
    messages = {
      threads$: new BehaviorSubject<MessageThreadSummary[] | null>([]),
    };
    patients = {
      getPatient: vi.fn((id: string) =>
        of({
          id,
          firstName: id === 'p-a' ? 'Gerald' : 'Priya',
          lastName: id === 'p-a' ? 'Horton' : 'Nair',
          dateOfBirth: '1992-07-28',
          gender: 'female',
        }),
      ),
    };
    dashboard = {
      getSnapshot: vi.fn(() =>
        of({
          latestVitals: {
            systolicBp: { value: 112, date: '2026-12-13' },
            diastolicBp: { value: 72, date: '2026-12-13' },
          },
          coverage: { planName: 'Praxis Gold PPO' },
        }),
      ),
      getTimeline: vi.fn(() =>
        of([
          {
            type: 'encounter',
            date: '2026-12-20',
            note: 'Allergy symptoms improving.',
            chiefComplaint: 'Allergy',
          },
        ]),
      ),
    };
    actions = {
      continueDocumentation: vi.fn(() => of(undefined)),
      submitPriorAuth: vi.fn(() => of(undefined)),
      attachDocuments: vi.fn(() => of(undefined)),
    };
  });

  afterEach(() => vi.useRealTimers());

  it('should head the page with the date and what is waiting', async () => {
    const el = await render();

    expect(text(el.querySelector('h1'))).toBe('Wednesday, 23 December');
    expect(text(el.querySelector('.today__summary'))).toBe(
      '4 visits · 2 items need you',
    );
    expect(schedule.list).toHaveBeenCalledWith(
      '2026-12-23',
      '2026-12-23',
      'user-clinician',
    );
  });

  it("should mark today's visits as seen and next", async () => {
    const el = await render();

    const rows = Array.from(el.querySelectorAll('.today__visit')).map((row) =>
      ['.today__time', '.today__name', '.today__sub', '.today__marker'].map(
        (part) => text(row.querySelector(part)),
      ),
    );
    expect(rows).toEqual([
      ['09:00', 'Gerald Horton', 'Reason a', 'Seen'],
      ['10:30', 'Priya Nair', 'Reason b', 'Next'],
      ['11:15', 'Marcus Webb', 'Reason c', ''],
      ['12:00', 'Robert Osei', 'Reason d', 'Cancelled'],
      ['13:00', 'Tony Stark', 'Reason e', 'No show'],
    ]);
    expect(el.querySelector('a[href="/schedule"]')?.textContent).toContain(
      'Full day',
    );
  });

  it.each([
    {
      name: 'an arrived visit, even after a booked one still to come',
      day: [
        visit('a', '09:00', 'booked', 'Gerald Horton'),
        visit('b', '15:00', 'booked', 'Marcus Webb'),
        visit('c', '16:00', 'arrived', 'Priya Nair'),
      ],
      expected: '16:00',
    },
    {
      name: 'the first booked visit that starts now or later',
      day: [
        visit('a', '09:00', 'booked', 'Gerald Horton'),
        visit('b', '14:00', 'booked', 'Priya Nair'),
        visit('c', '15:00', 'booked', 'Marcus Webb'),
      ],
      expected: '14:00',
    },
    {
      name: 'the last overdue booked visit when none is still to come',
      day: [
        visit('a', '09:00', 'booked', 'Gerald Horton'),
        visit('b', '13:00', 'booked', 'Priya Nair'),
        visit('c', '15:00', 'cancelled', 'Marcus Webb'),
      ],
      expected: '13:00',
    },
    {
      name: 'nothing when no visit is booked or arrived',
      day: [
        visit('a', '09:00', 'fulfilled', 'Gerald Horton'),
        visit('b', '13:00', 'noshow', 'Priya Nair'),
        visit('c', '15:00', 'cancelled', 'Marcus Webb'),
      ],
      expected: null,
    },
  ])('should put next on $name', async ({ day, expected }) => {
    vi.setSystemTime(new Date('2026-12-23T14:00:00'));
    visits = day;

    const el = await render();

    const marked = Array.from(el.querySelectorAll('.today__visit--next')).map(
      (row) => text(row.querySelector('.today__time')),
    );
    expect(marked).toEqual(expected ? [expected] : []);
    expect(text(card(el, 'today-next').querySelector('h2'))).toBe(
      expected ? `Next patient · ${expected}` : 'Next patient',
    );
  });

  it('should list alerts and orders with their actions', async () => {
    const el = await render();
    const attention = card(el, 'today-attention');

    const items = Array.from(attention.querySelectorAll('.today__item')).map(
      (item) =>
        ['.today__chip', '.today__name', '.today__sub'].map((part) =>
          text(item.querySelector(part)),
        ),
    );
    expect(items).toEqual([
      ['High BP', 'Systolic 186 mmHg', 'Gerald Horton · 23 Dec, 9:04 AM'],
      [
        'Documentation',
        'Order documentation not finished',
        'Priya Nair · Cardiac stress test',
      ],
    ]);

    button(attention, 'Acknowledge').click();
    button(attention, 'Continue').click();
    await fixture.whenStable();

    expect(alerts.acknowledge).toHaveBeenCalledWith('f1');
    expect(actions.continueDocumentation).toHaveBeenCalledWith(order);
    expect(orders.worklist).toHaveBeenCalledTimes(2);
  });

  it('should open the attach and submit dialogs', async () => {
    alerts.activeAlerts$.next({
      items: [{ ...highBp, id: 'f2', type: 'prior-auth-document-request' }],
      total: 1,
    });
    const submit = { ...order, nextStep: 'SUBMIT_PRIOR_AUTH' as const };
    orders.worklist.mockReturnValue(of({ items: [submit] }));
    const el = await render();

    button(el, 'Attach documents').click();
    button(el, 'Submit').click();

    expect(actions.attachDocuments).toHaveBeenCalledWith('f2');
    expect(actions.submitPriorAuth).toHaveBeenCalledWith(submit);
  });

  it('should link an overdue decision to the patient', async () => {
    alerts.activeAlerts$.next({
      items: [{ ...highBp, type: 'prior-auth-decision-overdue' }],
      total: 1,
    });

    const el = await render();

    const link = card(el, 'today-attention').querySelector('a');
    expect(text(link)).toBe('View order');
    expect(link?.getAttribute('href')).toBe('/patients/p-a');
  });

  it('should describe the next patient', async () => {
    const el = await render();
    const next = card(el, 'today-next');

    expect(text(next.querySelector('h2'))).toBe('Next patient · 10:30');
    expect(text(next.querySelector('.today__avatar'))).toBe('PN');
    expect(text(next.querySelector('.today__name'))).toBe('Priya Nair');
    expect(text(next.querySelector('.today__sub'))).toBe(
      '34 · F · Praxis Gold PPO',
    );
    expect(text(next)).toContain('112/72 mmHg · 13 Dec');
    expect(text(next)).toContain('Allergy symptoms improving.');
    expect(text(next)).toContain(
      'Cardiac stress test: Pended Due 28 Dec, 9:00 AM',
    );
    expect(next.querySelector('a')?.getAttribute('href')).toBe('/patients/p-b');
    expect(dashboard.getTimeline).toHaveBeenCalledWith(
      'p-b',
      1,
      undefined,
      'encounter',
    );
  });

  it('should keep what loaded when part of it fails', async () => {
    alerts.activeAlerts$.next(null);
    orders.worklist.mockReturnValue(throwError(() => new Error('down')));
    dashboard.getSnapshot.mockReturnValue(throwError(() => new Error('down')));
    dashboard.getTimeline.mockReturnValue(of([]));

    const el = await render();

    expect(text(el)).toContain('Could not load alerts.');
    expect(text(el)).toContain('Could not load orders.');
    expect(text(el.querySelector('.today__summary'))).toBe('4 visits');
    const next = card(el, 'today-next');
    expect(text(next)).toContain('None recorded');
    expect(text(next)).toContain('No earlier visit note');
    expect(text(next)).toContain('Some details could not be loaded.');
  });

  it('should say when the day is clear', async () => {
    visits = [];
    alerts.activeAlerts$.next({ items: [], total: 0 });
    orders.worklist.mockReturnValue(of({ items: [] }));

    const el = await render(['ADMIN']);

    expect(text(el)).toContain('No visits today.');
    expect(text(el)).toContain('Nothing needs you right now.');
    expect(text(el)).toContain('No upcoming visit today.');
    expect(schedule.list).toHaveBeenCalledWith(
      '2026-12-23',
      '2026-12-23',
      null,
    );
  });

  it('should retry a schedule that failed to load', async () => {
    schedule.list.mockReturnValueOnce(throwError(() => new Error('down')));
    const el = await render();
    expect(text(el)).toContain("Could not load today's visits.");

    button(el, 'Try again').click();
    await fixture.whenStable();

    expect(el.querySelectorAll('.today__visit')).toHaveLength(5);
  });

  it('should show the latest unread conversations and their count', async () => {
    const thread = (id: string, unreadCount: number, name: string) =>
      ({
        id,
        patientName: name,
        topic: `Topic ${id}`,
        lastMessageAt: '2026-12-23T00:10:00',
        lastMessagePreview: `Preview ${id}`,
        unreadCount,
      }) as MessageThreadSummary;
    messages.threads$.next([
      thread('t1', 2, 'Priya Nair'),
      thread('t2', 0, 'Tony Stark'),
      thread('t3', 1, 'Gerald Horton'),
    ]);

    const el = await render();
    const messageCard = card(el, 'today-messages');

    expect(text(el.querySelector('.today__summary'))).toBe(
      '4 visits · 2 items need you · 3 unread messages',
    );
    expect(
      Array.from(messageCard.querySelectorAll('.today__message')).map(text),
    ).toEqual([
      'Priya Nair12:10 AMTopic t1Preview t1',
      'Gerald Horton12:10 AMTopic t3Preview t3',
    ]);
    expect(
      messageCard.querySelector('.today__link')?.getAttribute('href'),
    ).toBe('/inbox?tab=messages');
    expect(
      messageCard.querySelector('.today__message-link')?.getAttribute('href'),
    ).toBe('/inbox?tab=messages&thread=t1');
  });

  it('should say when there are no unread messages or they fail to load', async () => {
    const el = await render();
    expect(text(card(el, 'today-messages'))).toContain('No unread messages.');

    messages.threads$.next(null);
    await fixture.whenStable();

    expect(text(card(el, 'today-messages'))).toContain(
      'Could not load messages.',
    );
  });

  it('should give the front desk the schedule and nothing clinical', async () => {
    const el = await render(['FRONT_DESK']);

    expect(el.querySelectorAll('section.today__card')).toHaveLength(1);
    expect(el.querySelector('a[href^="/patients"]')).toBeNull();
    expect(text(el.querySelector('.today__summary'))).toBe('4 visits');
    expect(orders.worklist).not.toHaveBeenCalled();
    expect(patients.getPatient).not.toHaveBeenCalled();
    expect(dashboard.getSnapshot).not.toHaveBeenCalled();
    expect(dashboard.getTimeline).not.toHaveBeenCalled();
    expect(el.textContent).not.toContain('Messages');
  });
});
