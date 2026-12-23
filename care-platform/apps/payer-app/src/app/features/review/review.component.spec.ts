import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import {
  ActivatedRoute,
  convertToParamMap,
  provideRouter,
} from '@angular/router';
import { AuthService } from '@care-platform/auth';
import { of } from 'rxjs';
import { CpPriorAuthReviewComponent } from './review.component';

describe('CpPriorAuthReviewComponent', () => {
  const url = '/api/prior-auths/claim-1';
  const detail = {
    claimId: 'claim-1',
    authorizationReference: 'PHP-PA-1',
    disposition: 'Pended for clinical review',
    pended: true,
    canRequestDocuments: true,
    documentsRequested: false,
    lines: [
      {
        sequence: 1,
        service: 'Cardiac stress test',
        code: '93015',
        rule: {
          name: 'Cardiac stress test',
          requiresPriorAuth: true,
          criteria: [
            {
              linkId: 'exercise',
              operator: 'EQUALS',
              expected: 'true',
              matched: true,
            },
          ],
        },
      },
    ],
    answers: [
      { linkId: 'exercise', question: 'Exercise attempted', values: ['true'] },
    ],
    attachments: [
      { title: 'Stress report', contentType: 'application/pdf', size: 123 },
    ],
  };
  let roles: string[];

  beforeEach(() => {
    roles = ['UM_REVIEWER'];
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        {
          provide: ActivatedRoute,
          useValue: { paramMap: of(convertToParamMap({ id: 'claim-1' })) },
        },
        { provide: AuthService, useValue: { user: () => ({ roles }) } },
      ],
    });
  });

  afterEach(() => TestBed.inject(HttpTestingController).verify());

  function load(response: object = detail) {
    const fixture = TestBed.createComponent(CpPriorAuthReviewComponent);
    const http = TestBed.inject(HttpTestingController);
    http.expectOne(url).flush(response);
    fixture.detectChanges();
    return { fixture, http, el: fixture.nativeElement as HTMLElement };
  }

  function button(el: HTMLElement, label: string): HTMLButtonElement {
    return Array.from(el.querySelectorAll('button')).find(
      (button) => button.textContent.trim() === label,
    )!;
  }

  it('shows the claim, rule match, answers and attachments, and approves a pended request', () => {
    const { fixture, http, el } = load();
    expect(el.textContent).toContain('Cardiac stress test');
    expect(el.textContent).toContain('Matched');
    expect(el.textContent).toContain('Exercise attempted');
    expect(el.textContent).toContain('Stress report');

    button(el, 'Approve').click();
    const request = http.expectOne(url + '/decision');
    expect(request.request.body).toEqual({ decision: 'APPROVE' });
    request.flush({ ...detail, disposition: 'Approved', pended: false });
    fixture.detectChanges();
    expect(el.querySelector('[role=status]')?.textContent).toContain(
      'Decision saved.',
    );
    expect(button(el, 'Approve')).toBeUndefined();
  });

  const member = {
    id: 'member-1',
    memberId: 'PHP-10001',
    name: 'Priya Nair',
    dateOfBirth: '1992-07-28',
    planName: 'Praxis Gold PPO',
    coverageStatus: 'active',
  };

  function text(el: HTMLElement): string {
    return el.textContent.replace(/\s+/g, ' ');
  }

  it('shows the member header, status chips and the missed deadline', () => {
    const { el } = load({
      ...detail,
      member,
      decisionDeadline: '2026-11-20T10:00:00Z',
      breached: true,
      decision: 'pended',
    });
    const header = el.querySelector('mat-card')!;

    expect(header.querySelector('.cp-avatar')?.textContent?.trim()).toBe('PN');
    expect(
      header.querySelector('a[href="/members/member-1"]')?.textContent?.trim(),
    ).toBe('Priya Nair');
    for (const value of [
      'PHP-10001',
      '28 Jul 1992',
      'Praxis Gold PPO',
      'Active',
      'PHP-PA-1',
      'Pended',
      'Breached',
    ]) {
      expect(header.textContent).toContain(value);
    }
    expect(text(el)).toContain('Pended for clinical review · decision was due');
    expect(text(el)).toContain('Prior authorization required');
  });

  it('shows a decided request and a member who is not on file', () => {
    const { el } = load({
      ...detail,
      pended: false,
      disposition: 'Approved',
      member: null,
      decisionDeadline: '2026-11-20T10:00:00Z',
      breached: false,
      decision: 'approved',
    });

    expect(el.textContent).toContain('Member details are not on file.');
    expect(el.querySelector('.cp-status-badge--success')?.textContent).toBe(
      'Approved',
    );
    expect(text(el)).toContain('Approved · decision due');
    expect(button(el, 'Approve')).toBeUndefined();
  });

  it('suggests the payer denial reason codes without restricting them', () => {
    const { fixture } = load();
    const component = fixture.componentInstance;
    expect(component.reasonSuggestions()).toHaveLength(4);
    component.denial.controls.reasonCode.setValue('coverage');
    expect(component.reasonSuggestions().map((reason) => reason.code)).toEqual([
      'no-active-coverage',
    ]);
    component.denial.controls.reasonCode.setValue('criteria');
    expect(component.reasonSuggestions()).toEqual([]);
  });

  it('downloads an attachment the payer holds and reports a failure', () => {
    const create = vi.fn(() => 'blob:note');
    const revoke = vi.fn();
    URL.createObjectURL = create;
    URL.revokeObjectURL = revoke;
    const click = vi
      .spyOn(HTMLAnchorElement.prototype, 'click')
      .mockImplementation(() => undefined);
    const { fixture, http, el } = load({
      ...detail,
      attachments: [
        { title: 'Visit note', contentType: 'text/plain', contentIndex: 0 },
        { title: 'Link only', contentType: null, contentIndex: null },
      ],
    });
    const open = () =>
      el.querySelector<HTMLButtonElement>('[aria-label="Open Visit note"]')!;
    expect(el.querySelector('[aria-label="Open Link only"]')).toBeNull();

    open().click();
    http
      .expectOne(url + '/attachments/0')
      .flush(new Blob(['note'], { type: 'text/plain' }));
    fixture.detectChanges();
    expect(click).toHaveBeenCalled();
    expect(revoke).toHaveBeenCalledWith('blob:note');

    open().click();
    http
      .expectOne(url + '/attachments/0')
      .flush(new Blob(), { status: 404, statusText: 'Not Found' });
    fixture.detectChanges();
    expect(el.querySelector('[role=alert]')?.textContent).toContain(
      'Could not open the attachment',
    );
    click.mockRestore();
  });

  it('requires both denial fields and sends the reason for a valid denial', () => {
    const { fixture, http, el } = load();
    button(el, 'Deny').click();
    fixture.detectChanges();
    expect(button(el, 'Confirm denial').disabled).toBe(true);
    fixture.componentInstance.submit('DENY');
    http.expectNone(url + '/decision');

    fixture.componentInstance.denial.setValue({
      reasonCode: 'criteria',
      reasonText: '  Missing criteria  ',
    });
    fixture.detectChanges();
    expect(button(el, 'Confirm denial').disabled).toBe(false);
    fixture.componentInstance.submit('DENY');
    const request = http.expectOne(url + '/decision');
    expect(request.request.body).toEqual({
      decision: 'DENY',
      reasonCode: 'criteria',
      reasonText: 'Missing criteria',
    });
    request.flush({ ...detail, disposition: 'Denied', pended: false });
  });

  it('keeps a pended request available and handles a conflict', () => {
    const { fixture, http, el } = load();
    button(el, 'Pend').click();
    const request = http.expectOne(url + '/decision');
    expect(request.request.body).toEqual({ decision: 'PEND' });
    request.flush(detail);
    fixture.detectChanges();
    expect(button(el, 'Approve')).toBeTruthy();

    button(el, 'Approve').click();
    http
      .expectOne(url + '/decision')
      .flush({}, { status: 409, statusText: 'Conflict' });
    fixture.detectChanges();
    expect(el.querySelector('[role=alert]')?.textContent).toContain(
      'Return to the queue',
    );
  });

  it('requests documents from the clinic and shows the persisted request state', () => {
    const { fixture, http, el } = load();
    button(el, 'Request documents').click();
    const request = http.expectOne(url + '/document-request');
    expect(request.request.method).toBe('POST');
    request.flush({ ...detail, documentsRequested: true });
    fixture.detectChanges();
    expect(el.querySelector('[role=status]')?.textContent).toContain(
      'Documents requested',
    );
    expect(button(el, 'Request documents')).toBeUndefined();
  });

  it('keeps the action available after a delivery error', () => {
    const { fixture, http, el } = load();
    button(el, 'Request documents').click();
    http
      .expectOne(url + '/document-request')
      .flush({}, { status: 502, statusText: 'Bad Gateway' });
    fixture.detectChanges();
    expect(el.querySelector('[role=alert]')?.textContent).toContain(
      'Could not request documents',
    );
    expect(button(el, 'Request documents').disabled).toBe(false);
  });

  it('hides decision actions from read-only staff', () => {
    roles = ['PAYER_ADMIN'];
    const { fixture, http, el } = load();
    expect(button(el, 'Approve')).toBeUndefined();
    fixture.componentInstance.submit('APPROVE');
    http.expectNone(url + '/decision');
  });

  it('shows a loading state followed by a read error', () => {
    const fixture = TestBed.createComponent(CpPriorAuthReviewComponent);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(
      el.querySelector('[aria-label="Loading authorization"]'),
    ).toBeTruthy();
    TestBed.inject(HttpTestingController)
      .expectOne(url)
      .flush({}, { status: 404, statusText: 'Not Found' });
    fixture.detectChanges();
    expect(el.querySelector('[role=alert]')?.textContent).toContain(
      'Could not load',
    );
  });
});
