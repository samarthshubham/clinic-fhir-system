import { Given, Then, When } from '@badeball/cypress-cucumber-preprocessor';
import { apiUrl, PASSWORDS } from '../support/api';
import { ctx } from '../support/context';

interface QueueItem {
  claimId: string;
  authorizationReference: string;
}

const PAYER_API = 'http://localhost:9095/api';
const PAYER_FHIR = 'http://localhost:8081/fhir';
const CLINIC_FHIR = 'http://localhost:8080/fhir';
const PRIOR_AUTH_CHIP: Record<string, string> = {
  Pended: 'PA pended',
  'Documents requested': 'Docs requested',
  Approved: 'Approved',
};
const orderRow = (display: string) =>
  cy.contains('li.order-row', display, { timeout: 15_000 });

Given('the payer can validate a PAS submission', () => {
  cy.task('ensurePasSubmissionFixtures', null, { timeout: 780_000 });
});

function submitPriorAuth(display: string, place: string, document?: string) {
  cy.window().then((window) => {
    const error = window.console.error;
    if ('restore' in error) {
      cy.wrap(error, { log: false }).as('priorAuthConsoleErrors');
    } else {
      cy.spy(window.console, 'error').as('priorAuthConsoleErrors');
    }
  });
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
      .contains('.order-chip', PRIOR_AUTH_CHIP[status], { timeout: 75_000 })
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
        `${PAYER_FHIR}/Claim?identifier=${encodeURIComponent('http://praxis.clinic/fhir/identifier/claim|PX-PA-' + orderId)}`,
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
      orderRow(display).contains('.order-chip', PRIOR_AUTH_CHIP[status], {
        timeout: 90_000,
      });
      orderRow(display).find('.order-auth').should('contain.text', authNumber);
    });
  },
);

interface DecisionRecord {
  id: string;
  timestamp?: string;
  entry: {
    resource: {
      entry?: { resource: { related?: { reference: { value: string } }[] } }[];
    };
  }[];
}

When('the clinic recorded the submission 8 days ago', () => {
  cy.get<string>('@priorAuthOrderId').then((orderId) => {
    cy.request<SearchBundle<DecisionRecord>>(
      `${CLINIC_FHIR}/Bundle?identifier=${encodeURIComponent('http://praxis.clinic/fhir/identifier/pas-decision|')}&_count=200`,
    ).then(({ body }) => {
      const record = (body.entry ?? [])
        .map(({ resource }) => resource)
        .find(
          (bundle) =>
            bundle.entry[0]?.resource.entry?.[0]?.resource.related?.[0]
              ?.reference.value === `PX-PA-${orderId}`,
        );
      if (!record) throw new Error('The clinic has no record of the request');
      cy.task('trackTestData', { providerResources: [`Bundle/${record.id}`] });
      cy.request('PUT', `${CLINIC_FHIR}/Bundle/${record.id}`, {
        ...record,
        timestamp: new Date(Date.now() - 8 * 86_400_000).toISOString(),
      });
    });
  });
});

Then('the order {string} shows its decision overdue', (display: string) => {
  orderRow(display).contains('.order-chip', 'PA overdue', { timeout: 30_000 });
  orderRow(display)
    .find('.order-auth')
    .should('contain.text', 'Decision was due');
  orderRow(display).scrollIntoView();
  cy.contains(
    '.dashboard__overdue',
    `Prior authorization decision overdue: ${display}, due`,
  ).should('be.visible');
  cy.contains('.dashboard__overdue button', 'View order').click();
  orderRow(display).should('have.focus');
});

Then(
  "the test patient's Inbox shows {string} after the next decision refresh",
  (message: string) => {
    cy.contains('li.inbox__item', message, { timeout: 90_000 })
      .should('contain.text', ctx.names['patient'])
      .find('.cp-status-badge--critical')
      .should('have.text', 'Decision overdue');
  },
);

When('I open the clinician Inbox for the prior authorization decision', () => {
  cy.contains('a', 'Inbox').click();
});

