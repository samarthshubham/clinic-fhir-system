import { HttpClient } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  Component,
  computed,
  inject,
} from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatTooltipModule } from '@angular/material/tooltip';
import {
  NavigationEnd,
  Router,
  RouterLink,
  RouterLinkActive,
} from '@angular/router';
import { AuthService } from '@care-platform/auth';
import { ThemeService } from '@core/theme.service';
import { BrandComponent } from '@shared/brand/brand.component';
import { catchError, filter, map, of, startWith, switchMap } from 'rxjs';

@Component({
  selector: 'cp-topbar',
  imports: [
    BrandComponent,
    RouterLink,
    RouterLinkActive,
    MatButtonModule,
    MatIconModule,
    MatTooltipModule,
  ],
  templateUrl: './topbar.component.html',
  styleUrl: './topbar.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TopbarComponent {
  protected readonly auth = inject(AuthService);
  protected readonly theme = inject(ThemeService);
  private readonly http = inject(HttpClient);
  private readonly router = inject(Router);

  protected readonly navItems = [
    { path: '/queue', label: 'Queue' },
    { path: '/members', label: 'Members' },
    { path: '/directory', label: 'Directory' },
    { path: '/metrics', label: 'Metrics' },
  ];

  protected readonly pendedCount = toSignal(
    this.router.events.pipe(
      filter((event) => event instanceof NavigationEnd),
      startWith(null),
      switchMap(() =>
        this.http
          .get<{ total: number }>('/api/prior-auths', {
            params: { status: 'pended' },
          })
          .pipe(
            map(({ total }) => total),
            catchError(() => of(0)),
          ),
      ),
    ),
    { initialValue: 0 },
  );

  protected readonly initials = computed(() =>
    (this.auth.user()?.name ?? '')
      .split(/\s+/)
      .filter(Boolean)
      .slice(0, 2)
      .map((part) => part[0].toUpperCase())
      .join(''),
  );
}
