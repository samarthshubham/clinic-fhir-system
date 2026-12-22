import { TestBed } from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { Subject, of, throwError } from 'rxjs';
import { AuthService } from '@care-platform/auth';
import { ToastService } from '@core/toast.service';
import { CpOrderDialogComponent } from '@features/dashboard/components/cp-order-dialog/cp-order-dialog.component';
import { CpPriorAuthRequestDialogComponent } from '@features/dashboard/components/cp-prior-auth-request-dialog/cp-prior-auth-request-dialog.component';
import { CpPriorAuthDialogComponent } from '@features/dashboard/components/cp-prior-auth-dialog/cp-prior-auth-dialog.component';
import {
  PriorAuthResponse,
  PriorAuthService,
} from '@features/dashboard/prior-auth.service';
import { CpCarePanelComponent } from './cp-care-panel.component';
import { DashboardService } from '@features/dashboard/dashboard.service';
import {
  ActiveCarePlan,
  PendingOrder,
  ServiceRequestResponse,
  TrendsResponse,
} from '@features/dashboard/dashboard.model';

function order(
  id: string,
  priority: string,
  category: string | null,
): PendingOrder {
  return {
    id,
    code: `Order ${id}`,
    category,
    orderedOn: '2024-06-01',
    priority,
    status: 'active',
    orderedBy: null,
  };
}

const plan: ActiveCarePlan = {
  id: 'cp1',
  title: 'Hypertension plan',
  status: 'active',
  goals: [
    {
      id: 'g1',
      description: 'Lower BP',
      status: 'active',
      targetValue: 130,
      targetDate: null,
      progress: {
        currentValue: 140,
        targetValue: 130,
        onTrack: true,
        percentToGoal: 50,
        message: null,
        baselineValue: 150,
      },
    },
  ],
};

const trends: TrendsResponse = {
  period: '30d',
  from: '2024-06-01',
  to: '2024-06-08',
  series: {
    bp: {
      systolic: [
        { date: '2024-06-01', value: 140 },
        { date: '2024-06-08', value: 130 },
      ],
      diastolic: [
        { date: '2024-06-01', value: 90 },
        { date: '2024-06-08', value: 85 },
      ],
      referenceRange: {},
    },
    weight: {
      values: [
        { date: '2024-06-01', value: 80 },
        { date: '2024-06-08', value: 79 },
      ],
      unit: 'kg',
      referenceRange: {},
    },
    spo2: {
      values: [
        { date: '2024-06-01', value: 96 },
        { date: '2024-06-08', value: 97 },
      ],
      unit: '%',
      referenceRange: {},
    },
  },
};

