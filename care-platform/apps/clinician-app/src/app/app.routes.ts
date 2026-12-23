import { Route } from '@angular/router';
import { authGuard, guestGuard, roleGuard } from '@care-platform/auth';

export const appRoutes: Route[] = [
  {
    path: '',
    redirectTo: 'today',
    pathMatch: 'full',
  },
  {
    path: 'today',
    canActivate: [authGuard, roleGuard('ADMIN', 'CLINICIAN', 'FRONT_DESK')],
    loadComponent: () =>
      import('./features/today/today.component').then((m) => m.TodayComponent),
  },
  {
    path: 'login',
    canActivate: [guestGuard],
    loadComponent: () =>
      import('./features/login/login.component').then((m) => m.LoginComponent),
  },
  {
    path: 'patients',
    canActivate: [authGuard, roleGuard('ADMIN', 'CLINICIAN', 'FRONT_DESK')],
    loadComponent: () =>
      import(
        './features/patients/patient-roster/patient-roster.component'
      ).then((m) => m.PatientRosterComponent),
  },
  {
    path: 'patients/:id',
    canActivate: [authGuard, roleGuard('ADMIN', 'CLINICIAN')],
    loadComponent: () =>
      import('./features/dashboard/dashboard.component').then(
        (m) => m.DashboardComponent,
      ),
  },
  {
    path: 'schedule',
    canActivate: [authGuard, roleGuard('ADMIN', 'CLINICIAN', 'FRONT_DESK')],
    loadComponent: () =>
      import('./features/schedule/schedule.component').then(
        (m) => m.ScheduleComponent,
      ),
  },
  {
    path: 'orders',
    canActivate: [authGuard, roleGuard('ADMIN', 'CLINICIAN')],
    loadComponent: () =>
      import('./features/orders/orders.component').then(
        (m) => m.OrdersComponent,
      ),
  },
  {
    path: 'inbox',
    canActivate: [authGuard, roleGuard('ADMIN', 'CLINICIAN')],
    loadComponent: () =>
      import('./features/inbox/inbox.component').then((m) => m.InboxComponent),
  },
  {
    path: 'provider-import',
    canActivate: [authGuard, roleGuard('ADMIN')],
    loadComponent: () =>
      import('./features/provider-import/provider-import.component').then(
        (m) => m.CpProviderImportComponent,
      ),
  },
];
