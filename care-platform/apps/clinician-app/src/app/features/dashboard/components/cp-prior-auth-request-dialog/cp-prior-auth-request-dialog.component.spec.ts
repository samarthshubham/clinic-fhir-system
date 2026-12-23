import { TestBed } from '@angular/core/testing';
import { MAT_DIALOG_DATA } from '@angular/material/dialog';
import { TrackedPriorAuth } from '@features/dashboard/prior-auth.service';
import { CpPriorAuthRequestDialogComponent } from './cp-prior-auth-request-dialog.component';

describe('CpPriorAuthRequestDialogComponent', () => {
  async function render(auth: Partial<TrackedPriorAuth>) {
    TestBed.configureTestingModule({
      imports: [CpPriorAuthRequestDialogComponent],
      providers: [
        {
          provide: MAT_DIALOG_DATA,
          useValue: {
            orderName: 'Cardiac stress test',
            auth: {
              orderId: 'o1',
              status: 'PENDED',
              authorizationNumber: null,
              denialReason: null,
              denialReasonCode: null,
              overdue: false,
              ...auth,
            },
          },
        },
      ],
    });
    const fixture = TestBed.createComponent(CpPriorAuthRequestDialogComponent);
    await fixture.whenStable();
    const el: HTMLElement = fixture.nativeElement;
    return {
      el,
      fields: Array.from(el.querySelectorAll('dd')).map((dd) =>
        dd.textContent?.trim(),
      ),
    };
  }

  it('should show a pended request with its decision due time', async () => {
    const { el, fields } = await render({
      decisionDueAt: '2099-03-14T12:00:00',
    });

    expect(el.textContent).toContain('Cardiac stress test');
    expect(fields).toEqual(['Pended', '—', '—', '14 Mar 2099, 12:00 pm']);
  });

  it('should show the authorization number and denial reason', async () => {
    const { el, fields } = await render({
      status: 'DENIED',
      authorizationNumber: 'PHP-PA-60214',
      denialReason: 'Resting ECG findings not yet documented',
    });

    expect(fields).toEqual([
      'Denied',
      'PHP-PA-60214',
      'Resting ECG findings not yet documented',
      '—',
    ]);
    expect(el.querySelectorAll('button').length).toBe(1);
    expect(el.querySelector('input, textarea')).toBeNull();
  });
});
