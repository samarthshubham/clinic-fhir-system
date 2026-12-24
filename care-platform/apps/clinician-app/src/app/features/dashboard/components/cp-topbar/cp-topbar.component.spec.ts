import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { CpTopbarComponent } from './cp-topbar.component';
import { ThemeService } from '@core/theme.service';
import { ToastService } from '@core/toast.service';
import { AlertService } from '@core/alert.service';
import { MessageService } from '@core/message.service';
import { AlertPage } from '@core/alert.models';
import { BehaviorSubject, Subject } from 'rxjs';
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

describe('CpTopbarComponent', () => {
  let auth: ReturnType<typeof fakeAuth>;
  let activeAlerts: BehaviorSubject<AlertPage | null>;
  let newAlertCount: Subject<number>;
  let unreadCount: BehaviorSubject<number>;

  beforeEach(async () => {
    localStorage.clear();
    auth = fakeAuth('CLINICIAN');
    activeAlerts = new BehaviorSubject<AlertPage | null>(null);
    newAlertCount = new Subject<number>();
    unreadCount = new BehaviorSubject(0);
    await TestBed.configureTestingModule({
      imports: [CpTopbarComponent],
      providers: [
        provideRouter([]),
        { provide: AuthService, useValue: auth },
        {
          provide: MessageService,
          useValue: { unreadCount$: unreadCount },
        },
        {
          provide: AlertService,
          useValue: {
            activeAlerts$: activeAlerts,
            newAlertCount$: newAlertCount,
          },
        },
      ],
    }).compileComponents();
  });

  it('should list Today, Patients, Schedule, Orders and Inbox in order', async () => {
    const fixture = TestBed.createComponent(CpTopbarComponent);
    await fixture.whenStable();

    const links = Array.from(
      fixture.nativeElement.querySelectorAll('nav a'),
    ) as HTMLAnchorElement[];

    expect(links.map((link) => link.getAttribute('href'))).toEqual([
      '/today',
      '/patients',
      '/schedule',
      '/orders',
      '/inbox',
    ]);
  });

  it('should link to the patient roster', async () => {
    const fixture = TestBed.createComponent(CpTopbarComponent);
    await fixture.whenStable();

    const link = fixture.nativeElement.querySelector('a[href="/patients"]');
    expect(link.textContent.trim()).toBe('Patients');
  });

  it('should toggle the theme and update the toggle button', async () => {
    const fixture = TestBed.createComponent(CpTopbarComponent);
    const theme = TestBed.inject(ThemeService);
    await fixture.whenStable();
    const button: HTMLButtonElement = fixture.nativeElement.querySelector(
      '.cp-topbar__iconbtn',
    );
    expect(button.getAttribute('aria-label')).toBe('Switch to dark mode');
    expect(button.textContent?.trim()).toBe('dark_mode');

    button.click();
    await fixture.whenStable();

    expect(theme.isDark()).toBe(true);
    expect(button.getAttribute('aria-label')).toBe('Switch to light mode');
    expect(button.textContent?.trim()).toBe('light_mode');
  });

  it('should link to the schedule', async () => {
    const fixture = TestBed.createComponent(CpTopbarComponent);
    await fixture.whenStable();

    const link = fixture.nativeElement.querySelector('a[href="/schedule"]');
    expect(link.textContent.trim()).toBe('Schedule');
  });

  it('should link to the orders worklist', async () => {
    const fixture = TestBed.createComponent(CpTopbarComponent);
    await fixture.whenStable();

    const link = fixture.nativeElement.querySelector('a[href="/orders"]');
    expect(link.textContent.trim()).toBe('Orders');
  });

  it('should show the signed-in user and sign out', async () => {
    const fixture = TestBed.createComponent(CpTopbarComponent);
    await fixture.whenStable();
    const el: HTMLElement = fixture.nativeElement;

    expect(
      el.querySelector('.cp-topbar__user-avatar')?.textContent?.trim(),
    ).toBe('AP');
    expect(el.querySelector('.cp-topbar__user-name')?.textContent).toBe(
      'Anika Patel',
    );
    expect(el.querySelector('.cp-topbar__user-role')?.textContent).toBe(
      'Clinician · Internal Medicine',
    );

    (el.querySelector('[aria-label="Sign out"]') as HTMLButtonElement).click();

    expect(auth.logout).toHaveBeenCalled();
  });

  it('should hide clinical sections from the front desk', async () => {
    auth.user.set({
      username: 'frontdesk',
      name: 'Jordan Lee',
      title: null,
      practitionerId: null,
      patientId: null,
      roles: ['FRONT_DESK'],
    });
    const fixture = TestBed.createComponent(CpTopbarComponent);
    await fixture.whenStable();
    const el: HTMLElement = fixture.nativeElement;

    const links = Array.from(el.querySelectorAll('nav a')).map((link) =>
      link.getAttribute('href'),
    );

    expect(links).toEqual(['/today', '/patients', '/schedule']);
    expect(el.querySelector('a[href="/orders"]')).toBeNull();
    expect(el.querySelector('a[href="/schedule"]')?.textContent?.trim()).toBe(
      'Schedule',
    );
    expect(el.querySelector('.cp-topbar__user-role')?.textContent).toBe(
      'Front desk',
    );
  });

  it('should hide the user block when signed out', async () => {
    auth.user.set(null);
    const fixture = TestBed.createComponent(CpTopbarComponent);
    await fixture.whenStable();

    expect(fixture.nativeElement.querySelector('.cp-topbar__user')).toBeNull();
  });

  it('should link the Inbox and show the active alert count', async () => {
    activeAlerts.next({ items: [], total: 2 });
    const fixture = TestBed.createComponent(CpTopbarComponent);
    await fixture.whenStable();
    const inbox: HTMLAnchorElement =
      fixture.nativeElement.querySelector('a[href="/inbox"]');

    expect(
      inbox.querySelector('.cp-topbar__nav-badge')?.textContent?.trim(),
    ).toBe('2');
    expect(inbox.getAttribute('aria-label')).toBe('Inbox, 2 active alerts');

    activeAlerts.next({ items: [], total: 0 });
    await fixture.whenStable();

    expect(inbox.querySelector('.cp-topbar__nav-badge')).toBeNull();
    expect(inbox.getAttribute('aria-label')).toBe('Inbox');
  });

  it('should add unread messages to the Inbox badge', async () => {
    activeAlerts.next({ items: [], total: 2 });
    unreadCount.next(1);
    const fixture = TestBed.createComponent(CpTopbarComponent);
    await fixture.whenStable();
    const inbox: HTMLAnchorElement =
      fixture.nativeElement.querySelector('a[href="/inbox"]');

    expect(
      inbox.querySelector('.cp-topbar__nav-badge')?.textContent?.trim(),
    ).toBe('3');
    expect(inbox.getAttribute('aria-label')).toBe(
      'Inbox, 2 active alerts, 1 unread message',
    );

    activeAlerts.next({ items: [], total: 0 });
    unreadCount.next(4);
    await fixture.whenStable();

    expect(inbox.getAttribute('aria-label')).toBe('Inbox, 4 unread messages');
  });

  it('should hide the badge when alerts could not be loaded', async () => {
    const fixture = TestBed.createComponent(CpTopbarComponent);
    await fixture.whenStable();

    expect(
      fixture.nativeElement.querySelector('.cp-topbar__nav-badge'),
    ).toBeNull();
  });

  it('should toast when new alerts arrive', async () => {
    const show = vi.spyOn(TestBed.inject(ToastService), 'show');
    const fixture = TestBed.createComponent(CpTopbarComponent);
    await fixture.whenStable();

    newAlertCount.next(1);
    newAlertCount.next(3);

    expect(show.mock.calls.map((c) => c[0])).toEqual([
      'New high BP alert',
      '3 new high BP alerts',
    ]);
  });
});
