import assert from 'node:assert/strict';
import test from 'node:test';
import { imagePromptText } from '../src/image-names.js';

// The same cases as in ImageNamesTest.kt. Which signs agy 1.5.32 reacts to was measured in the real one
const NAMES = {
  'IMG_1234.jpg': 'IMG_1234.jpg',
  'Ekran görüntüsü 2026 (1).png': 'Ekran görüntüsü 2026 (1).png',
  '/sdcard/DCIM/a.jpg': 'a.jpg',
  'C:\\Users\\me\\b.jpg': 'b.jpg',
  '../../etc/passwd': 'passwd',
  '/clear': 'clear',
  '!rm -rf ~': 'rm -rf ~',
  '@secret.txt': 'secret.txt',
  ' ! @!@ x.jpg': 'x.jpg',
  'photo @secret.txt': 'photo secret.txt',
  'a (@b).jpg': 'a (b).jpg',
  'a-@b@@c.jpg': 'a-b@c.jpg',
  'icon@2x.png': 'icon@2x.png',
  'a\u200b\n\t@b\r.jpg': 'a b .jpg',
  '\x1b[201~\rx.jpg': '[201~ x.jpg',
  '\u202egpj.exe': 'gpj.exe',
  'half\ud83d.jpg': 'half.jpg',
  '😀.jpg': '😀.jpg',
  'line\u2028two.jpg': 'line two.jpg',
};

test('the name of an image is nothing but text to agy', () => {
  for (const [name, expected] of Object.entries(NAMES)) assert.equal(imagePromptText([{ name }], ['/u/mobile_1_0.jpg']), expected, name);
  assert.equal(imagePromptText([{ name: `${'😀'.repeat(200)}.jpg` }], ['/u/f.jpg']), '😀'.repeat(120));
});

test('an image without a usable name is called like its file', () => {
  for (const name of [undefined, null, '', ' ', '/', '@!/', 'dir/', '\n']) {
    assert.equal(imagePromptText([{ name }], ['/u/mobile_1_0.jpg']), 'mobile_1_0.jpg', String(name));
  }
});

test('several images are listed once each', () => {
  const images = ['a.jpg', '', 'a.jpg', 'b.jpg'].map((name) => ({ name }));
  assert.equal(imagePromptText(images, images.map((_, i) => `/u/mobile_1_${i}.jpg`)), 'a.jpg, mobile_1_1.jpg, b.jpg');
});
