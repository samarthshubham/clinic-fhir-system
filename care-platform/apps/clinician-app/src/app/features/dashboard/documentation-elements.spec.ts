import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { MAT_DIALOG_DATA, MatDialogRef } from '@angular/material/dialog';
import { provideNoopAnimations } from '@angular/platform-browser/animations';
import { CpDocumentationDialogComponent } from './components/cp-documentation-dialog/cp-documentation-dialog.component';
import { CpQuestionnaireItemsComponent } from './components/cp-questionnaire-items/cp-questionnaire-items.component';
import {
  DocumentationForm,
  MAX_ATTACHMENT_BYTES,
  SIGNATURE_KEY,
  displayAnswer,
} from './documentation-form';
import {
  DocumentationItem,
  DocumentationResponse,
  DocumentationValue,
} from './documentation.model';

const ANSWERS = 'http://praxishealthplan.example/fhir/CodeSystem/dtr-answers';
const UCUM = 'http://unitsofmeasure.org';
const LOCATION =
  'http://praxishealthplan.example/fhir/Location/praxis-clinic-location';

function item(
  linkId: string,
  type: string,
  extra: Partial<DocumentationItem> = {},
): DocumentationItem {
  return {
    linkId,
    prefix: null,
    text: linkId,
    textXhtml: null,
    type,
    required: false,
    repeats: false,
    readOnly: false,
    hidden: false,
    calculated: false,
    options: [],
    enableWhen: [],
    enableBehavior: null,
    enabledByExpression: null,
    mimeTypes: [],
    unitOptions: [],
    referenceResources: [],
    lookupQuestionnaire: null,
    context: [],
    answers: [],
    items: [],
    ...extra,
  };
}

const coding = (code: string, display: string): DocumentationValue => ({
  valueCoding: { system: ANSWERS, code, display },
});

function echoForm(
  overrides: Partial<DocumentationResponse> = {},
): DocumentationResponse {
  return {
    serviceRequestId: 'echo-1',
    questionnaireResponseId: null,
    questionnaire:
      'http://praxishealthplan.example/fhir/Questionnaire/echocardiogram',
    title: 'Echocardiogram documentation',
    status: 'in-progress',
    signatureRequired: true,
    signedAt: null,
    items: [
      item('instructions', 'display', {
        textXhtml:
          '<div xmlns="http://www.w3.org/1999/xhtml">A <b>transthoracic</b> study</div>',
      }),
      item('indication', 'open-choice', {
        prefix: '1',
        text: 'Indication',
        context: [
          { label: 'Indications on the chart', values: ['Heart failure'] },
        ],
      }),
      item('indication-condition', 'reference', {
        prefix: '2',
        referenceResources: ['Condition'],
        options: [
          {
            value: {
              valueReference: {
                reference: 'Condition/c1',
                display: 'Heart failure',
              },
            },
            exclusive: false,
            xhtml: null,
          },
        ],
      }),
      item('chart-indication-found', 'boolean', {
        hidden: true,
        calculated: true,
        readOnly: true,
        answers: [{ value: { valueBoolean: true }, prefilled: true }],
      }),
      item('current-symptoms', 'choice', {
        repeats: true,
        options: [
          {
            value: coding('chest-pain', 'Chest pain'),
            exclusive: false,
            xhtml: null,
          },
          {
            value: coding('no-current-symptoms', 'No current symptoms'),
            exclusive: true,
            xhtml:
              '<div xmlns="http://www.w3.org/1999/xhtml"><b>None</b></div>',
          },
        ],
      }),
      item('last-ejection-fraction', 'decimal'),
      item('reduced-ejection-fraction-plan', 'text', {
        enabledByExpression: false,
      }),
      item('prior-echo-report', 'attachment', {
        mimeTypes: ['application/pdf'],
      }),
      item('body-weight', 'quantity', {
        unitOptions: [
          { system: UCUM, code: 'kg', display: '(kilogram)' },
          { system: UCUM, code: '[lb_av]', display: '(pound)' },
        ],
      }),
      item('bmi', 'decimal', { calculated: true, readOnly: true }),
      item('performing-location', 'choice', {
        options: [
          {
            value: {
              valueReference: {
                reference: LOCATION,
                display: 'Praxis Clinic Springfield',
              },
            },
            exclusive: false,
            xhtml: null,
          },
        ],
        answers: [
          {
            value: {
              valueReference: {
                reference: LOCATION,
                display: 'Praxis Clinic Springfield',
              },
            },
            prefilled: true,
          },
        ],
      }),
      item('cardiac-evaluation', 'reference', {
        lookupQuestionnaire:
          'http://praxishealthplan.example/fhir/Questionnaire/echocardiogram|1.0.0',
      }),
    ],
    ...overrides,
  };
}

