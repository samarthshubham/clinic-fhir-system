import { Given, Then, When } from '@badeball/cypress-cucumber-preprocessor';
import { asStaff } from '../support/api';
import { ctx, isoDate } from '../support/context';

const orderDialog = () => cy.get('mat-dialog-container');
const pendingOrder = (display: string) =>
  cy.contains('li.order-row', display, { timeout: 15_000 });

// Dialogs autofocus only after their open animation, stealing focus from earlier clicks.
const waitForDialogFocus = (dialog: string) => cy.focused().closest(dialog);

function choose(
  select: Cypress.Chainable<JQuery<HTMLElement>>,
  option: string | RegExp,
): void {
  select.click().should('have.attr', 'aria-expanded', 'true');
  cy.contains('mat-option', option).should('be.visible').click();
}

const orderSelect = (control: string) =>
  orderDialog().find(`mat-select[formcontrolname="${control}"]`);

function placeOrder(
  entryPoint: string,
  display: string,
  system: string,
  code: string,
  category: string,
): void {
  cy.get(entryPoint)
    .contains('button', 'New order', { timeout: 15_000 })
    .click();
  waitForDialogFocus('mat-dialog-container');
  orderDialog().find('input[formcontrolname="display"]').type(display).blur();
  choose(orderSelect('category'), category);
  choose(orderSelect('codeSystem'), system);
  orderDialog().find('input[formcontrolname="code"]').type(code).blur();
  orderDialog().contains('button', 'Place order').click();
  orderDialog()
    .find('h2', { timeout: 15_000 })
    .should('contain.text', 'Order placed');
}

When(
  'I place the order {string} with {word} code {string} in category {string}',
  (display: string, system: string, code: string, category: string) =>
    placeOrder('cp-care-panel', display, system, code, category),
);

When(
  'I place the order {string} with {word} code {string} in category {string} from the patient header',
  (display: string, system: string, code: string, category: string) =>
    placeOrder('cp-patient-header', display, system, code, category),
);

Then('the order dialog shows the coverage badge {string}', (label: string) => {
  orderDialog().find('.cp-status-badge').should('have.text', label);
});

Then('the order dialog shows the card {string}', (summary: string) => {
  orderDialog().find('.app-crd-card__summary').should('contain.text', summary);
});

Then('the order dialog offers {string}', (action: string) => {
  orderDialog()
    .contains('button', action)
    .should('be.visible')
    .and('be.enabled');
});

When('I close the order dialog', () => {
  orderDialog().contains('button', 'Done').click();
  orderDialog().should('not.exist');
});

Then(
  'the pending order {string} shows the coverage badge {string} and the card {string}',
  (display: string, label: string, summary: string) => {
    pendingOrder(display).within(() => {
      cy.get('.cp-status-badge').should('have.text', label);
      cy.get('.app-crd-card__summary').should('contain.text', summary);
      cy.contains('button', 'Complete documentation')
        .scrollIntoView()
        .should('be.visible');
    });
  },
);

const documentation = () => cy.get('cp-documentation-dialog');
const question = (linkId: string) =>
  documentation().find(`[data-link-id="${linkId}"]`);
const questionSelect = (linkId: string) => question(linkId).find('mat-select');

Given('the payer offers the MRI documentation questionnaire', () => {
  cy.task('ensureMriDtrFixtures', null, { timeout: 780_000 });
});

Given('the test patient has a chart diagnosis of low back pain', () => {
  asStaff('clinician', 'POST', '/api/conditions', {
    patientId: ctx.ids['patient'],
    code: '279039007',
    display: 'Low back pain',
    clinicalStatus: 'active',
    onsetDate: isoDate(-60),
  })
    .its('status')
    .should('eq', 201);
});

When('I open documentation from the order dialog', () => {
  cy.window().then((window) => {
    cy.spy(window.console, 'error').as('documentationConsoleErrors');
  });
  orderDialog().contains('button', 'Complete documentation').click();
  waitForDialogFocus('cp-documentation-dialog');
});

Then('the MRI form shows the diagnosis prefilled from the chart', () => {
  documentation()
    .contains('h2', 'MRI lumbar spine documentation', { timeout: 20_000 })
    .should('be.visible');
  question('primary-diagnosis')
    .find('input')
    .should('have.value', 'Low back pain');
  question('primary-diagnosis')
    .contains('Prefilled from the chart')
    .should('exist');
});

When(
  'I enter {int} weeks of conservative therapy and save the draft',
  (weeks: number) => {
    question('conservative-therapy-weeks')
      .find('input')
      .clear()
      .type(String(weeks));
    documentation().contains('button', 'Save draft').click();
    documentation()
      .contains('[role="status"]', 'Draft saved.')
      .should('be.visible');
  },
);

When('I close documentation', () => {
  documentation().contains('button', 'Close').click();
  documentation().should('not.exist');
});

When(
  'I reopen documentation from the pending order {string}',
  (display: string) => {
    pendingOrder(display).contains('button', 'Complete documentation').click();
    waitForDialogFocus('cp-documentation-dialog');
  },
);

Then(
  'the MRI form shows {int} weeks of conservative therapy',
  (weeks: number) => {
    question('conservative-therapy-weeks')
      .find('input')
      .should('have.value', String(weeks));
  },
);

