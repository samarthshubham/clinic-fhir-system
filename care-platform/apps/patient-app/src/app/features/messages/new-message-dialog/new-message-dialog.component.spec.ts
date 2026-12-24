import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { MatDialogRef } from '@angular/material/dialog';
import { CpNewMessageDialogComponent } from './new-message-dialog.component';

describe(CpNewMessageDialogComponent.name, () => {
  let fixture: ComponentFixture<CpNewMessageDialogComponent>;
  let component: CpNewMessageDialogComponent;
  let http: HttpTestingController;
  const close = vi.fn();

  beforeEach(() => {
    close.mockReset();
    TestBed.configureTestingModule({
      imports: [CpNewMessageDialogComponent],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: MatDialogRef, useValue: { close } },
      ],
    });
    fixture = TestBed.createComponent(CpNewMessageDialogComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  function submit(): void {
    fixture.nativeElement.querySelector('button[type="submit"]').click();
    fixture.detectChanges();
  }

  it('asks for a topic and a message', () => {
    component.form.setValue({ topic: '  ', text: '' });
    submit();

    expect(fixture.nativeElement.textContent).toContain('Topic is required');
    expect(fixture.nativeElement.textContent).toContain('Message is required');
  });

  it('starts the conversation and closes with its id', () => {
    component.form.setValue({ topic: ' Refill ', text: ' Please ' });
    submit();

    const request = http.expectOne('/api/messages/threads');
    expect(request.request.body).toEqual({ topic: 'Refill', text: 'Please' });
    request.flush({ id: 't9' });

    expect(close).toHaveBeenCalledWith('t9');
  });

  it('stays open with the text when sending fails', () => {
    component.form.setValue({ topic: 'Refill', text: 'Please' });
    submit();

    http
      .expectOne('/api/messages/threads')
      .flush(null, { status: 503, statusText: 'Down' });
    fixture.detectChanges();

    expect(close).not.toHaveBeenCalled();
    expect(component.form.value.text).toBe('Please');
    expect(fixture.nativeElement.textContent).toContain("wasn't sent");
  });
});
