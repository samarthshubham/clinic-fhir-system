import { TrendsApiResponse } from '../models/patient-app.models';

export const DEFAULT_SPO2_MIN = 95;

export function spo2Min(trends: TrendsApiResponse | null): number {
  return trends?.series?.spo2?.referenceRange?.min ?? DEFAULT_SPO2_MIN;
}
