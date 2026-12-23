import { TestBed } from '@angular/core/testing';
import { SkipLinkComponent } from './skip-link.component';

describe('SkipLinkComponent', () => {
  it('should focus the main content without following the link', async () => {
    const main = document.createElement('main');
    main.id = 'main-content';
    main.tabIndex = -1;
    document.body.append(main);
    const fixture = TestBed.createComponent(SkipLinkComponent);
    await fixture.whenStable();
    const click = new MouseEvent('click', { cancelable: true });

    fixture.nativeElement.querySelector('.cp-skip-link').dispatchEvent(click);

    expect(click.defaultPrevented).toBe(true);
    expect(document.activeElement).toBe(main);
    main.remove();
  });
});