Then("the test patient's Inbox entry says {string}", (message: string) => {
  cy.contains('li.inbox__item', ctx.names['patient'], {
    timeout: 20_000,
  }).should('contain.text', message);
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

function sendDocuments(titles: string[]): void {
  cy.intercept('POST', '/api/alerts/*/documents').as('sendDocuments');
  cy.contains('li.inbox__item', ctx.names['patient'])
    .should('contain.text', 'Prior authorization documents requested')
    .contains('button', 'Attach documents')
    .click();
  const dialog = () => cy.get('cp-attachment-dialog');
  for (const title of titles) {
    dialog().contains('mat-checkbox', title).click();
  }
  dialog().contains('button', 'Send documents').click();
  cy.wait('@sendDocuments', { responseTimeout: 40_000 }).then(
    ({ response }) => {
      expect(response?.statusCode, JSON.stringify(response?.body)).to.equal(
        204,
      );
    },
  );
  dialog().should('not.exist');
}

When('I send the diagnostic report and visit note from the request', () => {
  sendDocuments(['Follow-up exercise report', 'Visit note']);
});

When('I attach the visit note from the request', () => {
  sendDocuments(['Visit note']);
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
            .scrollIntoView()
            .should('be.visible');
          cy.get('@payerConsoleErrors').should('not.have.been.called');
        },
      );
    });
  },
);

function reviewQueuedOrder(
  service: string,
  memberAlias: string,
  action: 'request-documents' | 'approve',
): void {
  const clinicianUrl = Cypress.env('clinicianUrl') as string;
  const payerUrl = Cypress.env('payerUrl') as string;
  cy.intercept('POST', '/api/prior-auths/*/document-request').as(
    'journeyRequest',
  );
  cy.intercept('POST', '/api/prior-auths/*/decision').as('journeyDecision');
  cy.origin(
    payerUrl,
    {
      args: {
        service,
        member: ctx.names[`${memberAlias}:memberId`],
        password: PASSWORDS['reviewer'],
        action,
      },
    },
    ({ service, member, password, action }) => {
      const consoleSpy = {
        onBeforeLoad(window: Cypress.AUTWindow) {
          cy.spy(window.console, 'error').as('journeyPayerConsoleErrors');
        },
      };
      if (action === 'request-documents') {
        cy.visit('/login', consoleSpy);
        cy.get('input[formcontrolname="username"]').type('reviewer');
        cy.get('input[formcontrolname="password"]').type(password, {
          log: false,
        });
        cy.contains('button', 'Sign in').click();
        cy.location('pathname').should('eq', '/queue');
      } else {
        cy.visit('/queue', consoleSpy);
      }

      const row = () => cy.contains('cp-queue tbody tr', member);
      row().find('time').should('have.attr', 'datetime');
      row().find('.mat-column-time').should('contain.text', 'left');
      row().contains('a', service).click();
      cy.contains('h1', 'Prior authorization review').should('be.visible');

      if (action === 'request-documents') {
        cy.contains('button', 'Request documents').click();
        cy.wait('@journeyRequest', { responseTimeout: 40_000 })
          .its('response.statusCode')
          .should('eq', 200);
        cy.contains('[role="status"]', 'Documents requested.').should(
          'be.visible',
        );
      } else {
        cy.contains('mat-card', 'Attachments')
          .contains('li', 'Visit note')
          .scrollIntoView()
          .should('be.visible');
        cy.contains('button', 'Approve').click();
        cy.wait('@journeyDecision', { responseTimeout: 40_000 })
          .its('response.statusCode')
          .should('eq', 200);
        cy.contains('[role="status"]', 'Decision saved.').should('be.visible');
      }
      cy.get('@journeyPayerConsoleErrors').should('not.have.been.called');
    },
  );
  cy.visit(
    action === 'request-documents'
      ? `${clinicianUrl}/patients/${ctx.ids['patient']}`
      : `${clinicianUrl}/inbox`,
    {
      onBeforeLoad(window) {
        cy.spy(window.console, 'error').as('priorAuthConsoleErrors');
      },
    },
  );
}

When(
  'the reviewer opens the queued order {string} for {string} and requests documents',
  (service: string, member: string) => {
    reviewQueuedOrder(service, member, 'request-documents');
  },
);

