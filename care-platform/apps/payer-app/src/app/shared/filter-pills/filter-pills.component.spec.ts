import { TestBed } from '@angular/core/testing';
import { FilterPillsComponent } from './filter-pills.component';

describe('FilterPillsComponent', () => {
  it('marks the selected pill and emits the chosen one', () => {
    const fixture = TestBed.createComponent(FilterPillsComponent<'a' | 'b'>);
    const chosen: string[] = [];
    fixture.componentInstance.choose.subscribe((value) => chosen.push(value));
    fixture.componentRef.setInput('pills', [
      { value: 'a', label: 'First' },
      { value: 'b', label: 'Second', ariaLabel: 'The second' },
    ]);
    fixture.componentRef.setInput('selected', 'a');
    fixture.detectChanges();

    const buttons = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('button'),
    );
    expect(buttons.map((b) => b.getAttribute('aria-pressed'))).toEqual([
      'true',
      'false',
    ]);
    expect(buttons[1].getAttribute('aria-label')).toBe('The second');
    buttons[1].click();
    expect(chosen).toEqual(['b']);
  });
});