describe('CpCarePanelComponent', () => {
  let requests: {
    id: string;
    types: string;
    period: string;
    response: Subject<TrendsResponse>;
  }[];
  let canOrder: boolean;
  let listPriorAuths: ReturnType<typeof vi.fn>;
  let dialogResult: ServiceRequestResponse | undefined;
  let dialog: { open: ReturnType<typeof vi.fn> };
  let toast: { show: ReturnType<typeof vi.fn> };

  beforeEach(async () => {
    requests = [];
    canOrder = true;
    listPriorAuths = vi.fn(() => of([]));
    dialogResult = undefined;
    dialog = {
      open: vi.fn(() => ({ afterClosed: () => of(dialogResult) })),
    };
    toast = { show: vi.fn() };
    const svc = {
      getTrends: vi.fn((id: string, types: string, period: string) => {
        const response = new Subject<TrendsResponse>();
        requests.push({ id, types, period, response });
        return response;
      }),
    };
    await TestBed.configureTestingModule({
      imports: [CpCarePanelComponent],
      providers: [
        { provide: DashboardService, useValue: svc },
        { provide: PriorAuthService, useValue: { list: listPriorAuths } },
        {
          provide: AuthService,
          useValue: {
            hasRole: () => canOrder,
            user: () => ({ practitionerId: 'dr1' }),
          },
        },
        { provide: MatDialog, useValue: dialog },
        { provide: ToastService, useValue: toast },
      ],
    }).compileComponents();
  });

  async function render(
    patientId = 'p1',
    carePlan: ActiveCarePlan | null = plan,
    pending: PendingOrder[] = [],
  ) {
    const fixture = TestBed.createComponent(CpCarePanelComponent);
    fixture.componentRef.setInput('patientId', patientId);
    fixture.componentRef.setInput('carePlan', carePlan);
    fixture.componentRef.setInput('pending', pending);
    await fixture.whenStable();
    return fixture;
  }

  it('should render the care plan and its goals', async () => {
    const el: HTMLElement = (await render()).nativeElement;

    expect(el.querySelector('.care-plan-title')?.textContent).toBe(
      'Hypertension plan',
    );
    expect(
      el.querySelector('.care-plan-status.care-plan-status--active'),
    ).not.toBeNull();
    expect(el.querySelector('.care-plan-sub')?.textContent?.trim()).toBe(
      '1 goal',
    );
    expect(el.querySelectorAll('cp-goal-row').length).toBe(1);
  });

  it('should show empty states without a plan, goals or orders', async () => {
    const noPlan: HTMLElement = (await render('p1', null)).nativeElement;
    const empties = Array.from(noPlan.querySelectorAll('.care-empty')).map(
      (e) => e.textContent?.trim(),
    );
    expect(empties).toEqual(['No active care plan', 'No pending orders']);

    const noGoals: HTMLElement = (await render('p1', { ...plan, goals: [] }))
      .nativeElement;
    expect(noGoals.querySelector('.care-plan-sub')?.textContent?.trim()).toBe(
      '0 goals',
    );
    expect(noGoals.querySelector('.care-empty')?.textContent?.trim()).toBe(
      'No goals defined',
    );
  });

  it('should toggle the expanded goal', async () => {
    const fixture = await render();
    const c = fixture.componentInstance;

    fixture.nativeElement.querySelector('.goal-row').click();
    expect(c.expandedGoalId()).toBe('g1');

    c.toggleGoal('g1');
    expect(c.expandedGoalId()).toBeNull();
  });

  it('should sort pending orders by priority', async () => {
    const fixture = await render('p1', plan, [
      order('a', 'routine', 'laboratory'),
      order('b', 'unknown', null),
      order('c', 'stat', 'Imaging'),
      order('d', 'urgent', 'referral'),
      order('e', 'asap', 'procedure'),
    ]);
    const el: HTMLElement = fixture.nativeElement;

    expect(fixture.componentInstance.sortedPending().map((o) => o.id)).toEqual([
      'c',
      'e',
      'd',
      'a',
      'b',
    ]);
    expect(el.querySelectorAll('.order-row').length).toBe(5);
    expect(el.querySelectorAll('.order-icon--imaging').length).toBe(1);
    expect(
      el
        .querySelector('.order-priority')
        ?.classList.contains('order-priority--stat'),
    ).toBe(true);
  });

  it('should map order categories to icons', async () => {
    const c = (await render()).componentInstance;

    expect(c.getCategoryIcon('Laboratory')).toBe('biotech');
    expect(c.getCategoryIcon('imaging')).toBe('radiology');
    expect(c.getCategoryIcon('medication')).toBe('pill');
    expect(c.getCategoryIcon('other')).toBe('checklist');
    expect(c.getCategoryIcon(null)).toBe('checklist');
  });

  it('should load trends for the patient and split the series', async () => {
    const fixture = await render();
    const c = fixture.componentInstance;

    expect(requests.map((r) => [r.id, r.types, r.period])).toEqual([
      ['p1', 'bp,spo2,weight', '30d'],
    ]);
    expect(c.isTrendsLoading()).toBe(true);
    expect(
      fixture.nativeElement.querySelector('.trends-loading'),
    ).not.toBeNull();

    requests[0].response.next(trends);
    await fixture.whenStable();

    expect(c.isTrendsLoading()).toBe(false);
    expect(c.bpSeries()).toBe(trends.series['bp']);
    expect(c.weightSeries()).toBe(trends.series['weight']);
    expect(c.spo2Series()).toBe(trends.series['spo2']);
    expect(
      fixture.nativeElement.querySelectorAll('cp-trend-chart svg').length,
    ).toBe(3);
  });

  it('should treat missing or mismatched series as empty', async () => {
    const fixture = await render();
    const c = fixture.componentInstance;

    requests[0].response.next({
      ...trends,
      series: { bp: trends.series['weight'], weight: trends.series['bp'] },
    });

    expect(c.bpSeries()).toBeNull();
    expect(c.weightSeries()).toBeNull();
    expect(c.spo2Series()).toBeNull();
  });

  it('should isolate trend errors to empty charts', async () => {
    const fixture = await render();
    const c = fixture.componentInstance;

    requests[0].response.error(new Error('boom'));
    await fixture.whenStable();

    expect(c.isTrendsLoading()).toBe(false);
    expect(c.bpSeries()).toBeNull();
    expect(c.weightSeries()).toBeNull();
    expect(c.spo2Series()).toBeNull();
    expect(
      fixture.nativeElement.querySelectorAll('.trend-no-data').length,
    ).toBe(3);
  });

  it('should refetch trends when the period changes', async () => {
    const fixture = await render();
    requests[0].response.next(trends);
    await fixture.whenStable();

    const pills: HTMLButtonElement[] = Array.from(
      fixture.nativeElement.querySelectorAll('.period-pill'),
    );
    pills.find((p) => p.textContent?.trim() === '7d')?.click();
    await fixture.whenStable();

    expect(fixture.componentInstance.period()).toBe('7d');
    expect(requests.map((r) => r.period)).toEqual(['30d', '7d']);
    expect(fixture.componentInstance.isTrendsLoading()).toBe(true);
    expect(
      fixture.nativeElement
        .querySelector('.period-pill.active')
        .textContent.trim(),
    ).toBe('7d');
  });

  it('should not fetch trends without a patient id', async () => {
    await render('');

    expect(requests).toEqual([]);
  });

  function newOrderButton(el: HTMLElement): HTMLButtonElement | undefined {
    return Array.from(el.querySelectorAll('button')).find(
      (b) => b.textContent?.trim() === 'New order',
    );
  }

  it('should show each pending order with its coverage badge and card', async () => {
    const el: HTMLElement = (
      await render('p1', plan, [
        {
          ...order('mri', 'routine', 'imaging'),
          coverage: {
            coverageId: 'cov1',
            covered: 'covered',
            paNeeded: 'auth-needed',
            docNeeded: 'clinical',
            reason: null,
            questionnaire: null,
            date: '2026-11-16',
            coverageAssertionId: 'a1',
          },
          cards: [
            {
              summary: 'Prior authorization needed: MRI lumbar spine',
              indicator: 'warning',
              detail: 'Complete the questionnaire.',
              source: 'Praxis Health Plan',
            },
          ],
        },
        order('cbc', 'routine', 'laboratory'),
      ])
    ).nativeElement;

    const rows = Array.from(el.querySelectorAll('.order-row'));
    expect(
      rows.map((r) => r.querySelector('.cp-status-badge')?.textContent?.trim()),
    ).toEqual(['PA needed', 'Coverage unknown']);
    expect(rows[0].querySelector('.app-crd-card__summary')?.textContent).toBe(
      'Prior authorization needed: MRI lumbar spine',
    );
    expect(rows[0].querySelector('.app-crd-card__detail')).toBeNull();
    expect(rows[0].textContent).toContain('Complete documentation');
    expect(rows[1].textContent).not.toContain('Complete documentation');
  });

  it('shows prior authorization details only on the matching order', async () => {
    const approval: PriorAuthResponse = {
      orderId: 'o1',
      status: 'APPROVED',
      authorizationNumber: 'PHP-PA-42',
      denialReason: null,
      denialReasonCode: null,
    };
    listPriorAuths.mockReturnValue(
      of([
        approval,
        {
          ...approval,
          orderId: 'o2',
          status: 'DENIED',
          authorizationNumber: null,
          denialReason: 'Criteria not met',
          denialReasonCode: 'criteria',
        },
      ]),
    );
    const fixture = await render('p1', plan, [
      order('o1', 'routine', null),
      order('o2', 'routine', null),
    ]);
    const rows = fixture.nativeElement.querySelectorAll('.order-row');
    expect(rows[0].textContent).toContain('Approved');
    expect(rows[0].textContent).toContain('PHP-PA-42');
    expect(rows[1].textContent).toContain('Denied');
    expect(rows[1].textContent).toContain('Criteria not met');
    expect(rows[1].textContent).not.toContain('PHP-PA-42');
    expect(listPriorAuths).toHaveBeenCalledWith('p1');
  });

  it('shows the decision due time and marks a pended order overdue after it', async () => {
    const pended: PriorAuthResponse = {
      orderId: 'o1',
      status: 'PENDED',
      authorizationNumber: null,
      denialReason: null,
      denialReasonCode: null,
      decisionDueAt: '2099-03-14T16:30:00Z',
    };
    listPriorAuths.mockReturnValue(
      of([
        pended,
        {
          ...pended,
          orderId: 'o2',
          status: 'DOCUMENTS_REQUESTED',
          decisionDueAt: '2026-08-27T15:15:00Z',
        },
        {
          ...pended,
          orderId: 'o3',
          status: 'APPROVED',
          authorizationNumber: 'PHP-PA-7',
          decisionDueAt: null,
        },
      ]),
    );
    const fixture = await render('p1', plan, [
      order('o1', 'routine', null),
      order('o2', 'routine', null),
      order('o3', 'routine', null),
    ]);
    const rows = fixture.nativeElement.querySelectorAll('.order-row');

    expect(rows[0].querySelector('.order-chip').textContent).toBe('PA pended');
    expect(rows[0].textContent).toContain('Decision due');
    expect(rows[0].querySelector('time').getAttribute('datetime')).toBe(
      '2099-03-14T16:30:00Z',
    );
    expect(rows[0].querySelector('.cp-status-badge--critical')).toBeNull();
    expect(rows[1].querySelector('.order-chip').textContent).toBe('PA overdue');
    expect(rows[1].textContent).toContain('Decision was due');
    expect(rows[2].textContent).not.toContain('Decision due');
    expect(rows[2].querySelector('.cp-status-badge--critical')).toBeNull();
  });

  it('should show one status chip per tracked order with its details and actions', async () => {
    const tracked: PriorAuthResponse = {
      orderId: 'o1',
      status: 'DOCUMENTS_REQUESTED',
      authorizationNumber: null,
      denialReason: null,
      denialReasonCode: null,
      payerName: 'Praxis Health Plan',
    };
    listPriorAuths.mockReturnValue(of([tracked]));
    const fixture = await render('p1', plan, [
      {
        ...order('o1', 'routine', 'imaging'),
        coverage: { paNeeded: 'auth-needed' } as PendingOrder['coverage'],
        cards: [
          {
            summary: 'Prior authorization needed',
            indicator: 'warning',
            detail: null,
            source: null,
          },
        ],
      },
    ]);
    const el: HTMLElement = fixture.nativeElement;
    const row = el.querySelector('.order-row') as HTMLElement;
    const buttons = () =>
      Array.from(el.querySelectorAll('button')).filter((button) =>
        button.textContent?.includes('Find in-network provider'),
      );

    expect(row.id).toBe('order-o1');
    expect(
      Array.from(row.querySelectorAll('.cp-status-badge')).map(
        (badge) => badge.textContent,
      ),
    ).toEqual(['Docs requested']);
    expect(row.querySelector('.app-crd-card__summary')?.textContent).toBe(
      'Prior authorization needed',
    );
    expect(row.querySelector('.order-auth')?.textContent).toContain(
      'Praxis Health Plan',
    );
    expect(row.textContent).not.toContain('Submit prior authorization');
    expect(buttons().length).toBe(1);
    expect(row.contains(buttons()[0])).toBe(true);

    Array.from(row.querySelectorAll('button'))
      .find((button) => button.textContent?.includes('View request'))
      ?.click();

    expect(dialog.open).toHaveBeenLastCalledWith(
      CpPriorAuthRequestDialogComponent,
      {
        data: {
          orderName: order('o1', 'routine', 'imaging').code,
          auth: { ...tracked, overdue: false },
        },
        width: '480px',
      },
    );
  });

  it('should separate the payer name from the detail before it', async () => {
    const auth: PriorAuthResponse = {
      orderId: 'o1',
      status: 'DENIED',
      authorizationNumber: null,
      denialReason: 'Criteria not met',
      denialReasonCode: 'criteria',
      payerName: 'Praxis Health Plan',
    };
    listPriorAuths.mockReturnValue(
      of([
        auth,
        { ...auth, orderId: 'o2', status: 'APPROVED', denialReason: null },
      ]),
    );
    const fixture = await render('p1', plan, [
      order('o1', 'routine', null),
      order('o2', 'routine', null),
    ]);
    const lines = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('.order-auth'),
    ).map((line) => line.textContent?.replace(/\s+/g, ' ').trim());

    expect(lines).toEqual([
      'Criteria not met · Praxis Health Plan',
      'Praxis Health Plan',
    ]);
  });

  it('should report the earliest overdue request', async () => {
    const overdue: PriorAuthResponse = {
      orderId: 'o1',
      status: 'PENDED',
      authorizationNumber: null,
      denialReason: null,
      denialReasonCode: null,
      decisionDueAt: '2026-08-27T15:15:00Z',
    };
    listPriorAuths.mockReturnValue(
      of([
        overdue,
        {
          ...overdue,
          orderId: 'o2',
          decisionDueAt: '2026-08-01T10:00:00Z',
        },
      ]),
    );
    const reported = vi.fn();
    const fixture = TestBed.createComponent(CpCarePanelComponent);
    fixture.componentInstance.overdueChange.subscribe(reported);
    fixture.componentRef.setInput('patientId', 'p1');
    fixture.componentRef.setInput('carePlan', null);
    fixture.componentRef.setInput('pending', [
      order('o1', 'routine', null),
      order('o2', 'routine', null),
    ]);
    await fixture.whenStable();

    expect(reported).toHaveBeenLastCalledWith({
      orderId: 'o2',
      orderName: order('o2', 'routine', null).code,
      decisionDueAt: '2026-08-01T10:00:00Z',
    });
  });

  it('opens prior authorization for an eligible unsubmitted order and refreshes after submission', async () => {
    const awaitingAuth = {
      ...order('o1', 'routine', null),
      coverage: { paNeeded: 'auth-needed' } as PendingOrder['coverage'],
    };
    dialog.open.mockReturnValueOnce({
      afterClosed: () => of({ orderId: 'o1' }),
    });
    const fixture = await render('p1', plan, [awaitingAuth]);
    const buttons: HTMLButtonElement[] = Array.from(
      fixture.nativeElement.querySelectorAll('button'),
    );
    buttons
      .find((button) =>
        button.textContent.includes('Submit prior authorization'),
      )
      ?.click();
    expect(dialog.open).toHaveBeenCalledWith(CpPriorAuthDialogComponent, {
      data: awaitingAuth,
      width: '480px',
    });
    expect(listPriorAuths).toHaveBeenCalledTimes(2);
  });

  it('keeps the orders visible when authorization status is unavailable', async () => {
    listPriorAuths.mockReturnValue(throwError(() => new Error('offline')));
    const fixture = await render('p1', plan, [order('o1', 'routine', null)]);
    expect(fixture.nativeElement.textContent).toContain(
      'Could not load prior authorization statuses',
    );
    expect(fixture.nativeElement.textContent).toContain('Order o1');
  });

  it('should hide New order from roles that cannot order', async () => {
    canOrder = false;
    const el: HTMLElement = (await render()).nativeElement;

    expect(newOrderButton(el)).toBeUndefined();
  });

  it('should open the order dialog and emit the placed order', async () => {
    const placed: ServiceRequestResponse = {
      id: 'sr1',
      patientId: 'p1',
      encounterId: null,
      practitionerId: 'dr1',
      display: 'MRI lumbar spine',
      codeSystem: 'http://www.ama-assn.org/go/cpt',
      code: '72148',
      category: 'imaging',
      status: 'active',
      priority: 'routine',
      authoredOn: '2026-11-16',
      coverage: null,
      cards: [],
    };
    dialogResult = placed;
    const fixture = await render();
    const emitted: ServiceRequestResponse[] = [];
    fixture.componentInstance.orderPlaced.subscribe((o) => emitted.push(o));

    newOrderButton(fixture.nativeElement)?.click();

    expect(dialog.open).toHaveBeenCalledWith(CpOrderDialogComponent, {
      data: { patientId: 'p1', practitionerId: 'dr1' },
      width: '560px',
    });
    expect(toast.show).toHaveBeenCalledWith('Order placed');
    expect(emitted).toEqual([placed]);
  });

  it('should emit nothing when the order dialog is cancelled', async () => {
    const fixture = await render();
    const emitted: ServiceRequestResponse[] = [];
    fixture.componentInstance.orderPlaced.subscribe((o) => emitted.push(o));

    newOrderButton(fixture.nativeElement)?.click();

    expect(toast.show).not.toHaveBeenCalled();
    expect(emitted).toEqual([]);
  });
});
