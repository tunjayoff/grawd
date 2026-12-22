import assert from 'node:assert/strict';
import test from 'node:test';
import { answerTerminalQuestion } from '../src/terminal-question.js';

/** Behaves like the question dialog of agy 1.5.32: an options list whose last row opens a text field. */
class QuestionDialog {
  constructor(questions, { row = 0 } = {}) {
    this.questions = questions;
    this.results = [];
    this.row = row;
    this.ticked = new Set();
    this.text = null; // While the text field is open
  }

  get isOpen() {
    return this.results.length < this.questions.length;
  }

  press(keys) {
    assert.ok(this.isOpen, `${JSON.stringify(keys)} was typed after the dialog had closed`);
    const { options, isMultiSelect } = this.questions[this.results.length];
    if (this.text !== null) {
      if (keys === '\r') this.confirm([...this.ticked].sort().map((i) => options[i]).concat(this.text));
      else this.text += keys;
    } else if (keys === '\x1b[A') this.row = Math.max(0, this.row - 1);
    else if (keys === '\x1b[B') this.row = Math.min(options.length, this.row + 1);
    else if (keys === ' ' && isMultiSelect && this.row < options.length) this.toggle(this.row);
    else if (keys === '\r' && this.row === options.length) this.text = '';
    else if (keys === '\r') this.confirm(isMultiSelect ? [...this.ticked].sort().map((i) => options[i]) : [options[this.row]]);
    else assert.fail(`unexpected ${JSON.stringify(keys)}`);
  }

  toggle(row) {
    if (!this.ticked.delete(row)) this.ticked.add(row);
  }

  confirm(result) {
    this.results.push(result);
    this.row = 0;
    this.ticked = new Set();
    this.text = null;
  }
}

const single = { question: 'Drink?', options: ['tea', 'coffee'], isMultiSelect: false };
const multi = { question: 'Toppings?', options: ['milk', 'sugar', 'honey'], isMultiSelect: true };

async function answer(dialog, answers) {
  await answerTerminalQuestion({
    requestId: 'q',
    answers,
    readPending: () => (dialog.isOpen ? { requestId: 'q', questions: dialog.questions } : null),
    sendKeys: async (keys) => dialog.press(keys),
    sleep: async () => {},
  });
  return dialog.results;
}

test('every kind of answer arrives in the terminal as it was given on the phone', async () => {
  const cases = [
    [[single], [{ selectedIndices: [1] }], [['coffee']]],
    [[single], [{ customText: 'water' }], [['water']]],
    [[multi], [{ selectedIndices: [2, 0] }], [['milk', 'honey']]],
    [[multi], [{ selectedIndices: [2] }], [['honey']]],
    [[multi], [{ selectedIndices: [0], customText: 'oat' }], [['milk', 'oat']]],
    [[multi], [{ customText: 'oat' }], [['oat']]],
    [[single, multi], [{ selectedIndices: [1] }, { selectedIndices: [0, 2] }], [['coffee'], ['milk', 'honey']]],
    [[multi, single], [{ selectedIndices: [1], customText: 'x' }, { selectedIndices: [0] }], [['sugar', 'x'], ['tea']]],
  ];
  for (const [questions, answers, expected] of cases) {
    assert.deepEqual(await answer(new QuestionDialog(questions), answers), expected, JSON.stringify(answers));
  }
});

test('a cursor that was moved at the PC does not shift the answer', async () => {
  assert.deepEqual(await answer(new QuestionDialog([single], { row: 2 }), [{ selectedIndices: [0] }]), [['tea']]);
  assert.deepEqual(await answer(new QuestionDialog([multi], { row: 3 }), [{ selectedIndices: [1] }]), [['sugar']]);
});
