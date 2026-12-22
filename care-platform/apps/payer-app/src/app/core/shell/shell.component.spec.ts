import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { computed, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { AuthService, AuthUser } from '@care-platform/auth';
import { ThemeService } from '@core/theme.service';
import { QueueComponent } from '@features/queue/queue.component';
import { ShellComponent } from './shell.component';

describe('ShellComponent', () => {
  async function render() {
    const current = signal<AuthUser | null>(null);
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([
          {
            path: '',
            component: ShellComponent,
            children: [{ path: 'queue', component: QueueComponent }],
          },
        ]),
        {
          provide: AuthService,
          useValue: {
            user: current,
            isAuthenticated: computed(() => current() !== null),
          },
        },
        { provide: ThemeService, useValue: { isDark: signal(false) } },
      ],
    });
    const harness = await RouterTestingHarness.create();
    await harness.navigateByUrl('/queue');
    return harness.routeNativeElement as HTMLElement;
  }

  it('should put the top bar above the routed page', async () => {
    const el = await render();

    expect(el.querySelector('cp-topbar + main#main-content')).not.toBeNull();
    expect(el.querySelector('main#main-content cp-queue')).not.toBeNull();
    expect(el.querySelector('main')?.getAttribute('tabindex')).toBe('-1');
  });
});
