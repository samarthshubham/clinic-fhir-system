import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { AuthService, AuthUser } from '@care-platform/auth';
import { ThemeService } from '@core/theme.service';
import { TopbarComponent } from './topbar.component';

@Component({ template: '' })
class PageComponent {}

describe('TopbarComponent', () => {
  const reviewer: AuthUser = {
    username: 'reviewer',
    name: 'Dana Whitfield',
    title: 'Utilization management nurse',
    practitionerId: null,
    patientId: null,
    roles: [],
  };
  let logout: ReturnType<typeof vi.fn>;
  let toggle: ReturnType<typeof vi.fn>;
  let isDark: ReturnType<typeof signal<boolean>>;

  async function render(user: AuthUser = reviewer) {
    logout = vi.fn();
    toggle = vi.fn();
    isDark = signal(false);
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter(
          ['queue', 'members', 'directory', 'metrics'].map((path) => ({
            path,
            component: PageComponent,
          })),
        ),
        { provide: AuthService, useValue: { user: signal(user), logout } },
        { provide: ThemeService, useValue: { isDark, toggle } },
      ],
    });
    await TestBed.inject(Router).navigateByUrl('/queue');
    const fixture = TestBed.createComponent(TopbarComponent);
    await fixture.whenStable();
    const http = TestBed.inject(HttpTestingController);
    const el = fixture.nativeElement as HTMLElement;

    const answerCount = async (total: number) => {
      http
        .expectOne('/api/prior-auths?status=pended')
        .flush({ items: [], total });
      await fixture.whenStable();
    };
    return { fixture, el, http, answerCount };
  }

  const links = (el: HTMLElement) =>
    Array.from(el.querySelectorAll<HTMLAnchorElement>('nav a'));

  it('should link to Queue, Members, Directory and Metrics', async () => {
    const { el } = await render();

    expect(el.querySelector('nav')?.getAttribute('aria-label')).toBe('Main');
    expect(links(el).map((a) => a.textContent?.trim())).toEqual([
      'Queue',
      'Members',
      'Directory',
      'Metrics',
    ]);
    expect(links(el).map((a) => a.getAttribute('href'))).toEqual([
      '/queue',
      '/members',
      '/directory',
      '/metrics',
    ]);
  });

  it('should mark only the current page link', async () => {
    const { el, fixture } = await render();

    await TestBed.inject(Router).navigateByUrl('/members');
    await fixture.whenStable();

    const current = links(el).filter((a) => a.hasAttribute('aria-current'));
    expect(current.map((a) => a.getAttribute('href'))).toEqual(['/members']);
    expect(current[0].getAttribute('aria-current')).toBe('page');
    expect(current[0].classList).toContain('app-topbar__link--active');
  });

  it('should show the pended count on the Queue link', async () => {
    const { el, answerCount } = await render();

    await answerCount(2);

    expect(el.querySelector('.app-topbar__badge')?.textContent?.trim()).toBe(
      '2',
    );
    expect(links(el)[0].getAttribute('aria-label')).toBe('Queue, 2 pended');
  });

  it('should hide the pended count when nothing is pended', async () => {
    const { el, answerCount } = await render();

    await answerCount(0);

    expect(el.querySelector('.app-topbar__badge')).toBeNull();
    expect(links(el)[0].hasAttribute('aria-label')).toBe(false);
  });

  it('should refresh the pended count after navigating', async () => {
    const { el, answerCount } = await render();
    await answerCount(2);

    await TestBed.inject(Router).navigateByUrl('/metrics');
    await answerCount(1);

    expect(el.querySelector('.app-topbar__badge')?.textContent?.trim()).toBe(
      '1',
    );
  });

  it('should hide the pended count when it cannot be loaded', async () => {
    const { el, http, fixture } = await render();

    http
      .expectOne('/api/prior-auths?status=pended')
      .flush(null, { status: 503, statusText: 'Unavailable' });
    await fixture.whenStable();

    expect(el.querySelector('.app-topbar__badge')).toBeNull();
  });

  it('should show who is signed in', async () => {
    const { el } = await render();

    expect(el.querySelector('.app-topbar__avatar')?.textContent?.trim()).toBe(
      'DW',
    );
    expect(el.querySelector('.app-topbar__user')?.textContent).toContain(
      'Dana Whitfield',
    );
    expect(el.querySelector('.app-topbar__user')?.textContent).toContain(
      'Utilization management nurse',
    );
  });

  it('should leave out the title when the account has none', async () => {
    const { el } = await render({ ...reviewer, title: null });

    expect(el.querySelector('.app-topbar__user-title')).toBeNull();
  });

  it('should sign out', async () => {
    const { el } = await render();

    el.querySelector<HTMLButtonElement>(
      'button[aria-label="Sign out"]',
    )?.click();

    expect(logout).toHaveBeenCalled();
  });

  it('should toggle the theme', async () => {
    const { el, fixture } = await render();

    el.querySelector<HTMLButtonElement>(
      'button[aria-label="Switch to dark theme"]',
    )?.click();
    expect(toggle).toHaveBeenCalled();

    isDark.set(true);
    await fixture.whenStable();
    expect(
      el.querySelector('button[aria-label="Switch to light theme"]'),
    ).not.toBeNull();
  });
});