function question(model: DocumentationForm, linkId: string) {
  const found = (items: DocumentationItem[]): DocumentationItem | undefined =>
    items
      .flatMap((entry) => [entry, ...entry.items])
      .find((entry) => entry.linkId === linkId);
  const entry = found(model.response.items);
  if (!entry) throw new Error('Missing question ' + linkId);
  return model.controls(entry)[0];
}

function answersFor(
  model: DocumentationForm,
  linkId: string,
  complete = false,
) {
  return model
    .evaluate(complete)
    .request.answers.find((answer) => answer.linkId === linkId)?.values;
}

describe('DocumentationForm with the DTR must-support elements', () => {
  it('serializes quantity, reference and attachment answers', () => {
    const model = new DocumentationForm(echoForm());
    question(model, 'body-weight').setValue({
      valueQuantity: {
        value: 80,
        code: 'kg',
        system: UCUM,
        unit: '(kilogram)',
      },
    });
    question(model, 'indication-condition').setValue({
      valueReference: { reference: 'Condition/c1', display: 'Heart failure' },
    });
    question(model, 'prior-echo-report').setValue({
      valueAttachment: {
        contentType: 'application/pdf',
        data: 'JVBERg==',
        title: 'echo.pdf',
        size: 4,
      },
    });

    expect(answersFor(model, 'body-weight')).toEqual([
      {
        valueQuantity: {
          value: 80,
          code: 'kg',
          system: UCUM,
          unit: '(kilogram)',
        },
      },
    ]);
    expect(answersFor(model, 'indication-condition')).toEqual([
      {
        valueReference: { reference: 'Condition/c1', display: 'Heart failure' },
      },
    ]);
    expect(
      answersFor(model, 'prior-echo-report')?.[0].valueAttachment?.title,
    ).toBe('echo.pdf');
    expect(answersFor(model, 'performing-location')).toEqual([
      {
        valueReference: {
          reference: LOCATION,
          display: 'Praxis Clinic Springfield',
        },
      },
    ]);
  });

  it('flags a quantity without its unit, an oversized file and an exclusive answer with others', () => {
    const model = new DocumentationForm(echoForm());
    question(model, 'body-weight').setValue({ valueQuantity: { value: 80 } });
    question(model, 'prior-echo-report').setValue({
      valueAttachment: {
        contentType: 'application/pdf',
        data: 'A'.repeat(Math.ceil((MAX_ATTACHMENT_BYTES * 4) / 3) + 8),
      },
    });
    const symptoms = model.response.items.find(
      (entry) => entry.linkId === 'current-symptoms',
    ) as DocumentationItem;
    model.controls(symptoms)[0].setValue(symptoms.options[0].value);
    model.addAnswer(symptoms);
    model.controls(symptoms)[1].setValue(symptoms.options[1].value);

    const { errors } = model.evaluate();

    expect(errors.get('body-weight')).toBe('format');
    expect(errors.get('prior-echo-report')).toBe('file');
    expect(errors.get('current-symptoms')).toBe('exclusive');

    question(model, 'body-weight').setValue({ valueQuantity: { value: null } });
    expect(model.evaluate().errors.has('body-weight')).toBe(false);
    expect(answersFor(model, 'body-weight')).toEqual([]);
  });

  it('hides items their expression disables and takes live results over the sent ones', () => {
    const model = new DocumentationForm(echoForm());
    expect(model.live).toBe(true);
    expect(model.evaluate().enabled.has('reduced-ejection-fraction-plan')).toBe(
      false,
    );
    expect(model.evaluate().calculated.get('bmi')).toEqual([]);

    const live = echoForm({
      items: echoForm().items.map((entry) =>
        entry.linkId === 'reduced-ejection-fraction-plan'
          ? { ...entry, enabledByExpression: true }
          : entry.linkId === 'bmi'
            ? {
                ...entry,
                answers: [{ value: { valueDecimal: 24.7 }, prefilled: true }],
              }
            : entry,
      ),
    });
    const evaluation = model.evaluate(false, live);

    expect(evaluation.enabled.has('reduced-ejection-fraction-plan')).toBe(true);
    expect(evaluation.calculated.get('bmi')).toEqual([24.7]);
    expect(evaluation.calculated.get('chart-indication-found')).toEqual([true]);
    expect(
      evaluation.request.answers.map((answer) => answer.linkId),
    ).not.toContain('bmi');
  });

  it('needs the signature to complete a form that asks for one', () => {
    const model = new DocumentationForm(echoForm());

    expect(model.evaluate(true).errors.get(SIGNATURE_KEY)).toBe('required');
    expect(model.evaluate(false).errors.has(SIGNATURE_KEY)).toBe(false);

    model.signature.setValue(true);
    const { errors, request } = model.evaluate(true);
    expect(errors.has(SIGNATURE_KEY)).toBe(false);
    expect(request.signed).toBe(true);
  });

  it('displays the new answer types', () => {
    expect(
      displayAnswer({ valueQuantity: { value: 80, unit: '(kilogram)' } }),
    ).toBe('80 (kilogram)');
    expect(displayAnswer({ valueQuantity: { value: null } })).toBe('');
    expect(
      displayAnswer({ valueReference: { reference: 'Condition/c1' } }),
    ).toBe('Condition/c1');
    expect(
      displayAnswer({
        valueAttachment: { contentType: 'application/pdf', data: 'x' },
      }),
    ).toBe('Attached file');
    expect(new DocumentationForm({ ...echoForm(), items: [] }).live).toBe(
      false,
    );
  });
});

