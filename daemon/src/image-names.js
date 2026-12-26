import path from 'node:path';

const MAX_NAME_CHARS = 120;

/**
 * The name of a picture as text that agy takes for nothing but text: "/" and "!" at the beginning would run something,
 * and an "@" opens the list of files unless it follows a letter or a digit. Keep in sync with ImageNames.kt
 */
function plainName(name) {
  const cleaned = String(name ?? '')
    .split(/[\\/]/).at(-1)
    .replace(/[\p{Cf}\p{Cs}]/gu, '')
    .replace(/[\p{Cc}\p{Z}]+/gu, ' ')
    .replace(/(?<![A-Za-z0-9_])@/g, '')
    .replace(/^[ !]+/, '');
  return [...cleaned].slice(0, MAX_NAME_CHARS).join('').trim();
}

/**
 * What to write into the input box when somebody sends pictures and no text: agy ignores Enter while the box is empty,
 * even with media attached. `files` are where the `images` were saved.
 */
export function imagePromptText(images, files) {
  return [...new Set(files.map((file, i) => plainName(images[i]?.name) || path.basename(file)))].join(', ');
}
