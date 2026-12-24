import { type DataTable, Given } from '@cucumber/cucumber';
import { apiClient } from '../support/api-client';
import {
  messageIdentifier,
  SeedMessageRow,
  seedMessage,
} from '../support/messages';
import { SeedWorld } from '../support/world';

Given(
  /^patient "([^"]*)" has an? (open|resolved) conversation about "([^"]*)":$/,
  async function (
    this: SeedWorld,
    patientId: string,
    status: string,
    topic: string,
    table: DataTable,
  ) {
    const { name } = await apiClient.getProviderPatient(patientId);
    const patient = {
      id: patientId,
      name: [...(name?.[0]?.given ?? []), name?.[0]?.family].join(' '),
    };
    let firstMessageId: string | null = null;
    for (const row of table.hashes() as unknown as SeedMessageRow[]) {
      const { id } = await apiClient.upsertProviderByIdentifier(
        seedMessage({ patient, topic, status }, row, firstMessageId),
        messageIdentifier(row.ref),
      );
      firstMessageId ??= id;
    }
    this.log(`Seeded conversation "${topic}" for ${patientId}`);
  },
);
