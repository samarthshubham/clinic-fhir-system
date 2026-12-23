import { FormArray, FormControl, FormGroup } from '@angular/forms';
import {
  DocumentationCondition,
  DocumentationItem,
  DocumentationRequest,
  DocumentationResponse,
  DocumentationValue,
} from './documentation.model';

export type FieldValue = string | number | boolean | DocumentationValue | null;
export type AnswerControl = FormControl<FieldValue>;

type QuestionError = 'required' | 'format' | 'exclusive' | 'file';

export const SIGNATURE_KEY = '$signature';
export const MAX_ATTACHMENT_BYTES = 1024 * 1024;

export function fieldValue(value: DocumentationValue): FieldValue {
  return (
    (value.valueCoding ||
    value.valueQuantity ||
    value.valueReference ||
    value.valueAttachment
      ? value
      : null) ??
    value.valueString ??
    value.valueInteger ??
    value.valueDecimal ??
    value.valueBoolean ??
    value.valueDate ??
    value.valueDateTime ??
    null
  );
}

export function displayAnswer(value: FieldValue): string {
  if (value === null) return '';
  if (typeof value === 'boolean') return value ? 'Yes' : 'No';
  if (typeof value === 'object') {
    if (value.valueQuantity) {
      const { value: amount, unit, code } = value.valueQuantity;
      return amount == null
        ? ''
        : [amount, unit || code].filter(Boolean).join(' ');
    }
    if (value.valueReference) {
      return value.valueReference.display || value.valueReference.reference;
    }
    if (value.valueAttachment) {
      return value.valueAttachment.title || 'Attached file';
    }
    return value.valueCoding?.display || value.valueCoding?.code || '';
  }
  return String(value);
}

function sameAnswer(actual: FieldValue, expected: FieldValue): boolean {
  if (
    actual &&
    typeof actual === 'object' &&
    expected &&
    typeof expected === 'object'
  ) {
    if (actual.valueReference || expected.valueReference) {
      return (
        actual.valueReference?.reference === expected.valueReference?.reference
      );
    }
    if (actual.valueQuantity || expected.valueQuantity) {
      return (
        actual.valueQuantity?.value === expected.valueQuantity?.value &&
        (actual.valueQuantity?.code ?? null) ===
          (expected.valueQuantity?.code ?? null)
      );
    }
    if (actual.valueAttachment || expected.valueAttachment) {
      return actual.valueAttachment?.data === expected.valueAttachment?.data;
    }
    const a = actual.valueCoding;
    const b = expected.valueCoding;
    return (
      !!a &&
      !!b &&
      (a.system ?? null) === (b.system ?? null) &&
      a.code === b.code
    );
  }
  return actual === expected;
}

function answerValue(
  item: DocumentationItem,
  value: FieldValue,
): DocumentationValue | null {
  if (value == null || (typeof value === 'string' && !value.trim()))
    return null;
  switch (item.type) {
    case 'boolean':
      return typeof value === 'boolean' ? { valueBoolean: value } : null;
    case 'integer':
      return typeof value === 'number' &&
        Number.isInteger(value) &&
        value >= -2147483648 &&
        value <= 2147483647
        ? { valueInteger: value }
        : null;
    case 'decimal':
      return typeof value === 'number' && Number.isFinite(value)
        ? { valueDecimal: value }
        : null;
    case 'date':
      return typeof value === 'string' && isFhirDate(value)
        ? { valueDate: value }
        : null;
    case 'dateTime':
      return typeof value === 'string' ? { valueDateTime: value } : null;
    case 'choice':
      if (typeof value !== 'object') return null;
      if (value.valueReference) return { valueReference: value.valueReference };
      return value.valueCoding ? { valueCoding: value.valueCoding } : null;
    case 'open-choice':
      return typeof value === 'object'
        ? answerValue({ ...item, type: 'choice' }, value)
        : answerValue({ ...item, type: 'string' }, value);
    case 'string':
    case 'text':
      return typeof value === 'string' ? { valueString: value } : null;
    case 'quantity': {
      const quantity = typeof value === 'object' ? value.valueQuantity : null;
      if (!quantity || quantity.value == null) return null;
      return Number.isFinite(quantity.value) &&
        (!(item.unitOptions ?? []).length || !!quantity.code)
        ? { valueQuantity: quantity }
        : null;
    }
    case 'reference':
      return typeof value === 'object' && value.valueReference
        ? { valueReference: value.valueReference }
        : null;
    case 'attachment':
      return typeof value === 'object' && value.valueAttachment
        ? { valueAttachment: value.valueAttachment }
        : null;
    default:
      return null;
  }
}

