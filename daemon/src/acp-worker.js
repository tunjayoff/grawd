import { spawn } from 'node:child_process';
import readline from 'node:readline';
import { HttpError } from './errors.js';
import { isWindows, resolveAgyBinary } from './platform.js';

const RPC_TIMEOUT_MS = 45_000;
const KILL_GRACE_MS = 3_000;
const METHOD_NOT_FOUND = -32601;

/** The refusal as agy words it, except where that does not tell a phone user what to do. */
function toAgentError(error) {
  const message = error.message || JSON.stringify(error);
  if (/authentication required/i.test(message)) {
    return new HttpError(502, 'agy is signed out. Run agy on the PC and sign in.', { code: 'agent_signed_out' });
  }
  return Object.assign(new Error(message), { rpcCode: error.code });
}

/** One `agy acp` child process speaking newline-delimited JSON-RPC over stdio. */
export class AcpWorker {
  #nextId = 1;
  #pending = new Map();
  #proc;
  #handlers;
  #markExited;

  constructor({ cwd, bypassPermissions = false, onNotification, onServerRequest, onExit }) {
    this.bypassPermissions = bypassPermissions;
    this.closed = false;
    this.exited = new Promise((resolve) => { this.#markExited = resolve; });
    this.#handlers = { onNotification, onServerRequest, onExit };

    const args = bypassPermissions ? ['acp', '--dangerously-skip-permissions'] : ['acp'];
    this.#proc = spawn(resolveAgyBinary(), args, { cwd, stdio: ['pipe', 'pipe', 'pipe'], windowsHide: true });
    this.#proc.on('error', (err) => this.#terminate(new HttpError(500, `agy could not be started: ${err.message}`, { code: 'agent_not_started' })));
    this.#proc.on('exit', (code, signal) => this.#terminate(new HttpError(500, `agy stopped unexpectedly (${code ?? signal}).`, { code: 'agent_exited' })));
    // A dying child breaks the pipe before `exit` fires; `exit` reports the failure. One that lives on without
    // reading would leave its requests waiting forever, so it is stopped.
    this.#proc.stdin.on('error', () => this.kill());
    // ACP diagnostics must be drained or the child blocks on a full pipe
    this.#proc.stderr.resume();
    readline.createInterface({ input: this.#proc.stdout }).on('line', (line) => this.#handleLine(line));
  }

  #terminate(reason) {
    if (!this.#markExited) return;
    this.closed = true;
    this.#markExited();
    this.#markExited = null;
    for (const waiter of this.#pending.values()) {
      clearTimeout(waiter.timer);
      waiter.reject(reason);
    }
    this.#pending.clear();
    this.#handlers.onExit?.(this);
  }

  #handleLine(line) {
    let msg;
    try {
      msg = JSON.parse(line);
    } catch {
      return; // Not a protocol message
    }
    if (!msg || typeof msg !== 'object') return;
    if (msg.method && msg.id !== undefined) {
      this.#handlers.onServerRequest?.(msg, this);
    } else if (msg.method) {
      this.#handlers.onNotification?.(msg);
    } else if (msg.id !== undefined) {
      this.#settle(msg);
    }
  }

  #settle(msg) {
    const waiter = this.#pending.get(msg.id);
    if (!waiter) return;
    this.#pending.delete(msg.id);
    clearTimeout(waiter.timer);
    if (msg.error) waiter.reject(toAgentError(msg.error));
    else waiter.resolve(msg.result);
  }

  #send(message) {
    if (this.closed) return;
    this.#proc.stdin.write(JSON.stringify({ jsonrpc: '2.0', ...message }) + '\n');
  }

  /** `timeoutMs = 0` waits forever, which prompts need because a turn may take hours. */
  request(method, params = {}, timeoutMs = RPC_TIMEOUT_MS) {
    if (this.closed) return Promise.reject(new Error('ACP worker is closed'));
    const id = this.#nextId++;
    return new Promise((resolve, reject) => {
      const timer = timeoutMs > 0 ? setTimeout(() => {
        this.#pending.delete(id);
        reject(new Error(`ACP RPC timeout: ${method}`));
      }, timeoutMs) : null;
      this.#pending.set(id, { resolve, reject, timer });
      this.#send({ id, method, params });
    });
  }

  notify(method, params = {}) {
    this.#send({ method, params });
  }

  respond(id, result) {
    this.#send({ id, result });
  }

  respondMethodNotFound(id, method) {
    this.#send({ id, error: { code: METHOD_NOT_FOUND, message: `Method not supported: ${method}` } });
  }

  /** Resolves once the process is really gone, so a successor never shares the conversation with it. */
  async kill() {
    if (this.#markExited) {
      this.closed = true;
      // Signals are a hard TerminateProcess on Windows; closing stdin lets agy acp shut down cleanly
      if (isWindows) this.#proc.stdin.end();
      else this.#proc.kill('SIGTERM');
      const force = setTimeout(() => this.#proc.kill('SIGKILL'), KILL_GRACE_MS);
      this.exited.then(() => clearTimeout(force));
    }
    await this.exited;
  }
}
