import { Given, Then, When } from '@badeball/cypress-cucumber-preprocessor';
import { PASSWORDS, asStaff } from '../support/api';
import { ctx, isoDate, runId } from '../support/context';

const patientUrl = (): string => Cypress.env('patientUrl');

function inPatientApp<A extends Record<string, unknown>>(
  args: A,
  flow: (args: A & { appUrl: string }) => void,
): void {
  const withUrl = { ...args, appUrl: patientUrl() };
  if (Cypress.env('primaryApp') === 'patient') {
    flow(withUrl);
  } else {
    cy.origin(patientUrl(), { args: withUrl }, flow);
  }
}

// cy.origin callbacks are serialized and cannot capture outer variables, so each flow is self-contained.
Given(
  'the patient signs in to the patient app as {string}',
  (username: string) => {
    const args = { username, password: PASSWORDS[username] };
    inPatientApp(args, ({ username: user, password, appUrl }) => {
      cy.visit(`${appUrl}/login`);
      cy.get('input[formcontrolname="username"]').clear().type(user);
      cy.get('input[formcontrolname="password"]')
        .clear()
        .type(password, { log: false });
      cy.contains('button', 'Sign in').click();
      cy.location('pathname', { timeout: 15_000 }).should('eq', '/home');
    });
  },
);

When(
  'the patient records blood pressure {int} over {int} in the patient app',
  (systolic: number, diastolic: number) => {
    inPatientApp({ systolic, diastolic }, (reading) => {
      cy.visit(`${reading.appUrl}/vitals/record`);
      cy.get('#systolic').clear().type(String(reading.systolic));
      cy.get('#diastolic').clear().type(String(reading.diastolic));
      cy.contains('button', 'Continue').click();
      cy.contains('button', 'Continue').click();
      cy.contains('button', 'Continue').click();
      cy.contains('button', 'Save my readings').click();
      cy.contains('Saved. Great job!').should('be.visible');
    });
  },
);

Then(
  'the patient sees the blood pressure {string} on the vitals page',
  (reading: string) => {
    inPatientApp({ reading }, (expected) => {
      cy.visit(`${expected.appUrl}/vitals`);
      cy.contains('.pa-chart-latest .v', expected.reading, {
        timeout: 15_000,
      }).should('be.visible');
    });
  },
);

When(
  'the patient records an oxygen reading of {int} percent in the patient app',
  (oxygen: number) => {
    inPatientApp({ oxygen }, (reading) => {
      cy.visit(`${reading.appUrl}/vitals/record`);
      cy.contains('button', 'Continue').click();
      cy.contains('button', 'Continue').click();
      cy.get('.pa-bignum-val')
        .invoke('text')
        .then((start) => {
          for (let value = Number(start); value > reading.oxygen; value--) {
            cy.get('button[aria-label="Decrease"]').click();
          }
        });
      cy.contains('.pa-step-warn', 'short of breath').should('be.visible');
      cy.contains('button', 'Continue').click();
      cy.contains('button', 'Save my readings').click();
      cy.contains('Saved. Great job!').should('be.visible');
    });
  },
);

Then(
  'the patient sees oxygen flagged below {int} percent on the vitals and home pages',
  (minimum: number) => {
    inPatientApp({ minimum }, (expected) => {
      cy.visit(`${expected.appUrl}/vitals`);
      cy.contains('.pa-chart-legend', `Below ${expected.minimum}%`, {
        timeout: 15_000,
      }).should('be.visible');
      cy.visit(`${expected.appUrl}/home`);
      cy.contains('cp-vital-snapshot-card', 'Oxygen', {
        timeout: 15_000,
      }).should('contain.text', 'Low');
    });
  },
);

When('the patient opens the vitals page', () => {
  inPatientApp({}, ({ appUrl }) => {
    cy.visit(`${appUrl}/vitals`);
    cy.contains('.pa-header-title', 'Your vitals').should('be.visible');
  });
});

When(
  'the patient opens the vitals page on a screen {int} pixels wide',
  (width: number) => {
    cy.viewport(width, 844);
    inPatientApp({}, ({ appUrl }) => {
      cy.visit(`${appUrl}/vitals`);
    });
  },
);

