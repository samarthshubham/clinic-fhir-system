import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { MAT_DIALOG_DATA, MatDialogRef } from '@angular/material/dialog';
import { CpAttachmentDialogComponent } from './attachment-dialog.component';

describe('CpAttachmentDialogComponent', () => {
  const url = '/api/alerts/request-1/documents';
  const close = vi.fn();
  let fixture: ComponentFixture<CpAttachmentDialogComponent>;
  let http: HttpTestingController;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [CpAttachmentDialogComponent],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: MAT_DIALOG_DATA, useValue: 'request-1' },
        { provide: MatDialogRef, useValue: { close } },
      ],
    }).compileComponents();
    close.mockClear();
    fixture = TestBed.createComponent(CpAttachmentDialogComponent);
    fixture.detectChanges();
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('submits only selected record identifiers and closes after confirmation', () => {
    http.expectOne({ method: 'GET', url }).flush([
      { kind: 'REPORT', id: 'report-1', title: 'Exercise report' },
      { kind: 'NOTE', id: 'note-2', title: 'Visit note' },
    ]);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    el.querySelector<HTMLInputElement>('mat-checkbox input')!.click();
    fixture.componentInstance.submit();
    const request = http.expectOne({ method: 'POST', url });
    expect(request.request.body).toEqual({
      documents: [{ kind: 'REPORT', id: 'report-1' }],
    });
    expect(close).not.toHaveBeenCalled();
    request.flush(null);
    expect(close).toHaveBeenCalledWith(true);
  });

  it('shows a retryable error after failed delivery', () => {
    const note = { kind: 'NOTE' as const, id: 'visit-2', title: 'Visit note' };
    http.expectOne({ method: 'GET', url }).flush([note]);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    el.querySelector<HTMLInputElement>('mat-checkbox input')!.click();
    fixture.componentInstance.submit();
    http.expectOne({ method: 'POST', url }).flush(null, {
      status: 503,
      statusText: 'Unavailable',
    });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain(
      'Document delivery could not be confirmed',
    );
    expect(close).not.toHaveBeenCalled();
  });
});
