import { HttpErrorResponse } from '@angular/common/http';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { provideRouter } from '@angular/router';
import { Subject, of } from 'rxjs';
import { AlertService } from '@core/alert.service';
import { CpDocumentationDialogComponent } from '@features/dashboard/components/cp-documentation-dialog/cp-documentation-dialog.component';
import { CpPriorAuthDialogComponent } from '@features/dashboard/components/cp-prior-auth-dialog/cp-prior-auth-dialog.component';
import { CpAttachmentDialogComponent } from '@features/inbox/attachment-dialog.component';
import { OrdersComponent } from './orders.component';
import { Worklist, WorklistItem } from './orders.model';
import { OrdersService } from './orders.service';

const counts = { needsAction: 1, awaitingPayer: 2, open: 5, completed: 4 };

function item(overrides: Partial<WorklistItem> = {}): WorklistItem {
  return {
    orderId: 'o1',
    patientId: 'p1',
    patientName: 'Ramon Castillo',
    display: 'Continuous glucose monitor',
    codeSystem: 'http://www.cms.gov/Medicare/Coding/HCPCSReleaseCodeSets',
    code: 'E2103',
    category: 'equipment',
    status: 'active',
    priority: 'routine',
    authoredOn: '2026-12-08',
    coverage: null,
    documentation: { status: 'NOT_NEEDED', answeredCount: null },
    priorAuth: {
      status: 'NOT_NEEDED',
      decisionDueAt: null,
      overdue: false,
      authorizationNumber: null,
      documentsRequestedOn: null,
      documentRequestAlertId: null,
    },
    nextStep: 'VIEW',
    ...overrides,
  };
}