Then('every vitals chart shows its last date label inside the chart', () => {
  inPatientApp({}, () => {
    cy.get('.pa-chart-svg', { timeout: 15_000 })
      .should('have.length', 4)
      .each(($chart) => {
        const chart = $chart[0].getBoundingClientRect();
        const labels = $chart[0].querySelectorAll('text');
        const last = labels[labels.length - 1];
        const label = last.getBoundingClientRect();
        const name = `${$chart.attr('aria-label')}: ${last.textContent?.trim()}`;
        expect(label.right, name).to.be.at.most(chart.right + 0.5);
      });
  });
});

Then('the patient is still on the vitals page', () => {
  inPatientApp({}, () => {
    cy.location('pathname').should('eq', '/vitals');
    cy.location('hash').should('eq', '');
  });
});

Then('the patient app greets {string}', (firstName: string) => {
  inPatientApp({ firstName }, (expected) => {
    cy.contains('.pa-page-title', expected.firstName, {
      timeout: 15_000,
    }).should('be.visible');
  });
});

When(
  'the patient enters blood pressure {int} over {int} without saving',
  (systolic: number, diastolic: number) => {
    inPatientApp({ systolic, diastolic }, (reading) => {
      cy.visit(`${reading.appUrl}/vitals/record`);
      cy.get('#systolic').clear().type(String(reading.systolic));
      cy.get('#diastolic').clear().type(String(reading.diastolic));
    });
  },
);

Then('the review step shows blood pressure {string}', (reading: string) => {
  inPatientApp({ reading }, (expected) => {
    cy.contains('button', 'Continue').click();
    cy.contains('button', 'Continue').click();
    cy.contains('button', 'Continue').click();
    cy.contains('Does this look right?').should('be.visible');
    cy.contains('.pa-confirm-row', 'Blood pressure').should(
      'contain.text',
      expected.reading,
    );
  });
});

Given(
  "the patient's chart is linked to an insured payer member with a claim and an approved authorization",
  () => {
    const memberId = `PHP-9${String(Date.now() % 10000).padStart(4, '0')}`;
    ctx.names['insurance-member'] = memberId;
    cy.task('createTestMember', {
      lastName: `E2E-insurance-${runId}`,
      birthDate: '1985-03-14',
      memberId,
    });
    asStaff('clinician', 'POST', '/api/coverages', {
      patientId: ctx.ids['patient'],
      payerId: 'praxis-health-plan',
      payerName: 'Praxis Health Plan',
      memberId,
      status: 'active',
      periodStart: isoDate(-30),
      planName: 'Praxis Gold PPO',
    })
      .its('status')
      .should('eq', 201);
    cy.task('createTestInsuranceBenefits', memberId, { timeout: 180_000 });
  },
);

function openInsurance(reference: string | null = null): void {
  cy.viewport('iphone-x');
  cy.intercept('GET', '/api/patients/*/insurance').as('insurance');
  inPatientApp({ reference }, ({ reference }) => {
    cy.window().then((window) =>
      cy.spy(window.console, 'error').as('insuranceConsoleError'),
    );
    cy.contains('button:visible', 'My insurance').click();
    cy.wait('@insurance').its('response.statusCode').should('eq', 200);
    cy.location('pathname').should('eq', '/insurance');
    if (reference) {
      cy.get('[role="region"][aria-labelledby="insurance-prior-auths"]')
        .contains('li', reference)
        .should('contain.text', 'Approved');
      cy.get('@insuranceConsoleError').should('not.have.been.called');
    }
  });
}

When('the patient opens My insurance', () => openInsurance());

Then(
  'the patient opens My insurance and sees the approved authorization for the order',
  () => {
    cy.get<string>('@priorAuthNumber').then((reference) =>
      openInsurance(reference),
    );
  },
);

Then(
  'the patient sees the linked coverage, the approved authorization, and the processed claim',
  () => {
    cy.get('[role="region"][aria-labelledby="insurance-coverage"]')
      .should('contain.text', 'Praxis Gold PPO')
      .and('contain.text', ctx.names['insurance-member'])
      .and('contain.text', 'Active')
      .and('contain.text', 'Ongoing');
    cy.get('[role="region"][aria-labelledby="insurance-prior-auths"]')
      .should('contain.text', 'Continuous glucose monitor')
      .and('contain.text', 'Approved');
    cy.get('[role="region"][aria-labelledby="insurance-claims"]')
      .should('contain.text', 'Processed')
      .and('contain.text', 'Amount billed')
      .and('contain.text', 'Plan paid');
    cy.get('@insuranceConsoleError').should('not.have.been.called');
  },
);

