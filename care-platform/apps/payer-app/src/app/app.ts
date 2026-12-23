import { Component } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { SkipLinkComponent } from '@care-platform/auth';

@Component({
  selector: 'app-root',
  imports: [RouterOutlet, SkipLinkComponent],
  template: `
    <lib-skip-link />
    <router-outlet />
  `,
})
export class App {}
