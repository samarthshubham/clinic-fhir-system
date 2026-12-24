import { DOCUMENT } from '@angular/common';
import { Component, inject } from '@angular/core';

@Component({
  selector: 'lib-skip-link',
  template: `
    <a href="#main-content" class="cp-skip-link" (click)="skipToContent($event)"
      >Skip to main content</a
    >
  `,
})
export class SkipLinkComponent {
  private readonly document = inject(DOCUMENT);

  skipToContent(event: Event): void {
    // <base href="/"> would turn the fragment link into a reload of "/"
    event.preventDefault();
    this.document.getElementById('main-content')?.focus();
  }
}