const MESSAGES_TAB = 'nav.pa-bottom-nav button';

When('the patient opens Messages', () => {
  cy.viewport('iphone-x');
  inPatientApp({ tab: MESSAGES_TAB }, ({ tab }) => {
    cy.window().then((window) =>
      cy.spy(window.console, 'error').as('messagesConsoleError'),
    );
    cy.contains(tab, 'Messages').click();
    cy.location('pathname').should('eq', '/messages');
  });
});

When('the patient returns to Messages', () => {
  cy.viewport('iphone-x');
  inPatientApp({}, ({ appUrl }) => {
    cy.visit(`${appUrl}/messages`);
  });
});

Then(
  'the patient sees the unread conversation {string} and a dot on the Messages tab',
  (topic: string) => {
    inPatientApp({ topic, tab: MESSAGES_TAB }, (expected) => {
      cy.contains('.pa-msg-card', expected.topic, { timeout: 15_000 })
        .find('[aria-label="Unread"]')
        .should('be.visible');
      cy.contains(expected.tab, 'Messages')
        .find('.pa-nav-dot')
        .should('be.visible');
    });
  },
);

When('the patient opens the conversation {string}', (topic: string) => {
  inPatientApp({ topic }, (expected) => {
    cy.contains('.pa-msg-card', expected.topic).click();
    cy.contains('h2', expected.topic).should('be.visible');
  });
});

Then('the conversation shows {string} from the care team', (text: string) => {
  inPatientApp({ text }, (expected) => {
    cy.contains('.app-thread__item', expected.text, { timeout: 15_000 })
      .should('be.visible')
      .and('not.have.class', 'app-thread__item--own');
  });
});

Then('the conversation shows {string} from the patient', (text: string) => {
  inPatientApp({ text }, (expected) => {
    cy.contains('.app-thread__item--own', expected.text, {
      timeout: 15_000,
    }).should('be.visible');
    cy.get('@messagesConsoleError').should('not.have.been.called');
  });
});

Then('the Messages tab has no dot after going back to the list', () => {
  inPatientApp({ tab: MESSAGES_TAB }, ({ tab }) => {
    cy.get('[aria-label="Back to messages"]').click();
    cy.get('.pa-msg-card').should('be.visible');
    cy.get('.pa-msg-card [aria-label="Unread"]').should('not.exist');
    cy.contains(tab, 'Messages').find('.pa-nav-dot').should('not.exist');
  });
});

When('the patient replies {string}', (text: string) => {
  inPatientApp({ text }, (reply) => {
    cy.get('textarea[aria-label="Write a message"]').type(reply.text);
    cy.get('button[aria-label="Send"]').click();
    cy.get('textarea[aria-label="Write a message"]').should('have.value', '');
  });
});

When('the patient starts a new message', () => {
  inPatientApp({}, () => {
    cy.get('button[aria-label="New message"]').click();
  });
});

When('the patient sends a new message without a topic or text', () => {
  inPatientApp({}, () => {
    cy.get('button[aria-label="New message"]').click();
    cy.contains('mat-dialog-container button', 'Send').click();
  });
});

Then('the patient is asked for the topic and the message', () => {
  inPatientApp({}, () => {
    cy.contains('mat-error', 'Topic is required').should('be.visible');
    cy.contains('mat-error', 'Message is required').should('be.visible');
  });
});

When(
  'the patient sends a new message {string} saying {string}',
  (topic: string, text: string) => {
    inPatientApp({ topic, text }, (message) => {
      cy.get('input[formcontrolname="topic"]').type(message.topic);
      cy.get('textarea[formcontrolname="text"]').type(message.text);
      cy.contains('mat-dialog-container button', 'Send').click();
      cy.contains('h2', message.topic, { timeout: 15_000 }).should(
        'be.visible',
      );
    });
  },
);
