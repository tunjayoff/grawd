process.title = 'grawd-daemon';

import { generateToken, loadOrCreateConfig, persistToken } from './config.js';
import { keepLogBounded } from './log-file.js';
import { createBridgeServer } from './server.js';
import { getNetworkEndpoints } from './system.js';

function buildPairingLink(config) {
  const params = new URLSearchParams({
    name: config.machineName,
    token: config.token,
    pin: config.tls.pin,
    endpoints: getNetworkEndpoints(config.port).ordered.join(','),
  });
  return `grawd://pair?${params.toString()}`;
}

function printPairing(config, uriOnly) {
  const deepLink = buildPairingLink(config);
  if (uriOnly) {
    process.stdout.write(deepLink + '\n');
    return;
  }
  console.log(`Machine:     ${config.machineName}`);
  console.log(`Endpoints:   ${getNetworkEndpoints(config.port).ordered.join(', ')}`);
  console.log(`Fingerprint: ${config.tls.pin}`);
  console.log(`Token:       ${config.token}`);
  console.log(`Deep link:   ${deepLink}`);
}

function serve(config) {
  // Set by the launchd agent; systemd's journal rotates by itself
  if (process.env.GRAWD_LOG_FILE) keepLogBounded(process.env.GRAWD_LOG_FILE);
  const bridge = createBridgeServer(config);

  bridge.server.on('error', (err) => {
    const reason = err.code === 'EADDRINUSE'
      ? `port ${config.port} is already in use, perhaps by another Grawd daemon. Stop that program or set another "port" in the config file.`
      : err.message;
    console.error(`[grawd-daemon] cannot listen on ${config.host}:${config.port}: ${reason}`);
    process.exit(1);
  });
  bridge.server.listen(config.port, config.host, () => {
    const endpoints = getNetworkEndpoints(config.port);
    console.log(`[grawd-daemon] listening on https://${config.host}:${config.port} (${config.machineName})`);
    console.log(`[grawd-daemon] endpoints: ${endpoints.ordered.join(', ')}`);
  });

  const shutdown = () => {
    bridge.close();
    process.exit(0);
  };
  process.on('SIGINT', shutdown);
  process.on('SIGTERM', shutdown);
  // Started by windows/supervisor.js: never outlive it, or the next start would find the port taken
  if (process.send) process.on('disconnect', shutdown);
}

const args = new Set(process.argv.slice(2));
let config;
try {
  config = loadOrCreateConfig();
} catch (err) {
  console.error(`[grawd-daemon] ${err.message}`);
  process.exit(1);
}

if (args.has('--rotate-token')) {
  persistToken(generateToken());
  config = loadOrCreateConfig();
  if (!args.has('--uri-only')) {
    console.log('Token renewed. Every paired phone was signed out; pair again with the link below.\n');
  }
}

if (args.has('--pair') || args.has('--rotate-token')) {
  printPairing(config, args.has('--uri-only'));
} else {
  serve(config);
}