describe('CpQuestionnaireItemsComponent with the DTR must-support elements', () => {
  let fixture: ComponentFixture<CpQuestionnaireItemsComponent>;
  let model: DocumentationForm;

  function render(): void {
    fixture.componentRef.setInput('evaluation', model.evaluate());
    fixture.detectChanges();
  }

  function element<T extends Element>(selector: string): T | null {
    return fixture.nativeElement.querySelector(selector);
  }

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [CpQuestionnaireItemsComponent],
      providers: [provideNoopAnimations()],
    });
    fixture = TestBed.createComponent(CpQuestionnaireItemsComponent);
    model = new DocumentationForm(echoForm());
    fixture.componentRef.setInput('model', model);
    fixture.componentRef.setInput('formId', 'doc');
    render();
  });

  it('renders prefixes, XHTML text, context and calculated values, and leaves hidden and disabled items out', () => {
    const text = fixture.nativeElement.textContent as string;
    expect(element('b')?.textContent).toBe('transthoracic');
    expect(element('[data-link-id="indication"] label')?.textContent).toContain(
      '1',
    );
    expect(text).toContain('Indications on the chart: Heart failure');
    expect(element('[data-link-id="chart-indication-found"]')).toBeNull();
    expect(
      element('[data-link-id="reduced-ejection-fraction-plan"]'),
    ).toBeNull();
    expect(element('[data-link-id="bmi"]')?.textContent).toContain(
      'Not calculated yet',
    );
    expect(
      element('[data-link-id="cardiac-evaluation"]')?.textContent,
    ).toContain('No completed documentation for the linked form yet');
    expect(
      element<HTMLInputElement>('[data-link-id="prior-echo-report"] input')
        ?.accept,
    ).toBe('application/pdf');
  });

  it('sets a quantity from its number and unit', () => {
    const input = element<HTMLInputElement>(
      '[data-link-id="body-weight"] input',
    ) as HTMLInputElement;
    input.value = '81.5';
    input.dispatchEvent(new Event('input'));
    const component = fixture.componentInstance as unknown as {
      setQuantityUnit: (
        control: unknown,
        item: DocumentationItem,
        code: string,
      ) => void;
      quantityUnit: (control: unknown) => string | null;
      quantityValue: (control: unknown) => number | string;
    };
    const weight = model.response.items.find(
      (entry) => entry.linkId === 'body-weight',
    ) as DocumentationItem;
    const control = model.controls(weight)[0];
    component.setQuantityUnit(control, weight, '[lb_av]');

    expect(control.value).toEqual({
      valueQuantity: {
        value: 81.5,
        code: '[lb_av]',
        system: UCUM,
        unit: '(pound)',
      },
    });
    expect(component.quantityUnit(control)).toBe('[lb_av]');
    expect(component.quantityValue(control)).toBe(81.5);
    input.value = '';
    input.dispatchEvent(new Event('input'));
    expect(component.quantityValue(control)).toBe('');
  });

  it('reads a chosen file into an attachment answer', async () => {
    const input = element<HTMLInputElement>(
      '[data-link-id="prior-echo-report"] input',
    ) as HTMLInputElement;
    const file = new File(['%PDF-1.4'], 'echo.pdf', {
      type: 'application/pdf',
    });
    Object.defineProperty(input, 'files', {
      value: [file],
      configurable: true,
    });
    input.dispatchEvent(new Event('change'));
    await new Promise((resolve) => setTimeout(resolve, 50));
    render();

    expect(question(model, 'prior-echo-report').value).toEqual({
      valueAttachment: {
        contentType: 'application/pdf',
        data: btoa('%PDF-1.4'),
        title: 'echo.pdf',
        size: 8,
      },
    });
    expect(fixture.nativeElement.textContent).toContain('echo.pdf');

    Object.defineProperty(input, 'files', { value: [] });
    input.dispatchEvent(new Event('change'));
    expect(question(model, 'prior-echo-report').value).toBeNull();
  });
});

