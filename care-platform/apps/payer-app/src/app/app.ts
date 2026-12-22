import { Component } from '@angular/core';
import { RouterOutlet } from '@angular/router';

@Component({
  selector: 'app-root',
  imports: [RouterOutlet],
  template: `
    <a href="#main-content" class="cp-skip-link" (click)="skipToContent($event)"
      >Skip to main content</a
    >
    <router-outlet />
  `,
})
export class App {
  skipToContent(event: Event): void {
    // <base href="/"> would turn the fragment link into a reload of "/"
    event.preventDefault();
    document.getElementById('main-content')?.focus();
  }
}