function isEmptyQuantity(value: FieldValue): boolean {
  return (
    !!value &&
    typeof value === 'object' &&
    !!value.valueQuantity &&
    value.valueQuantity.value == null
  );
}

function isFhirDate(value: string): boolean {
  if (
    !/^\d{4}(-(0[1-9]|1[0-2])(-(0[1-9]|[12]\d|3[01]))?)?$/.test(value) ||
    value.startsWith('0000')
  ) {
    return false;
  }
  if (value.length < 10) return true;
  const date = new Date(value + 'T00:00:00Z');
  return (
    Number.isFinite(date.getTime()) && date.toISOString().slice(0, 10) === value
  );
}

function conditionMet(
  condition: DocumentationCondition,
  values: DocumentationValue[],
): boolean {
  const expected = fieldValue(condition.answer ?? {});
  if (condition.operator === 'exists') return expected === values.length > 0;
  if (condition.operator === '!=') {
    return values.every((value) => !sameAnswer(fieldValue(value), expected));
  }
  return values.some((value) => {
    const actual = fieldValue(value);
    if (condition.operator === '=') return sameAnswer(actual, expected);
    if (typeof actual !== 'number' && typeof actual !== 'string') return false;
    if (typeof expected !== 'number' && typeof expected !== 'string')
      return false;
    switch (condition.operator) {
      case '>':
        return actual > expected;
      case '>=':
        return actual >= expected;
      case '<':
        return actual < expected;
      case '<=':
        return actual <= expected;
      default:
        return false;
    }
  });
}

function hasAnswers(item: DocumentationItem): boolean {
  return [
    'boolean',
    'integer',
    'decimal',
    'date',
    'dateTime',
    'choice',
    'open-choice',
    'string',
    'text',
    'quantity',
    'reference',
    'attachment',
  ].includes(item.type);
}

function flatten(items: DocumentationItem[]): DocumentationItem[] {
  return items.flatMap((item) => [item, ...flatten(item.items ?? [])]);
}

export class DocumentationForm {
  private readonly answers = new FormArray<FormArray<AnswerControl>>([]);
  readonly signature = new FormControl(false, { nonNullable: true });
  readonly form = new FormGroup({
    answers: this.answers,
    signature: this.signature,
  });
  private readonly fields = new Map<string, FormArray<AnswerControl>>();
  private readonly questions = new Map<string, DocumentationItem>();

  constructor(readonly response: DocumentationResponse) {
    this.addQuestions(response.items ?? []);
  }

  get completed(): boolean {
    return this.response.status === 'completed';
  }

  get signatureRequired(): boolean {
    return !!this.response.signatureRequired;
  }

  /** Whether the form has expressions that change with its answers. */
  get live(): boolean {
    return flatten(this.response.items ?? []).some(
      (item) => item.calculated || item.enabledByExpression != null,
    );
  }

  controls(item: DocumentationItem): AnswerControl[] {
    return this.fields.get(item.linkId)?.controls ?? [];
  }

  addAnswer(item: DocumentationItem): void {
    this.fields.get(item.linkId)?.push(new FormControl<FieldValue>(null));
  }

  removeAnswer(item: DocumentationItem, index: number): void {
    this.fields.get(item.linkId)?.removeAt(index);
    if (!this.controls(item).length) this.addAnswer(item);
  }

  prefilled(item: DocumentationItem, value: FieldValue): boolean {
    return (item.answers ?? []).some(
      (answer) =>
        answer.prefilled && sameAnswer(fieldValue(answer.value), value),
    );
  }

  compareOptions = sameAnswer;

