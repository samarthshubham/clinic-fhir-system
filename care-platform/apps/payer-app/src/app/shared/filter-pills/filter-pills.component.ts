import {
  ChangeDetectionStrategy,
  Component,
  input,
  output,
} from '@angular/core';
import { MatButtonModule } from '@angular/material/button';

export interface FilterPill<T extends string> {
  value: T;
  label: string;
  ariaLabel?: string;
}

@Component({
  selector: 'cp-filter-pills',
  imports: [MatButtonModule],
  template: `
    @for (pill of pills(); track pill.value) {
      <button
        mat-stroked-button
        type="button"
        class="cp-filter-pills__pill"
        [class.cp-filter-pills__pill--active]="pill.value === selected()"
        [attr.aria-pressed]="pill.value === selected()"
        [attr.aria-label]="pill.ariaLabel ?? null"
        (click)="choose.emit(pill.value)"
      >
        {{ pill.label }}
      </button>
    }
  `,
  styleUrl: './filter-pills.component.scss',
  host: { role: 'group' },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class FilterPillsComponent<T extends string> {
  readonly pills = input.required<readonly FilterPill<T>[]>();
  readonly selected = input.required<T>();
  readonly choose = output<T>();
}
