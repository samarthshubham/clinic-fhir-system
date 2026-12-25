import { DataTable, Given, Then } from '@cucumber/cucumber';
import { readFileSync } from 'node:fs';
import { apiClient, FhirResource } from '../support/api-client';
import { repoPath } from '../support/repo-paths';
import { SeedWorld } from '../support/world';

Given(
  'the payer HAPI has these Plan-Net fixtures:',
  { timeout: 60_000 },
  async function (this: SeedWorld, dataTable: DataTable) {
    const payerId = this.payerOrganizationId;
    if (!payerId) throw new Error('No payerOrganizationId');

    const resources: FhirResource[] = [];
    for (const { file } of dataTable.hashes()) {
      const resource = JSON.parse(
        readFileSync(repoPath('fixtures/davinci/plan-net', file), 'utf8'),
        (key, value: unknown) =>
          key === 'reference' && value === 'Organization/praxis-health-plan'
            ? `Organization/${payerId}`
            : value,
      ) as FhirResource;
      if (resource['id'] === 'praxis-health-plan') {
        resource['id'] = payerId;
      }
      if (resource.resourceType === 'InsurancePlan') {
        const plan = await apiClient.findInsurancePlan(
          String(resource['name']),
        );
        resource['id'] = plan.id;
        resource['period'] = plan.period;
      }
      // The transaction must be indexed by it, so it cannot be part of it.
      if (resource.resourceType === 'SearchParameter') {
        await apiClient.putPayerResource(resource);
      } else {
        resources.push(resource);
      }
      this.log(`${resource.resourceType}/${String(resource['id'])} (${file})`);
    }
    await apiClient.putPayerTransaction(resources);
  },
);

Then(
  'the public directory has these search matches:',
  async function (this: SeedWorld, dataTable: DataTable) {
    for (const { type, query, id } of dataTable.hashes()) {
      const matches = await apiClient.publicFhirIds(type, query);
      if (!matches.includes(id)) {
        throw new Error(`${type}?${query} did not return ${id}`);
      }
      this.log(`${type}/${id} is in the public directory`);
    }
  },
);

Then(
  'the public directory returns these insurance plans:',
  async function (this: SeedWorld, dataTable: DataTable) {
    for (const { query, plan } of dataTable.hashes()) {
      const { id } = await apiClient.findInsurancePlan(plan);
      const matches = await apiClient.publicFhirIds('InsurancePlan', query);
      if (!matches.includes(id)) {
        throw new Error(`InsurancePlan?${query} did not return ${plan}`);
      }
      this.log(`InsurancePlan/${id} (${plan}) is in the public directory`);
    }
  },
);
