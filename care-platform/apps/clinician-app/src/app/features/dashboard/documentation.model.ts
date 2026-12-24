export interface DocumentationCoding {
  system?: string | null;
  code: string;
  display?: string | null;
}

export interface DocumentationQuantity {
  value: number | null;
  unit?: string | null;
  system?: string | null;
  code?: string | null;
}

export interface DocumentationReference {
  reference: string;
  display?: string | null;
}

export interface DocumentationAttachment {
  contentType: string | null;
  data: string | null;
  title?: string | null;
  size?: number | null;
}

export interface DocumentationValue {
  valueString?: string | null;
  valueInteger?: number | null;
  valueDecimal?: number | null;
  valueBoolean?: boolean | null;
  valueDate?: string | null;
  valueDateTime?: string | null;
  valueCoding?: DocumentationCoding | null;
  valueQuantity?: DocumentationQuantity | null;
  valueReference?: DocumentationReference | null;
  valueAttachment?: DocumentationAttachment | null;
}

export interface DocumentationAnswer {
  value: DocumentationValue;
  prefilled: boolean;
}

export interface DocumentationCondition {
  question: string;
  operator: string;
  answer: DocumentationValue;
}

export interface DocumentationOption {
  value: DocumentationValue;
  exclusive: boolean;
  xhtml: string | null;
}

export interface DocumentationContext {
  label: string | null;
  values: string[];
}

export interface DocumentationItem {
  linkId: string;
  prefix?: string | null;
  text: string | null;
  textXhtml?: string | null;
  type: string;
  required: boolean;
  repeats: boolean;
  readOnly: boolean;
  hidden?: boolean;
  calculated?: boolean;
  options: DocumentationOption[];
  enableWhen: DocumentationCondition[];
  enableBehavior: string | null;
  enabledByExpression?: boolean | null;
  mimeTypes?: string[];
  unitOptions?: DocumentationCoding[];
  referenceResources?: string[];
  lookupQuestionnaire?: string | null;
  context?: DocumentationContext[];
  answers: DocumentationAnswer[];
  items: DocumentationItem[];
}

export interface DocumentationResponse {
  serviceRequestId: string;
  questionnaireResponseId: string | null;
  questionnaire: string;
  title: string | null;
  status: string;
  signatureRequired?: boolean;
  signedAt?: string | null;
  items: DocumentationItem[];
}

export interface DocumentationRequest {
  answers: { linkId: string; values: DocumentationValue[] }[];
  signed?: boolean;
}