describe('OrdersComponent', () => {
  let items: WorklistItem[];
  let service: { worklist: ReturnType<typeof vi.fn> };
  let closed: Subject<void>;
  let dialog: { open: ReturnType<typeof vi.fn> };
  let alerts: { refresh: ReturnType<typeof vi.fn> };
  let fixture: ComponentFixture<OrdersComponent>;

  async function render(): Promise<HTMLElement> {
    await TestBed.configureTestingModule({
      imports: [OrdersComponent],
      providers: [
        provideRouter([]),
        { provide: OrdersService, useValue: service },
        { provide: MatDialog, useValue: dialog },
        { provide: AlertService, useValue: alerts },
      ],
    }).compileComponents();
    fixture = TestBed.createComponent(OrdersComponent);
    await fixture.whenStable();
    return fixture.nativeElement;
  }

  const text = (el: Element | null) =>
    el?.textContent?.replace(/\s+/g, ' ').trim() ?? '';
  const button = (el: HTMLElement, label: string) =>
    Array.from(
      el.querySelectorAll<HTMLElement>('button, a[mat-stroked-button]'),
    ).find((candidate) => text(candidate).includes(label))!;

  beforeEach(() => {
    items = [item()];
    service = { worklist: vi.fn(() => of({ items, counts })) };
    closed = new Subject();
    dialog = { open: vi.fn(() => ({ afterClosed: () => closed })) };
    alerts = { refresh: vi.fn() };
  });

  it('should open on the orders that need action with every count', async () => {
    const el = await render();

    expect(service.worklist).toHaveBeenCalledWith('needs-action');
    expect(text(el.querySelector('.orders__summary'))).toBe(
      '5 open · 1 needs action',
    );
    expect(
      Array.from(el.querySelectorAll('mat-button-toggle')).map(text),
    ).toEqual([
      'Needs action 1',
      'Awaiting payer 2',
      'All open 5',
      'Completed',
    ]);
    const cells = Array.from(el.querySelectorAll('tr[mat-row] td')).map(text);
    expect(cells[0]).toContain('Continuous glucose monitor');
    expect(cells[0]).toContain('HCPCS E2103');
    expect(cells.slice(1)).toEqual([
      'Ramon Castillo',
      'Dec 8, 2026',
      'routine',
      'Coverage unknown',
      'Not needed',
      'Not needed',
      'View',
    ]);
    expect(el.querySelectorAll('a[href="/patients/p1"]')).toHaveLength(2);
  });

  it('should load another view', async () => {
    const el = await render();
    items = [];

    button(el, 'Completed').click();
    await fixture.whenStable();

    expect(service.worklist).toHaveBeenLastCalledWith('completed');
    expect(text(el)).toContain('No orders in this view.');
  });

  it('should note the due time, the request date or the number', async () => {
    const auth = item().priorAuth;
    items = [
      item({
        orderId: 'o1',
        priorAuth: {
          ...auth,
          status: 'PENDED',
          decisionDueAt: '2026-12-14T09:00:00',
        },
      }),
      item({
        orderId: 'o2',
        priorAuth: {
          ...auth,
          status: 'PENDED',
          overdue: true,
          decisionDueAt: '2026-12-09T14:36:00',
        },
      }),
      item({
        orderId: 'o3',
        priorAuth: {
          ...auth,
          status: 'DOCUMENTS_REQUESTED',
          decisionDueAt: '2026-12-14T09:00:00',
          documentsRequestedOn: '2026-12-06',
        },
      }),
      item({
        orderId: 'o4',
        patientId: null,
        authoredOn: null,
        code: null,
        priorAuth: {
          ...auth,
          status: 'APPROVED',
          authorizationNumber: 'PHP-PA-1',
        },
      }),
    ];

    const el = await render();

    const notes = Array.from(
      el.querySelectorAll('.mat-column-priorAuth .orders__sub'),
    ).map(text);
    expect(notes).toEqual([
      'Due Dec 14, 9:00 AM',
      'Decision was due Dec 9, 2:36 PM',
      'Payer asked Dec 6',
      'PHP-PA-1',
    ]);
  });

  it('should open the dialog of each next step and reload after it', async () => {
    items = [
      item({ orderId: 'doc', nextStep: 'CONTINUE_DOCUMENTATION' }),
      item({
        orderId: 'auth',
        nextStep: 'SUBMIT_PRIOR_AUTH',
        priority: null,
      }),
      item({
        orderId: 'attach',
        nextStep: 'ATTACH_DOCUMENTS',
        priorAuth: { ...item().priorAuth, documentRequestAlertId: 'flag-1' },
      }),
    ];
    const el = await render();

    button(el, 'Continue documentation').click();
    button(el, 'Submit prior authorization').click();
    button(el, 'Attach documents').click();

    expect(dialog.open.mock.calls.map(([component]) => component)).toEqual([
      CpDocumentationDialogComponent,
      CpPriorAuthDialogComponent,
      CpAttachmentDialogComponent,
    ]);
    expect(dialog.open.mock.calls[0][1].data).toEqual({ orderId: 'doc' });
    expect(dialog.open.mock.calls[1][1].data).toMatchObject({
      id: 'auth',
      code: 'Continuous glucose monitor',
      priority: 'routine',
    });
    expect(dialog.open.mock.calls[2][1].data).toBe('flag-1');

    closed.next();
    await fixture.whenStable();

    expect(alerts.refresh).toHaveBeenCalled();
    expect(service.worklist.mock.calls.length).toBeGreaterThan(1);
  });

  it('should fall back to View without a document request alert', async () => {
    items = [item({ nextStep: 'ATTACH_DOCUMENTS' })];

    const el = await render();

    expect(
      text(el.querySelector('.mat-column-next[mat-cell], td.orders__next')),
    ).toBe('View');
  });

  it('should offer a retry and keep the counts while loading', async () => {
    const el = await render();
    const pending = new Subject<Worklist>();
    service.worklist.mockReturnValueOnce(pending);

    button(el, 'All open').click();
    await fixture.whenStable();
    expect(text(el)).toContain('Loading orders…');
    expect(text(el.querySelector('.orders__summary'))).toContain('5 open');

    pending.error(new HttpErrorResponse({ status: 503 }));
    await fixture.whenStable();
    expect(text(el)).toContain('Could not load orders.');

    button(el, 'Try again').click();
    await fixture.whenStable();
    expect(el.querySelectorAll('tr[mat-row]')).toHaveLength(1);
  });
});
