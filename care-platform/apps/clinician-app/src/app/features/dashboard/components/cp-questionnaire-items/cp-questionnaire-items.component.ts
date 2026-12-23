import { NgTemplateOutlet } from '@angular/common';
import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { ReactiveFormsModule } from '@angular/forms';
import { MatAutocompleteModule } from '@angular/material/autocomplete';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import {
  AnswerControl,
  DocumentationForm,
  displayAnswer,
  fieldValue,
} from '@features/dashboard/documentation-form';
import { DocumentationItem } from '@features/dashboard/documentation.model';

@Component({
  selector: 'cp-questionnaire-items',
  imports: [
    NgTemplateOutlet,
    ReactiveFormsModule,
    MatAutocompleteModule,
    MatButtonModule,
    MatFormFieldModule,
    MatInputModule,
    MatSelectModule,
  ],
  templateUrl: './cp-questionnaire-items.component.html',
  styleUrl: './cp-questionnaire-items.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CpQuestionnaireItemsComponent {
  readonly model = input.required<DocumentationForm>();
  readonly evaluation =
    input.required<ReturnType<DocumentationForm['evaluate']>>();
  readonly formId = input.required<string>();
  readonly locked = input(false);

  protected readonly displayAnswer = displayAnswer;
  protected readonly fieldValue = fieldValue;
  protected readonly errorText: Record<string, string> = {
    required: 'An answer is required.',
    format: 'Enter a valid answer.',
    exclusive: 'This answer cannot be combined with the others.',
    file: 'Choose a file of at most 1 MB.',
  };

  /** The rendering XHTML without its namespace declaration, which HTML does not use. */
  protected markup(xhtml: string): string {
    return xhtml.replace(/\sxmlns="[^"]*"/g, '');
  }

  protected quantityValue(control: AnswerControl): number | string {
    const value = control.value;
    return typeof value === 'object' && value?.valueQuantity?.value != null
      ? value.valueQuantity.value
      : '';
  }

  protected quantityUnit(control: AnswerControl): string | null {
    const value = control.value;
    return typeof value === 'object'
      ? (value?.valueQuantity?.code ?? null)
      : null;
  }

  protected setQuantityValue(control: AnswerControl, event: Event): void {
    const input = event.target as HTMLInputElement;
    const current = typeof control.value === 'object' ? control.value : null;
    control.setValue({
      valueQuantity: {
        ...current?.valueQuantity,
        value: input.value === '' ? null : input.valueAsNumber,
      },
    });
  }

  protected setQuantityUnit(
    control: AnswerControl,
    item: DocumentationItem,
    code: string,
  ): void {
    const unit = (item.unitOptions ?? []).find(
      (option) => option.code === code,
    );
    const current = typeof control.value === 'object' ? control.value : null;
    control.setValue({
      valueQuantity: {
        value: current?.valueQuantity?.value ?? null,
        code: unit?.code ?? null,
        system: unit?.system ?? null,
        unit: unit?.display ?? unit?.code ?? null,
      },
    });
  }

  protected chooseFile(control: AnswerControl, event: Event): void {
    const file = (event.target as HTMLInputElement).files?.[0];
    if (!file) {
      control.setValue(null);
      return;
    }
    const reader = new FileReader();
    reader.onload = () => {
      const result = String(reader.result);
      control.setValue({
        valueAttachment: {
          contentType: file.type || null,
          data: result.slice(result.indexOf(',') + 1),
          title: file.name,
          size: file.size,
        },
      });
    };
    reader.readAsDataURL(file);
  }

  protected fieldId(linkId: string): string {
    return this.formId() + '-' + encodeURIComponent(linkId);
  }
}
