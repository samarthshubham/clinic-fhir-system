import { DatePipe, TitleCasePipe } from '@angular/common';
import { HttpClient } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  Component,
  computed,
  inject,
  signal,
} from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import {
  FormControl,
  FormGroup,
  ReactiveFormsModule,
  Validators,
} from '@angular/forms';
import { MatAutocompleteModule } from '@angular/material/autocomplete';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatTableModule } from '@angular/material/table';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { AuthService } from '@care-platform/auth';
import { coverageTone } from '@features/members/member.models';
import { initials } from '@shared/initials';
import {
  Subject,
  catchError,
  exhaustMap,
  map,
  mergeMap,
  of,
  startWith,
  switchMap,
} from 'rxjs';

interface PriorAuthReview {
  claimId: string;
  authorizationReference: string | null;
  disposition: string | null;
  pended: boolean;
  canRequestDocuments: boolean;
  documentsRequested: boolean;
  lines: {
    sequence: number;
    service: string | null;
    code: string | null;
    rule: {
      name: string;
      requiresPriorAuth: boolean;
      criteria: {
        linkId: string;
        operator: string;
        expected: string;
        matched: boolean;
      }[];
    } | null;
  }[];
  answers: { linkId: string; question: string | null; values: string[] }[];
  attachments: {
    title: string | null;
    contentType: string | null;
    size: number | null;
    contentIndex?: number | null;
  }[];
  member?: {
    id: string;
    memberId: string | null;
    name: string;
    dateOfBirth: string | null;
    planName: string | null;
    coverageStatus: string | null;
  } | null;
  decisionDeadline?: string | null;
  breached?: boolean;
  decision?: 'approved' | 'denied' | 'pended' | null;
}

type Decision = 'APPROVE' | 'DENY' | 'PEND';
type Action = Decision | 'REQUEST_DOCUMENTS';

const DENIAL_REASONS = [
  { code: 'not-medically-necessary', label: 'Not medically necessary' },
  {
    code: 'conservative-therapy-not-met',
    label: 'Conservative therapy not met',
  },
  { code: 'no-member-found', label: 'Member not found' },
  { code: 'no-active-coverage', label: 'No active coverage' },
];

interface Submission {
  claimId: string;
  decision: Action;
  reasonCode?: string;
  reasonText?: string;
}

function reviewUrl(claimId: string): string {
  return '/api/prior-auths/' + encodeURIComponent(claimId);
}

function download(content: Blob, title: string): void {
  const link = document.createElement('a');
  link.href = URL.createObjectURL(content);
  link.download = title;
  link.click();
  URL.revokeObjectURL(link.href);
}

@Component({
  selector: 'cp-prior-auth-review',
  imports: [
    DatePipe,
    TitleCasePipe,
    MatAutocompleteModule,
    MatButtonModule,
    MatCardModule,
    MatFormFieldModule,
    MatInputModule,
    MatProgressBarModule,
    MatTableModule,
    ReactiveFormsModule,
    RouterLink,
  ],
  templateUrl: './review.component.html',
  styleUrl: './review.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CpPriorAuthReviewComponent {
  private readonly http = inject(HttpClient);
  private readonly route = inject(ActivatedRoute);
  private readonly auth = inject(AuthService);
  private readonly submissions = new Subject<Submission>();

  readonly canDecide = computed(() => {
    const roles: readonly string[] = this.auth.user()?.roles ?? [];
    return roles.includes('UM_REVIEWER');
  });
  readonly lineColumns = ['sequence', 'service', 'rule', 'priorAuth'];
  readonly denialOpen = signal(false);
  readonly initials = initials;
  readonly coverageTone = coverageTone;
  readonly denial = new FormGroup({
    reasonCode: new FormControl('', {
      nonNullable: true,
      validators: [
        Validators.required,
        Validators.pattern(/^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$/),
      ],
    }),
    reasonText: new FormControl('', {
      nonNullable: true,
      validators: [
        Validators.required,
        Validators.pattern(/\S/),
        Validators.maxLength(1000),
      ],
    }),
  });

  private readonly reasonCode = toSignal(
    this.denial.controls.reasonCode.valueChanges,
    { initialValue: '' },
  );
  readonly reasonSuggestions = computed(() => {
    const typed = this.reasonCode().toLowerCase();
    return DENIAL_REASONS.filter(
      ({ code, label }) =>
        code.includes(typed) || label.toLowerCase().includes(typed),
    );
  });

  private readonly openings = new Subject<{
    claimId: string;
    index: number;
    title: string;
  }>();
  readonly attachmentFailed = toSignal(
    this.openings.pipe(
      mergeMap(({ claimId, index, title }) =>
        this.http
          .get(reviewUrl(claimId) + '/attachments/' + index, {
            responseType: 'blob',
          })
          .pipe(
            map((content) => {
              download(content, title);
              return false;
            }),
            catchError(() => of(true)),
          ),
      ),
    ),
    { initialValue: false },
  );

  readonly loaded = toSignal(
    this.route.paramMap.pipe(
      switchMap((params) =>
        this.http.get<PriorAuthReview>(reviewUrl(params.get('id') ?? '')).pipe(
          catchError(() => of('error' as const)),
          startWith(null),
        ),
      ),
    ),
    { initialValue: null },
  );

  readonly result = toSignal(
    this.submissions.pipe(
      exhaustMap(({ claimId, ...body }) => {
        const requesting = body.decision === 'REQUEST_DOCUMENTS';
        return this.http
          .post<PriorAuthReview>(
            reviewUrl(claimId) +
              (requesting ? '/document-request' : '/decision'),
            requesting ? null : body,
          )
          .pipe(
            map((review) => ({
              status: 'saved' as const,
              claimId,
              review,
              requesting,
            })),
            catchError((error) =>
              of({
                status: 'error' as const,
                claimId,
                message:
                  error.status === 409
                    ? 'This request is no longer available for this decision. Return to the queue to refresh it.'
                    : requesting
                      ? 'Could not request documents. Try again.'
                      : 'Could not save the decision. Try again.',
              }),
            ),
            startWith({ status: 'saving' as const, claimId }),
          );
      }),
    ),
  );

  readonly review = computed(() => {
    const loaded = this.loaded();
    const result = this.result();
    return result?.status === 'saved' &&
      loaded &&
      loaded !== 'error' &&
      result.claimId === loaded.claimId
      ? result.review
      : loaded;
  });

  readonly currentResult = computed(() => {
    const review = this.review();
    const result = this.result();
    return review && review !== 'error' && result?.claimId === review.claimId
      ? result
      : null;
  });

  openAttachment(claimId: string, index: number, title: string | null): void {
    this.openings.next({ claimId, index, title: title ?? 'attachment' });
  }

  submit(decision: Action): void {
    const review = this.review();
    if (!review || review === 'error' || !review.pended || !this.canDecide())
      return;
    if (
      decision === 'REQUEST_DOCUMENTS' &&
      (!review.canRequestDocuments || review.documentsRequested)
    )
      return;
    if (decision === 'DENY') {
      this.denial.markAllAsTouched();
      if (this.denial.invalid) return;
      const { reasonCode, reasonText } = this.denial.getRawValue();
      this.submissions.next({
        claimId: review.claimId,
        decision,
        reasonCode,
        reasonText: reasonText.trim(),
      });
    } else {
      this.denialOpen.set(false);
      this.submissions.next({ claimId: review.claimId, decision });
    }
  }
}
