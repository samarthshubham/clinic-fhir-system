# @care-platform/auth

Shared JWT login for the Angular apps: `AuthService` (login, refresh, logout, current user and roles), `authInterceptor` (adds the bearer token and refreshes once on 401), and `authGuard` / `guestGuard` / `roleGuard`.

It also holds `<lib-skip-link />`, the "Skip to main content" link the clinician and patient apps render in their root components. The target is the element with `id="main-content"` and `tabindex="-1"`.

Each app configures its own paths and storage key:

```ts
provideAuth({ loginPath: '/login', homePath: '/patients', refreshTokenKey: 'praxis.refreshToken' })
```

Run the tests with `npx nx test auth --coverage --watch=false`.
