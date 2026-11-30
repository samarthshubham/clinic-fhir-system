import {
  ChangeDetectionStrategy,
  Component,
  input,
  model,
} from '@angular/core';
import { MatCheckboxModule } from '@angular/material/checkbox';

export interface DocumentSelection {
  kind: 'NOTE' | 'REPORT';
  id: string;
}

export interface DocumentChoice extends DocumentSelection {
  title: string;
}

@Component({
  selector: 'cp-document-picker',
  imports: [MatCheckboxModule],
  templateUrl: './cp-document-picker.component.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CpDocumentPickerComponent {
  readonly choices = input<DocumentChoice[] | null>();
  readonly disabled = input(false);
  readonly selected = model<DocumentSelection[]>([]);

  protected isSelected(choice: DocumentChoice): boolean {
    return this.selected().some((item) => this.sameRecord(item, choice));
  }

  protected toggle(choice: DocumentChoice, checked: boolean): void {
    this.selected.update((current) =>
      checked
        ? [...current, { kind: choice.kind, id: choice.id }]
        : current.filter((item) => !this.sameRecord(item, choice)),
    );
  }

  private sameRecord(a: DocumentSelection, b: DocumentSelection): boolean {
    return a.id === b.id && a.kind === b.kind;
  }
}
