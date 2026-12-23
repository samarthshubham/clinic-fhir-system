import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { App } from './app';
import { computed, signal } from '@angular/core';
import { AuthService, AuthUser, Role } from '@care-platform/auth';

function fakeAuth(...roles: Role[]) {
  const user = signal<AuthUser | null>(
    roles.length
      ? {
          username: 'clinician',
          name: 'Anika Patel',
          title: 'Internal Medicine',
          practitionerId: 'user-clinician',
          patientId: null,
          roles,
        }
      : null,
  );
  return {
    user,
    isAuthenticated: computed(() => user() !== null),
    hasRole: (...wanted: Role[]) =>
      wanted.some((role) => user()?.roles.includes(role) ?? false),
    logout: vi.fn(),
  };
}

describe('App', () => {
  async function render(auth: ReturnType<typeof fakeAuth>) {
    await TestBed.configureTestingModule({
      imports: [App],
      providers: [
        provideRouter([]),
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: AuthService, useValue: auth },
      ],
    }).compileComponents();
    const fixture = TestBed.createComponent(App);
    await fixture.whenStable();
    return fixture.nativeElement as HTMLElement;
  }

  it('should show the top bar once signed in', async () => {
    const el = await render(fakeAuth('CLINICIAN'));

    expect(el.querySelector('cp-topbar')).not.toBeNull();
  });

  it('should hide the top bar while signed out', async () => {
    const el = await render(fakeAuth());

    expect(el.querySelector('cp-topbar')).toBeNull();
  });

  it('should skip to the page content from its one skip link', async () => {
    const el = await render(fakeAuth('CLINICIAN'));
    const links = el.querySelectorAll<HTMLElement>('.cp-skip-link');
    const click = new MouseEvent('click', { cancelable: true });

    links[0].dispatchEvent(click);

    expect(links.length).toBe(1);
    expect(click.defaultPrevented).toBe(true);
    expect(document.activeElement).toBe(el.querySelector('#main-content'));
  });
});
