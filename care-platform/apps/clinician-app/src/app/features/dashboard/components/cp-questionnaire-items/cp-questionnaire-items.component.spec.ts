import { TestBed } from '@angular/core/testing';
import { provideNoopAnimations } from '@angular/platform-browser/animations';
import { DocumentationForm } from '@features/dashboard/documentation-form';
import { DocumentationResponse } from '@features/dashboard/documentation.model';
import { CpQuestionnaireItemsComponent } from './cp-questionnaire-items.component';

const response: DocumentationResponse = {
  serviceRequestId: 'order-1',
  questionnaireResponseId: null,
  questionnaire: 'https://example.org/Questionnaire/mri',
  title: 'MRI documentation',
  status: 'in-progress',
  items: [
    {
      linkId: 'symptom-onset',
      text: 'Symptom onset',
      type: 'string',
      required: false,
      repeats: false,
      readOnly: false,
      options: [],
      enableWhen: [],
      enableBehavior: null,
      answers: [{ value: { valueString: 'Three weeks ago' }, prefilled: true }],
      items: [],
    },
  ],
};

describe('CpQuestionnaireItemsComponent', () => {
  function render(model: DocumentationForm) {
    const fixture = TestBed.createComponent(CpQuestionnaireItemsComponent);
    fixture.componentRef.setInput('model', model);
    fixture.componentRef.setInput('evaluation', model.evaluate());
    fixture.componentRef.setInput('formId', 'doc');
    fixture.detectChanges();
    return fixture;
  }

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [CpQuestionnaireItemsComponent],
      providers: [provideNoopAnimations()],
    });
  });

  it('keeps an answer row when the same items get a new form', () => {
    const fixture = render(new DocumentationForm(response));
    const question = (): Element =>
      fixture.nativeElement.querySelector('[data-link-id="symptom-onset"]')
        .firstElementChild;
    const before = question();

    const next = new DocumentationForm(response);
    fixture.componentRef.setInput('model', next);
    fixture.componentRef.setInput('evaluation', next.evaluate());
    fixture.detectChanges();

    expect(before).toBeTruthy();
    expect(question()).toBe(before);
  });
});
