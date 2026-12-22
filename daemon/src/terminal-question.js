import { HttpError } from './errors.js';

const ARROW_UP = '\x1b[A';
const ARROW_DOWN = '\x1b[B';
const ENTER = '\r';
const ESCAPE = '\x1b';
const CONFIRM_POLL_MS = 220;
const CONFIRM_ATTEMPTS = 6;

const NOT_PENDING = 'This question is no longer waiting; nothing was typed into the terminal.';

function cleanText(value) {
  // eslint-disable-next-line no-control-regex
  return String(value || '').replace(/[\x00-\x1f\x7f]+/g, ' ').trim();
}

function parseAnswer(question, answer) {
  const indices = Array.isArray(answer?.selectedIndices)
    ? answer.selectedIndices.map(Number).filter((n) => Number.isInteger(n) && n >= 0 && n < question.options.length)
    : [];
  return { indices, custom: cleanText(answer?.customText) };
}

/**
 * Turns one validated answer into the keystrokes the `agy` question TUI expects while its cursor is on the first row.
 * Enter confirms the question from any option. On the last row it opens the "Write-in" field instead, where the next
 * Enter confirms the text together with the options that are ticked.
 */
function keysForAnswer(question, { indices, custom }) {
  const chosen = question.isMultiSelect ? [...new Set(indices)].sort((a, b) => a - b) : indices.slice(0, custom ? 0 : 1);
  const keys = [];
  let row = 0;
  const moveTo = (target) => {
    for (; row < target; row++) keys.push(ARROW_DOWN);
  };
  for (const index of chosen) {
    moveTo(index);
    if (question.isMultiSelect) keys.push(' ');
  }
  if (custom) {
    moveTo(question.options.length);
    keys.push(ENTER, custom);
  }
  return [...keys, ENTER];
}

/**
 * Answers the question currently shown in a terminal. Every batch of keystrokes is preceded by a check
 * that the very same question is still open, because the keys would otherwise act on whatever replaced it.
 */
export async function answerTerminalQuestion({ requestId, answers, cancelled, readPending, sendKeys, sleep }) {
  const isStillOpen = () => readPending()?.requestId === requestId;
  const requireOpen = () => {
    if (!isStillOpen()) throw new HttpError(409, NOT_PENDING, { code: 'question_not_pending' });
  };
  const waitUntilClosed = async () => {
    for (let attempt = 0; attempt < CONFIRM_ATTEMPTS; attempt++) {
      await sleep(CONFIRM_POLL_MS);
      if (!isStillOpen()) return true;
    }
    return false;
  };

  requireOpen();
  const { questions } = readPending();

  if (cancelled) {
    // Escape skips a single question, so the whole prompt needs one per question
    for (let i = 0; i < questions.length; i++) {
      if (!isStillOpen()) break;
      await sendKeys(ESCAPE);
    }
    return;
  }

  const parsed = questions.map((question, i) => parseAnswer(question, answers[i]));
  const unanswered = questions.some((q, i) => !q.isMultiSelect && parsed[i].indices.length === 0 && !parsed[i].custom);
  if (unanswered) throw new HttpError(400, 'Answer every question first.', { code: 'question_unanswered' });

  // Somebody at the PC may have moved the cursor; it stops at the first row
  for (let i = 0; i < questions[0].options.length; i++) await sendKeys(ARROW_UP);
  for (const [i, question] of questions.entries()) {
    requireOpen();
    for (const keys of keysForAnswer(question, parsed[i])) await sendKeys(keys);
  }

  if (await waitUntilClosed()) return;
  throw new HttpError(409, 'The terminal has not confirmed the answer yet; check it there or try again.', { code: 'answer_unconfirmed' });
}
