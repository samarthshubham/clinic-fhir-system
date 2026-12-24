import { describe, expect, it } from 'vitest';
import { daysAfter, localDay } from '../src/support/date-helpers';
import {
  messageIdentifier,
  SeedMessageRow,
  seedMessage,
} from '../src/support/messages';

const conversation = {
  patient: { id: 'seed-priya-nair', name: 'Priya Nair' },
  topic: 'Allergy question',
  status: 'resolved',
};

const row: SeedMessageRow = {
  ref: 'PXM-1',
  from: 'patient',
  daysAgo: '2',
  sent: '09:14',
  read: '',
  text: 'Hello',
};

const at = (clockTime: string) =>
  new Date(`${daysAfter(localDay(), -2)}T${clockTime}:00`).toISOString();

describe('seedMessage', () => {
  it('writes the first patient message with its topic and status', () => {
    const message = seedMessage(conversation, row, null);

    expect(message).toMatchObject({
      resourceType: 'Communication',
      identifier: [messageIdentifier('PXM-1')],
      status: 'completed',
      subject: { reference: 'Patient/seed-priya-nair', display: 'Priya Nair' },
      sender: { reference: 'Patient/seed-priya-nair', display: 'Priya Nair' },
      recipient: [{ reference: 'Organization/seed-default-org' }],
      topic: { text: 'Allergy question' },
      extension: [
        {
          url: 'http://praxis.clinic/fhir/extension/thread-status',
          valueCode: 'resolved',
        },
      ],
      sent: at('09:14'),
      payload: [{ contentString: 'Hello' }],
    });
    expect(message).not.toHaveProperty('received');
    expect(message).not.toHaveProperty('inResponseTo');
  });

  it('writes a care team reply to the first message with its read time', () => {
    const reply = seedMessage(
      conversation,
      { ...row, from: 'clinician', read: '10:00' },
      '41',
    );

    expect(reply).toMatchObject({
      sender: {
        reference: 'Practitioner/user-clinician',
        display: 'Anika Patel',
      },
      recipient: [{ reference: 'Patient/seed-priya-nair' }],
      inResponseTo: [{ reference: 'Communication/41' }],
      received: at('10:00'),
    });
    expect(reply).not.toHaveProperty('topic');
    expect(reply).not.toHaveProperty('extension');
  });

  it('rejects an unknown sender', () => {
    expect(() =>
      seedMessage(conversation, { ...row, from: 'nurse' }, null),
    ).toThrow('Unknown message sender nurse');
  });
});
