import { TestBed } from '@angular/core/testing';
import { AuthService } from '@care-platform/auth';
import { of } from 'rxjs';
import { ThemeService } from '@core/theme.service';
import { PatientAppService } from '@shared/services/patient-app.service';
import { PatientSelectService } from '@shared/services/patient-select.service';
import { ProfileComponent } from './profile.component';

describe(ProfileComponent.name, () => {
  it('keeps a single Sign out row that signs the patient out', async () => {
    const logout = vi.fn();
    TestBed.configureTestingModule({
      imports: [ProfileComponent],
      providers: [
        { provide: AuthService, useValue: { logout } },
        { provide: ThemeService, useValue: { isDark: () => false } },
        {
          provide: PatientAppService,
          useValue: { getDashboard: () => of(null) },
        },
        { provide: PatientSelectService, useValue: { selectedId: () => 'p1' } },
      ],
    });
    const fixture = TestBed.createComponent(ProfileComponent);
    await fixture.whenStable();
    const element: HTMLElement = fixture.nativeElement;

    expect(element.textContent?.match(/Sign out/g)).toHaveLength(1);
    expect(element.textContent).not.toContain('Coming soon');
    element.querySelector<HTMLButtonElement>('.pa-profile-action')?.click();
    expect(logout).toHaveBeenCalled();
  });
});
