import { ChangeDetectionStrategy, Component } from '@angular/core';
import { MatIconModule } from '@angular/material/icon';

@Component({
  selector: 'cp-brand',
  imports: [MatIconModule],
  template: `
    <span class="app-brand__mark">
      <mat-icon aria-hidden="true">shield</mat-icon>
    </span>
    <span class="app-brand__name">Praxis</span>
    <span class="app-brand__sub">/ Health Plan</span>
  `,
  styleUrl: './brand.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class BrandComponent {}
