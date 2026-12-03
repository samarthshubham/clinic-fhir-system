import { Given } from '@cucumber/cucumber';
import { readFileSync } from 'node:fs';
import { apiClient } from '../support/api-client';
import { remapClaimHistory } from '../support/claim-history';
import { repoPath } from '../support/repo-paths';
import { SeedWorld } from '../support/world';

Given(
  'claim history source {string} is loaded for payer member {string} {int} days after enrollment',
  { timeout: 60_000 },
  async function (
    this: SeedWorld,
    source: string,
    memberId: string,
    days: number,
  ) {
    const bundle = JSON.parse(
      readFileSync(
        repoPath('clinic-api/seed-data/claims-history', source),
        'utf8',
      ),
    ) as Parameters<typeof remapClaimHistory>[0];
    const coverage = await apiClient.findClaimHistoryCoverage(memberId);
    const eob = remapClaimHistory(bundle, coverage, days);
    const { id } = await apiClient.ensurePayerResource(eob, eob.identifier[0]);
    this.log(`${memberId} has ExplanationOfBenefit/${id}`);
  },
);