  /**
   * The form state for the current answers. `live` is the server's evaluation of the form's
   * expressions for recent answers; without it the values sent with the form are used.
   */
  evaluate(
    complete = false,
    live: DocumentationResponse | null = null,
  ): {
    enabled: Set<string>;
    errors: Map<string, QuestionError>;
    calculated: Map<string, FieldValue[]>;
    request: DocumentationRequest;
  } {
    const liveItems = new Map(
      flatten(live?.items ?? []).map((item) => [item.linkId, item]),
    );
    const values = new Map<string, DocumentationValue[]>();
    const malformed = new Map<string, QuestionError>();
    for (const [id, item] of this.questions) {
      const answers: DocumentationValue[] = [];
      for (const { value } of this.controls(item)) {
        const wireValue = answerValue(item, value);
        if (wireValue) answers.push(wireValue);
        else if (
          value !== null &&
          !isEmptyQuantity(value) &&
          (typeof value !== 'string' || value.trim())
        )
          malformed.set(id, 'format');
      }
      if (answers.some((answer) => this.oversized(answer)))
        malformed.set(id, 'file');
      if (answers.length > 1 && answers.some((a) => this.exclusive(item, a)))
        malformed.set(id, 'exclusive');
      values.set(id, answers);
    }

    const enabled = new Set<string>();
    const collectEnabled = (items: DocumentationItem[]) => {
      for (const item of items) {
        const conditions = item.enableWhen ?? [];
        const matches = (condition: DocumentationCondition) =>
          conditionMet(condition, values.get(condition.question) ?? []);
        const byExpression =
          liveItems.get(item.linkId)?.enabledByExpression ??
          item.enabledByExpression;
        const visible =
          byExpression !== false &&
          (!conditions.length ||
            (item.enableBehavior === 'any'
              ? conditions.some(matches)
              : conditions.every(matches)));
        if (visible) {
          enabled.add(item.linkId);
          collectEnabled(item.items ?? []);
        } else {
          clearHidden(item);
        }
      }
    };
    const clearHidden = (item: DocumentationItem) => {
      values.delete(item.linkId);
      (item.items ?? []).forEach(clearHidden);
    };
    collectEnabled(this.response.items ?? []);

    const calculated = new Map<string, FieldValue[]>();
    for (const item of flatten(this.response.items ?? [])) {
      if (item.calculated) {
        const source = liveItems.get(item.linkId) ?? item;
        calculated.set(
          item.linkId,
          (source.answers ?? []).map((answer) => fieldValue(answer.value)),
        );
      }
    }

    const errors = new Map<string, QuestionError>();
    const answers: DocumentationRequest['answers'] = [];
    for (const [id, item] of this.questions) {
      const current = values.get(id);
      if (!current) continue;
      const malformation = malformed.get(id);
      if (malformation) errors.set(id, malformation);
      else if (complete && item.required && !current.length)
        errors.set(id, 'required');
      if (!item.readOnly) answers.push({ linkId: id, values: current });
    }
    const request: DocumentationRequest = { answers };
    if (complete && this.signatureRequired) {
      if (this.signature.value) request.signed = true;
      else errors.set(SIGNATURE_KEY, 'required');
    }
    return { enabled, errors, calculated, request };
  }

  private exclusive(item: DocumentationItem, value: DocumentationValue) {
    return (item.options ?? []).some(
      (option) =>
        option.exclusive &&
        sameAnswer(fieldValue(option.value), fieldValue(value)),
    );
  }

  private oversized(value: DocumentationValue): boolean {
    const data = value.valueAttachment?.data;
    return !!data && Math.floor((data.length * 3) / 4) > MAX_ATTACHMENT_BYTES;
  }

  private addQuestions(items: DocumentationItem[]): void {
    for (const item of items) {
      if (hasAnswers(item)) {
        this.questions.set(item.linkId, item);
        const values = (item.answers ?? []).map((answer) =>
          fieldValue(answer.value),
        );
        const controls = new FormArray(
          (values.length ? values : [null]).map(
            (value) => new FormControl(value),
          ),
        );
        this.fields.set(item.linkId, controls);
        this.answers.push(controls);
      }
      this.addQuestions(item.items ?? []);
    }
  }
}