describe('Echocardiogram documentation dialog', () => {
  const url = '/api/service-requests/echo-1/documentation';
  let fixture: ComponentFixture<CpDocumentationDialogComponent>;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [CpDocumentationDialogComponent],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideNoopAnimations(),
        { provide: MAT_DIALOG_DATA, useValue: { orderId: 'echo-1' } },
        {
          provide: MatDialogRef,
          useValue: { id: 'echo-dialog', disableClose: false },
        },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(CpDocumentationDialogComponent);
  });

  afterEach(() => http.verify());

  function button(label: string): HTMLButtonElement | undefined {
    return Array.from<HTMLButtonElement>(
      fixture.nativeElement.querySelectorAll('button'),
    ).find((candidate) => candidate.textContent?.trim() === label);
  }

  it('evaluates the expressions as answers change and reveals the item they enable', async () => {
    http.expectOne(url).flush(echoForm());
    await fixture.whenStable();
    const fraction = fixture.nativeElement.querySelector(
      '[data-link-id="last-ejection-fraction"] input',
    ) as HTMLInputElement;
    fraction.value = '35';
    fraction.dispatchEvent(new Event('input'));
    await new Promise((resolve) => setTimeout(resolve, 450));

    const evaluate = http.expectOne(url + '/evaluate');
    expect(evaluate.request.body.answers).toContainEqual({
      linkId: 'last-ejection-fraction',
      values: [{ valueDecimal: 35 }],
    });
    evaluate.flush(
      echoForm({
        items: echoForm().items.map((entry) =>
          entry.linkId === 'reduced-ejection-fraction-plan'
            ? { ...entry, enabledByExpression: true }
            : entry,
        ),
      }),
    );
    await fixture.whenStable();

    expect(
      fixture.nativeElement.querySelector(
        '[data-link-id="reduced-ejection-fraction-plan"] textarea',
      ),
    ).toBeTruthy();
  });

  it('completes only once the clinician signs, and shows when it was signed', async () => {
    http.expectOne(url).flush(echoForm());
    await fixture.whenStable();

    button('Complete')?.click();
    await fixture.whenStable();
    expect(fixture.nativeElement.textContent).toContain(
      'The payer needs your signature to complete this documentation.',
    );
    http.expectNone(url + '/complete');

    const checkbox = fixture.nativeElement.querySelector(
      'mat-checkbox input',
    ) as HTMLInputElement;
    checkbox.click();
    await fixture.whenStable();
    button('Complete')?.click();
    const complete = http.expectOne(url + '/complete');
    expect(complete.request.body.signed).toBe(true);
    complete.flush(
      echoForm({ status: 'completed', signedAt: '2026-12-24T09:30:00+00:00' }),
    );
    await fixture.whenStable();

    expect(fixture.nativeElement.textContent).toContain(
      'Signed on 24 Dec 2026',
    );
    expect(fixture.nativeElement.querySelector('mat-checkbox')).toBeNull();
  });
});
