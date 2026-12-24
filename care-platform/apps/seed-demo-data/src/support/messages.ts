import { FhirIdentifier, FhirResource, SEED_CLINIC } from './api-client';
import { daysAfter, localDay } from './date-helpers';

const MESSAGE_IDENTIFIER_SYSTEM =
  'http://praxis.clinic/fhir/identifier/inbox-message';
const CARE_TEAM_SENDER = {
  reference: 'Practitioner/user-clinician',
  display: 'Anika Patel',
};

export interface SeedMessageRow {
  ref: string;
  from: string;
  daysAgo: string;
  sent: string;
  read: string;
  text: string;
}

export interface SeedConversation {
  patient: { id: string; name: string };
  topic: string;
  status: string;
}

export const messageIdentifier = (ref: string): FhirIdentifier => ({
  system: MESSAGE_IDENTIFIER_SYSTEM,
  value: ref,
});

const instantAt = (daysAgo: string, clockTime: string): string =>
  new Date(
    `${daysAfter(localDay(), -Number(daysAgo))}T${clockTime}:00`,
  ).toISOString();

export function seedMessage(
  conversation: SeedConversation,
  row: SeedMessageRow,
  firstMessageId: string | null,
): FhirResource {
  const { patient, topic, status } = conversation;
  if (row.from !== 'patient' && row.from !== 'clinician') {
    throw new Error(`Unknown message sender ${row.from}`);
  }
  const subject = {
    reference: `Patient/${patient.id}`,
    display: patient.name,
  };
  const fromPatient = row.from === 'patient';
  return {
    resourceType: 'Communication',
    identifier: [messageIdentifier(row.ref)],
    status: 'completed',
    category: [
      {
        coding: [
          {
            system: 'http://praxis.clinic/fhir/CodeSystem/message-category',
            code: 'patient-message',
          },
        ],
      },
    ],
    subject,
    sender: fromPatient ? subject : CARE_TEAM_SENDER,
    recipient: [
      fromPatient ? { reference: `Organization/${SEED_CLINIC.id}` } : subject,
    ],
    sent: instantAt(row.daysAgo, row.sent),
    ...(row.read && { received: instantAt(row.daysAgo, row.read) }),
    payload: [{ contentString: row.text }],
    ...(firstMessageId
      ? { inResponseTo: [{ reference: `Communication/${firstMessageId}` }] }
      : {
          topic: { text: topic },
          extension: [
            {
              url: 'http://praxis.clinic/fhir/extension/thread-status',
              valueCode: status,
            },
          ],
        }),
  };
}
