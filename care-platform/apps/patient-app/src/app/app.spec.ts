import { TestBed } from '@angular/core/testing';
import { computed, signal } from '@angular/core';
import { provideRouter } from '@angular/router';
import { AuthService, AuthUser } from '@care-platform/auth';
import { BehaviorSubject } from 'rxjs';
import { MessageInboxService } from '@shared/services/message-inbox.service';
import { App } from './app';

const TONY: AuthUser = {
  username: 'tony',
  name: 'Tony Stark',
  title: null,
  practitionerId: null,
  patientId: 'seed-tony-stark',
  roles: ['PATIENT'],
};

describe('App', () => {
  let user: ReturnType<typeof signal<AuthUser | null>>;
  let logout: ReturnType<typeof vi.fn>;

  let unread: BehaviorSubject<number>;

  beforeEach(async () => {
    unread = new BehaviorSubject(0);
    user = signal<AuthUser | null>(TONY);
    logout = vi.fn();
    await TestBed.configureTestingModule({
      imports: [App],
      providers: [
        provideRouter([]),
        {
          provide: MessageInboxService,
          useValue: { unreadCount$: unread },
        },
        {
          provide: AuthService,
          useValue: {
            user,
            isAuthenticated: computed(() => user() !== null),
            logout,
          },
        },
      ],
    }).compileComponents();
  });

  it('should show the signed-in patient and their initials', () => {
    const app = TestBed.createComponent(App).componentInstance;

    expect(app.patientName()).toBe('Tony Stark');
    expect(app.patientInitials()).toBe('TS');
    expect(app.showNav()).toBe(true);
  });

  it('should hide navigation and initials when signed out', () => {
    user.set(null);
    const app = TestBed.createComponent(App).componentInstance;

    expect(app.showNav()).toBe(false);
    expect(app.patientInitials()).toBe('?');
  });

  it('should sign out', () => {
    TestBed.createComponent(App).componentInstance.signOut();

    expect(logout).toHaveBeenCalled();
  });

  it('should skip to the page content from its one skip link', async () => {
    const fixture = TestBed.createComponent(App);
    await fixture.whenStable();
    const el = fixture.nativeElement as HTMLElement;
    const links = el.querySelectorAll<HTMLElement>('.cp-skip-link');
    const click = new MouseEvent('click', { cancelable: true });

    links[0].dispatchEvent(click);

    expect(links.length).toBe(1);
    expect(click.defaultPrevented).toBe(true);
    expect(document.activeElement).toBe(el.querySelector('#main-content'));
  });

  it('should dot the Messages tab while messages are unread', async () => {
    const fixture = TestBed.createComponent(App);
    await fixture.whenStable();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('.pa-nav-dot')).toBeNull();

    unread.next(2);
    await fixture.whenStable();

    expect(el.querySelectorAll('.pa-nav-dot').length).toBe(2);
    expect(el.querySelectorAll('[aria-label="Messages, unread"]').length).toBe(
      2,
    );

    unread.next(0);
    await fixture.whenStable();

    expect(el.querySelector('.pa-nav-dot')).toBeNull();
  });
});