function decisionWebhookCount() {
  return cy
    .request<string>({
      url: `${apiUrl()}/actuator/prometheus`,
      log: false,
    })
    .then(({ body }) => {
      const sample = body
        .split('\n')
        .find(
          (line) =>
            line.startsWith('http_server_requests_seconds_count{') &&
            line.includes('method="POST"') &&
            line.includes('status="204"') &&
            line.includes('uri="/api/alerts/prior-auth-subscription"'),
        );
      return Number(sample?.split(' ').at(-1) ?? 0);
    });
}

When(
  'the reviewer approves the queued order {string} for {string} with the visit note',
  (service: string, member: string) => {
    payerQueueAndDetails().then(({ inQueue, review }) => {
      expect(inQueue, 'request returned to the review queue').to.equal(true);
      expect(review.documentsRequested).to.equal(false);
    });
    decisionWebhookCount().as('pasWebhookCountBeforeApproval', {
      type: 'static',
    });
    reviewQueuedOrder(service, member, 'approve');
  },
);

interface SearchBundle<T> {
  entry?: { resource: T }[];
}

Then("payer Provenance records the reviewer's approval", () => {
  payerClaimId().then((claimId) => {
    cy.request<
      SearchBundle<{
        id: string;
        meta: { versionId: string };
        preAuthRef: string;
      }>
    >(`${PAYER_FHIR}/ClaimResponse?request=Claim/${claimId}`).then(
      ({ body }) => {
        expect(body.entry).to.have.length(1);
        const response = body.entry![0].resource;
        expect(response.preAuthRef).to.match(/^PHP-PA-/);
        cy.wrap(response.preAuthRef).as('priorAuthNumber');
        const target = `ClaimResponse/${response.id}`;
        cy.request<
          SearchBundle<{
            target: { reference: string }[];
            agent: { who: { identifier: { value: string } } }[];
            reason: { text: string }[];
          }>
        >(`${PAYER_FHIR}/Provenance?target=${target}`).then(
          ({ body: provenance }) => {
            const decisions = (provenance.entry ?? []).map(
              ({ resource }) => resource,
            );
            expect(
              decisions.some(
                (decision) =>
                  decision.target.some(
                    ({ reference }) =>
                      reference ===
                      `${target}/_history/${response.meta.versionId}`,
                  ) &&
                  decision.agent.some(
                    ({ who }) => who.identifier.value === 'reviewer',
                  ) &&
                  decision.reason.some(
                    ({ text }) => text === 'Approved after clinical review',
                  ),
              ),
              'approval Provenance for the stored ClaimResponse version',
            ).to.equal(true);
          },
        );
      },
    );
  });
});

function registerPriorAuthArtifacts(patientId: string): void {
  cy.request<
    SearchBundle<{
      extension?: { url: string; valueReference?: { reference: string } }[];
    }>
  >(`${CLINIC_FHIR}/Flag?patient=${patientId}`).then(({ body }) => {
    const providerResources = (body.entry ?? [])
      .flatMap(({ resource }) => resource.extension ?? [])
      .filter(
        ({ url }) =>
          url === 'http://hl7.org/fhir/StructureDefinition/flag-detail',
      )
      .map(({ valueReference }) => valueReference?.reference ?? '')
      .filter((reference) =>
        /^(?:Task|Bundle)\/[A-Za-z0-9.-]+$/.test(reference),
      );
    expect(providerResources.map((ref) => ref.split('/')[0])).to.have.members([
      'Task',
      'Bundle',
    ]);
    cy.task('trackTestData', { providerResources });
  });
}

Then(
  'the clinician Inbox shows the approved authorization number for the test patient',
  () => {
    cy.get<string>('@priorAuthNumber').then((reference) => {
      cy.contains(
        'li.inbox__item',
        `Prior authorization approved, auth #${reference}`,
        {
          timeout: 90_000,
        },
      )
        .find('a.inbox__patient')
        .should('have.attr', 'href', `/patients/${ctx.ids['patient']}`);
    });
    registerPriorAuthArtifacts(ctx.ids['patient']);
    cy.get('@priorAuthConsoleErrors').should('not.have.been.called');
    cy.get<number>('@pasWebhookCountBeforeApproval').then((before) => {
      decisionWebhookCount().should('be.greaterThan', before);
    });
  },
);
