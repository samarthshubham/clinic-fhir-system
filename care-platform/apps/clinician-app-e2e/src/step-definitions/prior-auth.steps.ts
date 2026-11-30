import { Given, Then, When } from '@badeball/cypress-cucumber-preprocessor';

interface QueueItem {
  claimId: string;
  authorizationReference: string;
}

const PAYER_API = 'http://localhost:9095/api';
const orderRow = (display: string) =>
  cy.contains('li.order-row', display, { timeout: 15_000 });

Given('the payer can validate a PAS request for a cardiac stress test', () => {
  cy.task('ensurePasSubmissionFixtures', null, { timeout: 780_000 });
});

function submitPriorAuth(display: string, place: string, document?: string) {
  cy.window().then((window) =>
    cy.spy(window.console, 'error').as('priorAuthConsoleErrors'),
  );
  cy.intercept('POST', '/api/prior-auths').as('submitPriorAuth');
  orderRow(display).contains('button', 'Submit prior authorization').click();
  const dialog = () => cy.get('cp-prior-auth-dialog');
  dialog().find('input[formcontrolname="placeOfService"]').type(place);
  if (document) {
    dialog().contains('mat-checkbox', document).click();
  }
  dialog().contains('button', 'Submit to payer').click();
  cy.wait<{ orderId: string }, { message?: string }>('@submitPriorAuth', {
    responseTimeout: 75_000,
  }).then(({ request, response }) => {
    expect(response?.statusCode, response?.body?.message).to.equal(200);
    cy.wrap(request.body.orderId).as('priorAuthOrderId');
  });
}

When(
  'I submit prior authorization for {string} in place of service {string}',
  (display: string, place: string) => submitPriorAuth(display, place),
);

When(
  'I submit prior authorization for {string} in place of service {string} with document {string}',
  submitPriorAuth,
);

Then(
  'the order {string} shows prior authorization {string}',
  (display: string, status: string) => {
    orderRow(display)
      .contains('[role="status"]', `Prior authorization: ${status}`, {
        timeout: 75_000,
      })
      .scrollIntoView()
      .should('be.visible');
  },
);

function payerClaimId() {
  return cy.get<string>('@priorAuthOrderId').then((orderId) =>
    cy
      .request<{
        entry: { resource: { id: string } }[];
      }>(
        `http://localhost:8081/fhir/Claim?identifier=${encodeURIComponent('http://praxis.clinic/fhir/identifier/claim|PX-PA-' + orderId)}`,
      )
      .then(({ body }) => {
        expect(body.entry).to.have.length(1);
        return body.entry[0].resource.id;
      }),
  );
}

When('the reviewer requests documents through the payer app', () => {
  cy.get('@priorAuthConsoleErrors').should('not.have.been.called');
  cy.intercept('POST', '/api/prior-auths/*/document-request').as(
    'documentRequest',
  );
  cy.location('href').then((chartUrl) => {
    payerClaimId().then((claimId) => {
      const appUrl = Cypress.env('payerUrl') as string;
      cy.origin(
        appUrl,
        { args: { appUrl, claimId } },
        ({ appUrl, claimId }) => {
          cy.visit(appUrl + '/login');
          cy.get('input[formcontrolname="username"]').type('reviewer');
          cy.get('input[formcontrolname="password"]').type('Reviewer#2026', {
            log: false,
          });
          cy.contains('button', 'Sign in').click();
          cy.location('pathname').should('eq', '/queue');
          cy.visit(appUrl + '/queue/' + encodeURIComponent(claimId), {
            onBeforeLoad(window) {
              cy.spy(window.console, 'error').as('payerConsoleErrors');
            },
          });
          cy.contains('button', 'Request documents').click();
          cy.wait('@documentRequest', { responseTimeout: 40_000 })
            .its('response.statusCode')
            .should('eq', 200);
          cy.contains('[role="status"]', 'Documents requested.').should(
            'be.visible',
          );
          cy.get('@payerConsoleErrors').should('not.have.been.called');
        },
      );
      cy.visit(chartUrl, {
        onBeforeLoad(window) {
          cy.spy(window.console, 'error').as('priorAuthConsoleErrors');
        },
      });
    });
  });
});

When("the payer approves the test patient's cardiac stress test", () => {
  payerClaimId().then((claimId) => {
    cy.request<{ accessToken: string }>('POST', `${PAYER_API}/auth/login`, {
      username: 'reviewer',
      password: 'Reviewer#2026',
    }).then(({ body: { accessToken } }) => {
      cy.request<{ items: QueueItem[] }>({
        url: `${PAYER_API}/prior-auths?status=pended`,
        headers: { Authorization: `Bearer ${accessToken}` },
      }).then(({ body }) => {
        const row = body.items.find((item) => item.claimId === claimId);
        if (!row) {
          throw new Error(
            'The submitted authorization is missing from the reviewer queue',
          );
        }
        cy.wrap(row.authorizationReference).as('priorAuthNumber');
      });
      cy.request({
        method: 'POST',
        url: `${PAYER_API}/prior-auths/${claimId}/decision`,
        headers: { Authorization: `Bearer ${accessToken}` },
        body: { decision: 'APPROVE' },
      })
        .its('status')
        .should('eq', 200);
    });
  });
});

