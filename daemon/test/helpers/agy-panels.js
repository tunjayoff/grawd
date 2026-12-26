/**
 * Draws the input box, /tasks and /agents the way agy 1.5.32 does, and reacts to the same keys. What it shows was
 * recorded from the real one, in a sandbox without a network.
 */
const ENTER = '\r';
const ESCAPE = '\x1b';

const cut = (text, width) => (text.length > width ? `${text.slice(0, width - 3)}...` : text);
const clock = (date) => date.toTimeString().slice(0, 8);

export class AgyPanels {
  /**
   * `tasks`: { command, startedAt: Date, status }, newest first. `agents`: { id, role, status, waitsFor }, newest first;
   * `waitsFor` is the summary of its own command that a running one waits for.
   * `onStop(kind, item)` is told what was stopped. `ticksEvery` is how many milliseconds a second of its clocks takes.
   */
  constructor({ tasks = [], agents = [], onStop = () => {}, cols = 100, window = 10, isRunning = false, draft = '', ticksEvery = 1000 } = {}) {
    Object.assign(this, { tasks, agents, onStop, cols, window, isRunning, ticksEvery, input: draft });
    Object.assign(this, { panel: null, selected: 0, page: null, dialog: null, stray: [], isFolded: false, attached: 0 });
    this.rule = '─'.repeat(cols);
  }

  /** The rows of the open list. Headings cannot be selected. */
  get rows() {
    if (this.panel === 'tasks') return [{ text: 'Agent Backgrounded', isHeading: true }, ...this.tasks.map((task) => ({ task }))];
    const running = this.agents.filter((agent) => agent.status === 'running').length;
    const group = `(${running} running, ${this.agents.length - running} done)`;
    return [
      { text: `${this.isFolded ? '▸' : '▾'} do it  ${group}`, isGroup: true },
      ...(this.isFolded ? [] : this.agents.map((agent) => ({ agent }))),
      { text: 'Available Agents', isHeading: true },
      { text: '● default  Default agent' },
    ];
  }

  get seconds() {
    return Math.floor(Date.now() / this.ticksEvery) % 1000;
  }

  #drawRow({ text, isHeading, task, agent }, isSelected) {
    const mark = isSelected ? '> ' : '  ';
    if (isHeading) return text;
    if (task) {
      const shown = cut(task.command.replace(/\n/g, ' '), this.cols - 34);
      return `${mark}● [${clock(task.startedAt)}] ${shown}  ${task.status.padStart(this.cols - shown.length - 17)}`;
    }
    if (!agent) return mark + text;
    const state = { running: `${agent.waitsFor ?? 'Generating'} · ${this.seconds}s`, done: 'Done · worked 3s', killed: 'Killed · worked 3s' }[agent.status];
    return `${mark}  |_ * ${cut(`Agent(self: ${agent.role}`, this.cols - 40)}) · Gemini Neon  ${state}`;
  }

  #drawPanel() {
    const { rows } = this;
    const first = Math.max(0, Math.min(this.selected - this.window + 1, rows.length - this.window));
    const shown = rows.slice(first, first + this.window).map((row, i) => this.#drawRow(row, first + i === this.selected));
    if (rows.length > this.window) shown.push('', `  [${first + 1}-${first + this.window} of ${rows.length} items]`);
    return this.panel === 'tasks'
      ? ['Tasks', '', ...(this.tasks.length ? shown : ['  No background tasks.']), '',
        'Keyboard: ↑/↓ Navigate  ←/→ Page  enter View output  k Kill Task  x Remove Task From List']
      : ['Create New Agents', '  Workspace: /w/.agents/agents/{agent_name}/agent.md', '  Global: /h/agents/{agent_name}/agent.md', '',
        ...shown, '', 'Tip: Press enter on a subagent to view details.',
        'Keyboard: ↑/↓ Navigate  enter Select / Toggle  k Kill Active Subagent  esc Go Back'];
  }

  get screen() {
    const status = `${this.isRunning ? 'esc to cancel' : '? for shortcuts'}            Model A`;
    if (this.dialog) return this.dialog;
    if (this.page) {
      return [
        '  main › self', `  ● ${this.page.status === 'running' ? 'running' : 'done'} · Gemini Neon (High) · ${this.seconds}s · 2 steps`,
        `  ID: ${this.page.id}`, `  ${'─'.repeat(60)}`, '  Prompt', '  do it', `  ${'─'.repeat(60)}`, '  Trajectory — self (2 steps)',
        `    word${this.seconds}`, '', '  ↑/↓ scroll · pgup/pgdown page · ctrl+end bottom · ctrl+home top · ctrl+o expand · shift+k kill · esc back', status,
      ];
    }
    const strip = this.attached > 0 ? [`  ▸ 📎 ${this.attached} media attached${this.attached === 1 ? ' (file, 95 KB, image/png)' : ''}  (ctrl+o to expand)`] : [];
    const box = ['● chat', '', ...strip, this.rule, `> ${this.input}`.trimEnd(), this.rule];
    return [...box, ...(this.panel ? ['', ...this.#drawPanel(), ''] : []), status];
  }

  #move(by) {
    let next = this.selected + by;
    while (this.rows[next]?.isHeading) next += by;
    if (this.rows[next]) this.selected = next;
  }

  #open(panel) {
    this.panel = panel;
    this.selected = panel === 'tasks' ? 1 : this.rows.length - 1;
    this.onOpen?.(panel);
  }

  #stop(kind, item, status) {
    if (item?.status !== 'running' || this.isStuck) return;
    item.status = status;
    this.onStop(kind, item);
  }

  /** `keys` as the daemon types them: one key, or a paste. */
  press(keys) {
    const { task, agent, isGroup } = this.panel ? this.rows[this.selected] ?? {} : {};
    if (this.dialog) this.stray.push(keys);
    else if (this.page) {
      if (keys === ESCAPE) this.page = null;
      else if (keys === 'K') {
        this.#stop('agent', this.page, 'killed');
        this.page = null;
      } else this.stray.push(keys);
    } else if (this.panel) {
      if (keys === ESCAPE) this.panel = null;
      else if (keys === '\x1b[A') this.#move(-1);
      else if (keys === '\x1b[B') this.#move(1);
      else if (keys === ENTER && agent) this.page = agent;
      else if (keys === ENTER && isGroup) this.isFolded = !this.isFolded;
      else if (keys === 'k' && task) this.#stop('task', task, 'cancelled');
      else this.stray.push(keys);
    } else if (keys.startsWith('\x1b[200~')) this.input += keys.slice(6, -6);
    else if (/^\x7f+$/.test(keys)) this.input = this.input.slice(0, -keys.length);
    else if (keys === ENTER && ['/tasks', '/agents'].includes(this.input)) {
      this.#open(this.input.slice(1));
      this.input = '';
    } else this.stray.push(keys);
  }
}
