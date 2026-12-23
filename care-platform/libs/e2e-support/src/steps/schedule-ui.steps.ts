import { Then, When } from '@badeball/cypress-cucumber-preprocessor';
import { ctx } from '../support/context';

const visitRow = () =>
  cy.contains('tr', ctx.names['patient'], { timeout: 15_000 });

When('I open the schedule', () => {
  cy.contains('nav a', 'Schedule').click();
  cy.location('pathname').should('eq', '/schedule');
});

When(
  'I book a visit today at {string} for the test patient',
  (time: string) => {
    cy.contains('button', 'New appointment').click();
    cy.get('mat-dialog-container').within(() => {
      cy.get('input[formcontrolname="patient"]').type(ctx.names['patient']);
    });
    cy.contains('mat-option', ctx.names['patient']).click();
    cy.get('mat-dialog-container').within(() => {
      cy.get('input[formcontrolname="time"]').type(time);
      cy.contains('button', 'Book').click();
    });
    cy.get('mat-dialog-container').should('not.exist');
  },
);

When('I check the test patient in', () => {
  visitRow().contains('button', 'Check in').click();
});

When("I start the test patient's visit", () => {
  visitRow().contains('button', 'Start visit').click();
});

Then('the schedule shows the test patient as {string}', (status: string) => {
  visitRow().should('contain.text', status);
});

Then('the schedule offers no chart for the test patient', () => {
  visitRow().find('a').should('not.exist');
});