Then(
  'the order {string} shows prior authorization {string} and its authorization number',
  (display: string, status: string) => {
    cy.get<string>('@priorAuthNumber').then((authNumber) => {
      orderRow(display)
        .contains('[role="status"]', `Prior authorization: ${status}`, {
          timeout: 90_000,
        })
        .should('contain.text', authNumber);
    });
  },
);

When('I open the clinician Inbox for the prior authorization decision', () => {
  cy.contains('a', 'Inbox').click();
});

Then("the test patient's Inbox entry says {string}", (message: string) => {
  cy.contains('li.inbox__item', message, { timeout: 20_000 }).should(
    'contain.text',
    'E2E-pas-',
  );
});

Then('the clinician app logged no errors during prior authorization', () => {
  cy.get('@priorAuthConsoleErrors').should('not.have.been.called');
});

function payerQueueAndDetails() {
  return payerClaimId().then((claimId) =>
    cy
      .request<{ accessToken: string }>('POST', `${PAYER_API}/auth/login`, {
        username: 'reviewer',
        password: 'Reviewer#2026',
      })
      .then(({ body: { accessToken } }) => {
        const headers = { Authorization: `Bearer ${accessToken}` };
        return cy
          .request<{
            items: QueueItem[];
          }>({ url: `${PAYER_API}/prior-auths?status=pended`, headers })
          .then(({ body }) =>
            cy
              .request<{
                documentsRequested: boolean;
                attachments: { title: string }[];
              }>({
                url: `${PAYER_API}/prior-auths/${claimId}`,
                headers,
              })
              .then((review) => ({
                inQueue: body.items.some((item) => item.claimId === claimId),
                review: review.body,
              })),
          );
      }),
  );
}

Then('the pending review is waiting on documents', () => {
  payerQueueAndDetails().then(({ inQueue, review }) => {
    expect(inQueue).to.equal(false);
    expect(review.documentsRequested).to.equal(true);
  });
});

When('I send the diagnostic report and visit note from the request', () => {
  cy.intercept('POST', '/api/alerts/*/documents').as('sendDocuments');
  cy.contains('li.inbox__item', 'Prior authorization documents requested')
    .contains('button', 'Attach documents')
    .click();
  const dialog = () => cy.get('cp-attachment-dialog');
  dialog().contains('mat-checkbox', 'Follow-up exercise report').click();
  dialog().contains('mat-checkbox', 'Visit note').click();
  dialog().contains('button', 'Send documents').click();
  cy.wait('@sendDocuments', { responseTimeout: 40_000 }).then(
    ({ response }) => {
      expect(response?.statusCode, JSON.stringify(response?.body)).to.equal(
        204,
      );
    },
  );
  dialog().should('not.exist');
});

Then('the payer review is queued with both documents', () => {
  payerQueueAndDetails().then(({ inQueue, review }) => {
    expect(inQueue).to.equal(true);
    expect(review.documentsRequested).to.equal(false);
    expect(review.attachments.map((attachment) => attachment.title)).to.include(
      'Follow-up exercise report',
    );
    expect(
      review.attachments.some((attachment) =>
        attachment.title.startsWith('Visit note'),
      ),
    ).to.equal(true);
  });
});

Then(
  'the payer review screen shows the submitted document {string}',
  (title: string) => {
    payerClaimId().then((claimId) => {
      const appUrl = Cypress.env('payerUrl') as string;
      cy.origin(
        appUrl,
        { args: { appUrl, claimId, title } },
        ({ appUrl, claimId, title }) => {
          cy.visit(appUrl + '/login');
          cy.get('input[formcontrolname="username"]').type('reviewer');
          cy.get('input[formcontrolname="password"]').type('Reviewer#2026', {
            log: false,
          });
          cy.contains('button', 'Sign in').click();
          cy.location('pathname').should('eq', '/queue');
          cy.visit(appUrl + '/queue/' + encodeURIComponent(claimId), {
            onBeforeLoad(window) {
              cy.spy(window.console, 'error').as('payerConsoleErrors');
            },
          });
          cy.contains('mat-card-title, h2', 'Attachments')
            .closest('mat-card')
            .contains('li', title)
            .should('be.visible');
          cy.get('@payerConsoleErrors').should('not.have.been.called');
        },
      );
    });
  },
);
