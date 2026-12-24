import { Then, When } from '@badeball/cypress-cucumber-preprocessor';
import { ctx } from '../support/context';

const unreadOnToday = (topic: string) =>
  cy.contains(
    'section[aria-labelledby="today-messages"] li.today__message',
    topic,
    { timeout: 15_000 },
  );

Then('Today lists an unread message about {string}', (topic: string) => {
  cy.viewport(1280, 800);
  unreadOnToday(topic).should('contain.text', ctx.names['patient']);
});

When('I open the unread message {string} from Today', (topic: string) => {
  cy.window().then((window) =>
    cy.spy(window.console, 'error').as('inboxConsoleError'),
  );
  unreadOnToday(topic).find('a').click();
  cy.location('pathname').should('eq', '/inbox');
  cy.contains('cp-inbox-thread h2', topic).should('be.visible');
});

Then('the inbox conversation shows {string}', (text: string) => {
  cy.contains('cp-inbox-thread .thread__item', text, {
    timeout: 15_000,
  }).should('be.visible');
});

When('I reply {string} in the inbox conversation', (text: string) => {
  cy.get('cp-inbox-thread textarea').type(text);
  cy.contains('cp-inbox-thread button', 'Send').click();
  cy.get('cp-inbox-thread textarea').should('have.value', '');
});

When('I mark the inbox conversation resolved', () => {
  cy.contains('cp-inbox-thread button', 'Mark resolved').click();
  cy.contains('cp-inbox-thread .cp-status-badge', 'Resolved').should(
    'be.visible',
  );
});

Then('the clinician app logged no errors in the inbox', () => {
  cy.get('@inboxConsoleError').should('not.have.been.called');
});