When(
  'I enter {int} weeks of conservative therapy with no deficit or prior imaging and complete the MRI documentation',
  (weeks: number) => {
    question('conservative-therapy-weeks')
      .find('input')
      .clear()
      .type(String(weeks));
    for (const linkId of ['neurological-deficit', 'prior-imaging-done']) {
      choose(questionSelect(linkId), /^No$/);
    }
    documentation().contains('button[type="submit"]', 'Complete').click();
    documentation()
      .contains('[role="status"]', 'Documentation complete.', {
        timeout: 20_000,
      })
      .should('be.visible');
  },
);

When('I record a neurological deficit and no prior imaging', () => {
  choose(questionSelect('neurological-deficit'), /^Yes$/);
  choose(questionSelect('prior-imaging-done'), /^No$/);
  question('prior-imaging-date').should('not.exist');
});

When('I try to complete the MRI documentation', () => {
  documentation()
    .find('button[type="submit"]')
    .should('contain.text', 'Complete')
    .click();
});

Then('the deficit description is required', () => {
  question('neurological-deficit-description')
    .contains('[role="alert"]', 'An answer is required.')
    .should('exist');
  question('neurological-deficit-description')
    .find('textarea')
    .should('be.focused');
});

When('I describe the deficit and complete the MRI documentation', () => {
  question('neurological-deficit-description')
    .find('textarea')
    .type('Progressive left ankle weakness');
  documentation()
    .find('button[type="submit"]')
    .should('contain.text', 'Complete')
    .click();
});

Then('the MRI documentation is complete', () => {
  documentation()
    .contains('[role="status"]', 'Documentation complete.', { timeout: 20_000 })
    .should('be.visible');
  question('neurological-deficit-description').should(
    'contain.text',
    'Progressive left ankle weakness',
  );
  documentation().contains('button', 'Save draft').should('not.exist');
});

Then('the clinician app logged no errors during documentation', () => {
  cy.get('@documentationConsoleErrors').should('not.have.been.called');
});

Given('the payer offers the echocardiogram documentation questionnaire', () => {
  cy.task('ensureEchocardiogramDtrFixtures', null, { timeout: 780_000 });
});

Given('the test patient has a chart diagnosis of heart failure', () => {
  asStaff('clinician', 'POST', '/api/conditions', {
    patientId: ctx.ids['patient'],
    code: '84114007',
    display: 'Heart failure',
    clinicalStatus: 'active',
    onsetDate: isoDate(-90),
  })
    .its('status')
    .should('eq', 201);
});

function answerYes(linkId: string): void {
  question(linkId).find('mat-select').click();
  cy.contains('mat-option', /^Yes$/).click();
}

Then(
  'the echocardiogram form shows the chart indication and the reviewing network',
  () => {
    documentation()
      .contains('h2', 'Echocardiogram documentation', { timeout: 20_000 })
      .should('be.visible');
    question('indication').find('input').should('have.value', 'Heart failure');
    question('indication').should(
      'contain.text',
      'Indications on the chart: Heart failure',
    );
    question('review-network').should(
      'contain.text',
      'Praxis Standard Network',
    );
    question('chart-indication-found').should('not.exist');
    question('reduced-ejection-fraction-plan').should('not.exist');
  },
);

When(
  'I pick the chart diagnosis, attach the prior report and enter an ejection fraction of {int}',
  (fraction: number) => {
    question('indication-condition').find('mat-select').click();
    cy.contains('mat-option', 'Heart failure').click();
    answerYes('symptoms-new-or-worse');
    answerYes('prior-echo-done');
    question('prior-echo-date').find('input').type('2025-06-10');
    question('prior-echo-report')
      .find('input[type="file"]')
      .selectFile({
        contents: Cypress.Buffer.from('%PDF-1.4\n% echocardiogram report\n'),
        fileName: 'echo-2025-06-10.pdf',
        mimeType: 'application/pdf',
      });
    question('prior-echo-report').should('contain.text', 'echo-2025-06-10.pdf');
    question('last-ejection-fraction').find('input').type(String(fraction));
  },
);

Then('the echocardiogram form asks for the treatment changes', () => {
  question('reduced-ejection-fraction-plan')
    .find('textarea', { timeout: 15_000 })
    .should('be.visible');
});

When(
  'I describe the treatment changes and try to complete the echocardiogram documentation',
  () => {
    question('reduced-ejection-fraction-plan')
      .find('textarea')
      .type('Started sacubitril-valsartan in July');
    documentation().find('button[type="submit"]').click();
  },
);

Then('the echocardiogram form needs my signature', () => {
  documentation()
    .contains(
      '[role="alert"]',
      'The payer needs your signature to complete this documentation.',
    )
    .scrollIntoView()
    .should('be.visible');
});

When('I sign and complete the echocardiogram documentation', () => {
  documentation().contains('mat-checkbox', 'I sign this documentation').click();
  documentation().find('button[type="submit"]').click();
});

Then('the echocardiogram documentation is signed and complete', () => {
  documentation()
    .contains('[role="status"]', 'Documentation complete.', { timeout: 20_000 })
    .should('be.visible');
  documentation().should('contain.text', 'Signed on');
  question('prior-echo-report').should('contain.text', 'echo-2025-06-10.pdf');
  question('indication-condition').should('contain.text', 'Heart failure');
});
