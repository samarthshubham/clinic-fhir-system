import { Then, When } from '@badeball/cypress-cucumber-preprocessor';
import { ctx } from '../support/context';

const visit = () =>
  cy.contains('li.today__visit', ctx.names['patient'], { timeout: 15_000 });

Then("today's schedule lists the test patient", () => {
  visit().should('exist');
});

Then("today's schedule lists the test patient as next", () => {
  visit().should('contain.text', 'Next');
});

Then('the next patient card shows the note {string}', (note: string) => {
  cy.get('section[aria-labelledby="today-next"]', { timeout: 15_000 })
    .should('contain.text', ctx.names['patient'])
    .and('contain.text', note);
});

When('I open the full day from Today', () => {
  cy.contains('a', 'Full day').click();
  cy.location('pathname').should('eq', '/schedule');
});

Then('Today shows the schedule card only', () => {
  cy.get('section.today__card').should('have.length', 1);
  cy.contains('Needs your attention').should('not.exist');
  cy.contains('Next patient').should('not.exist');
});
