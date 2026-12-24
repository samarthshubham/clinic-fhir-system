import { ComponentFixture, TestBed } from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { provideRouter, Router } from '@angular/router';
import { BehaviorSubject, filter, of, Subject, throwError } from 'rxjs';
import { AuthService } from '@care-platform/auth';
import { AlertPage, AlertResponse } from '@core/alert.models';
import { AlertService } from '@core/alert.service';
import { MessageService } from '@core/message.service';
import { PatientService } from '@features/patients/services/patient.service';
import { CpAttachmentDialogComponent } from './attachment-dialog.component';
import { InboxComponent } from './inbox.component';

function alert(id: string, patientId: string | null): AlertResponse {
  return {
    id,
    patientId,
    observationId: `obs-${id}`,
    reason: 'Systolic BP above 180 mmHg',
    raisedAt: '2026-10-22T10:15:00Z',
    status: 'active',
  };
}

function documentRequest(): AlertResponse {
  return {
    ...alert('request-4827', 'p1'),
    observationId: null,
    type: 'prior-auth-document-request',
    reason: 'Prior authorization documents requested',
  };
}

describe('InboxComponent', () => {
  let alerts: BehaviorSubject<AlertPage | null | undefined>;
  let acknowledge: ReturnType<typeof vi.fn>;
  let refresh: ReturnType<typeof vi.fn>;
  let unread: BehaviorSubject<number>;
  let openDialog: ReturnType<typeof vi.fn>;
  let closed: Subject<boolean | undefined>;
  let getPatient: ReturnType<typeof vi.fn>;

  beforeEach(async () => {
    alerts = new BehaviorSubject<AlertPage | null | undefined>(undefined);
    acknowledge = vi.fn(() => of(alert('a1', 'p1')));
    refresh = vi.fn();
    unread = new BehaviorSubject(0);
    closed = new Subject();
    openDialog = vi.fn(() => ({ afterClosed: () => closed }));
    getPatient = vi.fn((id: string) =>
      id === 'p1'
        ? of({ id, firstName: 'Tony', lastName: 'Stark' })
        : throwError(() => new Error('not found')),
    );
    await TestBed.configureTestingModule({
      imports: [InboxComponent],
      providers: [
        provideRouter([]),
        {
          provide: AlertService,
          useValue: {
            activeAlerts$: alerts.pipe(filter((page) => page !== undefined)),
            acknowledge,
            refresh,
          },
        },
        { provide: MatDialog, useValue: { open: openDialog } },
        {
          provide: MessageService,
          useValue: { threads$: of([]), unreadCount$: unread },
        },
        { provide: PatientService, useValue: { getPatient } },
        { provide: AuthService, useValue: { user: () => null } },
      ],
    }).compileComponents();
  });

  async function render(): Promise<ComponentFixture<InboxComponent>> {
    const fixture = TestBed.createComponent(InboxComponent);
    await fixture.whenStable();
    return fixture;
  }

  function text(fixture: ComponentFixture<InboxComponent>): string {
    return fixture.nativeElement.textContent.replace(/\s+/g, ' ');
  }

  it('should show the loading state until the first poll', async () => {
    const fixture = await render();

    expect(text(fixture)).toContain('Loading alerts');
  });

  it('should show the error state when alerts could not be loaded', async () => {
    alerts.next(null);
    const fixture = await render();

    expect(text(fixture)).toContain('Could not load alerts');
  });

  it('should show the empty state', async () => {
    alerts.next({ items: [], total: 0 });
    const fixture = await render();

    expect(text(fixture)).toContain('No active alerts.');
  });

  it('should list alerts with patient names linking to the dashboard', async () => {
    alerts.next({
      items: [alert('a2', 'p1'), alert('a1', 'p1')],
      total: 2,
    });
    const fixture = await render();
    const links: HTMLAnchorElement[] = Array.from(
      fixture.nativeElement.querySelectorAll('.inbox__patient'),
    );

    expect(links.map((a) => a.textContent?.trim())).toEqual([
      'Tony Stark',
      'Tony Stark',
    ]);
    expect(links[0].getAttribute('href')).toBe('/patients/p1');
    expect(getPatient).toHaveBeenCalledTimes(1);
    expect(text(fixture)).toContain('Systolic BP above 180 mmHg');
  });

  it('shows the document request and the chart link', async () => {
    alerts.next({ items: [documentRequest()], total: 1 });
    const fixture = await render();
    const button: HTMLButtonElement =
      fixture.nativeElement.querySelector('button');
    expect(button.textContent?.trim()).toBe('Attach documents');
    expect(text(fixture)).not.toContain('Acknowledge');
    expect(text(fixture)).toContain('Document request');
    expect(text(fixture)).toContain('Prior authorization documents requested');
    expect(
      fixture.nativeElement
        .querySelector('.inbox__patient')
        .getAttribute('href'),
    ).toBe('/patients/p1');
  });

  it('opens the picker for a request and refreshes after submission', async () => {
    const request = documentRequest();
    alerts.next({ items: [request], total: 1 });
    const fixture = await render();
    fixture.nativeElement.querySelector('button').click();

    expect(openDialog).toHaveBeenCalledWith(CpAttachmentDialogComponent, {
      data: request.id,
    });
    expect(refresh).not.toHaveBeenCalled();
    closed.next(true);
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it('keeps the current alerts when the picker is cancelled', async () => {
    alerts.next({ items: [documentRequest()], total: 1 });
    const fixture = await render();
    fixture.nativeElement.querySelector('button').click();

    closed.next(undefined);
    expect(refresh).not.toHaveBeenCalled();
  });

  it('labels a prior authorization decision with its own alert type', async () => {
    alerts.next({
      items: [
        {
          ...alert('decision-1', 'p1'),
          observationId: null,
          type: 'prior-auth-decision',
          reason: 'Prior authorization approved',
        },
      ],
      total: 1,
    });
    const fixture = await render();

    expect(text(fixture)).toContain('Prior authorization approved');
    expect(
      fixture.nativeElement
        .querySelector('.cp-status-badge--info')
        .textContent.trim(),
    ).toBe('Prior authorization');
  });

  it('marks an overdue prior authorization decision with a critical badge', async () => {
    alerts.next({
      items: [
        {
          ...alert('overdue-1', 'p1'),
          observationId: null,
          type: 'prior-auth-decision-overdue',
          reason: 'Prior authorization decision overdue',
        },
      ],
      total: 1,
    });
    const fixture = await render();

    expect(text(fixture)).toContain('Prior authorization decision overdue');
    expect(
      fixture.nativeElement
        .querySelector('.cp-status-badge--critical')
        .textContent.trim(),
    ).toBe('Decision overdue');
    fixture.nativeElement.querySelector('button').click();
    expect(acknowledge).toHaveBeenCalledWith('overdue-1');
  });

  it('should fall back to the patient id when the name cannot be loaded', async () => {
    alerts.next({ items: [alert('a3', 'p9')], total: 1 });
    const fixture = await render();

    expect(
      fixture.nativeElement.querySelector('.inbox__patient').textContent.trim(),
    ).toBe('Patient p9');
  });

  it('should label alerts without a patient reference', async () => {
    alerts.next({ items: [alert('a4', null)], total: 1 });
    const fixture = await render();

    expect(
      fixture.nativeElement.querySelector('.inbox__patient').textContent.trim(),
    ).toBe('Unknown patient');
    expect(getPatient).not.toHaveBeenCalled();
  });

  it('should acknowledge an alert', async () => {
    alerts.next({ items: [alert('a1', 'p1')], total: 1 });
    const fixture = await render();

    fixture.nativeElement.querySelector('button').click();

    expect(acknowledge).toHaveBeenCalledWith('a1');
  });

  it('should keep working when acknowledging fails', async () => {
    acknowledge.mockReturnValueOnce(throwError(() => new Error('down')));
    alerts.next({ items: [alert('a1', 'p1')], total: 1 });
    const fixture = await render();
    const button: HTMLButtonElement =
      fixture.nativeElement.querySelector('button');

    button.click();
    button.click();

    expect(acknowledge).toHaveBeenCalledTimes(2);
  });

  it('should show the alerts tab first and the unread count on Messages', async () => {
    unread.next(2);
    alerts.next({ items: [alert('a1', 'p1')], total: 1 });

    const fixture = await render();

    const tabs = Array.from(
      fixture.nativeElement.querySelectorAll('a[role="tab"]'),
    ) as HTMLAnchorElement[];
    expect(tabs.map((tab) => tab.textContent!.trim())).toEqual([
      'Alerts 1',
      'Messages 2',
    ]);
    expect(tabs[0].getAttribute('aria-selected')).toBe('true');
    expect(fixture.nativeElement.querySelector('cp-inbox-messages')).toBeNull();
  });

  it('should show the conversations on the Messages tab', async () => {
    const fixture = await render();

    await TestBed.inject(Router).navigateByUrl('/?tab=messages');
    await fixture.whenStable();

    expect(
      fixture.nativeElement.querySelector('cp-inbox-messages'),
    ).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.inbox__list')).toBeNull();
  });
});
