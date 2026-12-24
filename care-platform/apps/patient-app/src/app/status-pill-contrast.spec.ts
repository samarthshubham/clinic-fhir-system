import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

type Rgb = number[];

const styles = readFileSync(
  resolve(process.cwd(), 'apps/patient-app/src/styles.scss'),
  'utf8',
);

function block(selector: string): string {
  const start = styles.indexOf(`\n${selector} {`);
  return styles.slice(start, styles.indexOf('\n}', start));
}

function tokens(selector: string): Record<string, string> {
  return Object.fromEntries(
    [...block(selector).matchAll(/(--px-[\w-]+):\s*([^;]+);/g)].map((m) => [
      m[1],
      m[2],
    ]),
  );
}

const light = tokens(':root');
const themes = {
  light,
  dark: { ...light, ...tokens("[data-theme='dark']") },
};

function colour(theme: Record<string, string>, name: string): Rgb {
  const value = theme[name];
  const reference = /^var\((--px-[\w-]+)\)$/.exec(value);
  if (reference) return colour(theme, reference[1]);
  return [1, 3, 5].map((i) => parseInt(value.slice(i, i + 2), 16));
}

function mix(top: Rgb, bottom: Rgb, share: number): Rgb {
  return top.map((channel, i) => channel * share + bottom[i] * (1 - share));
}

function luminance(rgb: Rgb): number {
  const [r, g, b] = rgb.map((channel) => {
    const c = channel / 255;
    return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

function contrast(a: Rgb, b: Rgb): number {
  const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x);
  return (hi + 0.05) / (lo + 0.05);
}

function pillContrast(
  theme: Record<string, string>,
  variant: string,
): number[] {
  const rule = block(`.pa-pill-${variant}`);
  const text = colour(theme, /\scolor:\s*var\((--px-[\w-]+)\)/.exec(rule)![1]);
  const tint =
    /background:\s*color-mix\(in srgb, var\((--px-[\w-]+)\), transparent (\d+)%\)/.exec(
      rule,
    );
  const surface = colour(theme, '--px-surface');
  const cards = [surface, mix(colour(theme, '--px-warn'), surface, 0.05)];
  if (!tint) {
    const solid = /background:\s*var\((--px-[\w-]+)\)/.exec(rule)![1];
    return [contrast(text, colour(theme, solid))];
  }
  const share = 1 - Number(tint[2]) / 100;
  return cards.map((card) =>
    contrast(text, mix(colour(theme, tint[1]), card, share)),
  );
}

describe('status pill contrast', () => {
  for (const [name, theme] of Object.entries(themes)) {
    for (const variant of ['ok', 'warn', 'crit', 'info', 'muted']) {
      it(`${variant} is at least 4.5:1 in the ${name} theme`, () => {
        for (const ratio of pillContrast(theme, variant)) {
          expect(ratio).toBeGreaterThanOrEqual(4.5);
        }
      });
    }
  }
});
