import { Then, When } from '@badeball/cypress-cucumber-preprocessor';
import { ctx } from '../support/context';

const worklistRow = () =>
  cy.contains('tr', ctx.names['patient'], { timeout: 30_000 });

When('I open the orders worklist', () => {
  cy.contains('nav a', 'Orders').click();
  cy.location('pathname').should('eq', '/orders');
});

When('I show the {string} orders', (view: string) => {
  cy.contains('mat-button-toggle', view).click();
});

When(
  'I submit prior authorization from the worklist in place of service {string}',
  (place: string) => {
    cy.intercept('POST', '/api/prior-auths').as('submitPriorAuth');
    worklistRow().contains('button', 'Submit prior authorization').click();
    cy.get('cp-prior-auth-dialog').within(() => {
      cy.get('input[formcontrolname="placeOfService"]').type(place);
      cy.contains('button', 'Submit to payer').click();
    });
    cy.wait('@submitPriorAuth', { responseTimeout: 75_000 })
      .its('response.statusCode')
      .should('eq', 200);
    cy.get('mat-dialog-container').should('not.exist');
  },
);

Then('the worklist row for the test patient shows {string}', (text: string) => {
  worklistRow().should('contain.text', text);
});

Then('the worklist no longer lists the test patient', () => {
  cy.contains('tr', ctx.names['patient']).should('not.exist');
});

When("I view the test patient's order", () => {
  worklistRow().contains('a', 'View').click();
  cy.location('pathname').should('eq', `/patients/${ctx.ids['patient']}`);
});
