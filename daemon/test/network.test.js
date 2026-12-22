import assert from 'node:assert/strict';
import test from 'node:test';
import { getNetworkEndpoints, parseBridgeMembers } from '../src/system.js';

const v4 = (address, internal = false) => [{ family: 'IPv4', address, internal }];

const vm = () => ['vmenet0'];

test('macOS endpoints skip tunnels, VM bridges, and link-local interfaces', () => {
  const res = getNetworkEndpoints(7337, {
    lo0: v4('127.0.0.1', true),
    en5: v4('169.254.10.2'),
    utun3: v4('10.8.0.2'),
    bridge100: v4('192.168.64.1'),
    en0: v4('192.168.1.20'),
    utun4: v4('100.101.102.103'),
  }, 'darwin', vm);
  assert.equal(res.lan, 'https://192.168.1.20:7337');
  assert.equal(res.tailscale, 'https://100.101.102.103:7337');
  assert.deepEqual(res.ordered, [res.lan, res.tailscale, 'https://127.0.0.1:7337']);
});

test('Linux endpoint selection is unchanged', () => {
  const res = getNetworkEndpoints(7337, {
    docker0: v4('172.17.0.1'),
    bridge0: v4('192.168.10.5'),
    tailscale0: v4('100.64.0.9'),
  }, 'linux');
  assert.equal(res.lan, 'https://192.168.10.5:7337');
  assert.equal(res.tailscale, 'https://100.64.0.9:7337');
});

test('macOS Internet Sharing is offered after the regular LAN address', () => {
  const sharing = { bridge0: v4('169.254.3.4'), bridge100: v4('192.168.2.1') };
  const members = () => ['ap1', 'en5'];
  const only = getNetworkEndpoints(7337, sharing, 'darwin', members);
  assert.equal(only.lan, 'https://192.168.2.1:7337');
  assert.deepEqual(only.ordered, ['https://192.168.2.1:7337', 'https://127.0.0.1:7337']);

  const both = getNetworkEndpoints(7337, { ...sharing, en0: v4('10.0.0.5') }, 'darwin', members);
  assert.equal(both.lan, 'https://10.0.0.5:7337');
  assert.deepEqual(both.ordered, ['https://10.0.0.5:7337', 'https://192.168.2.1:7337', 'https://127.0.0.1:7337']);
});

test('macOS VM bridges are recognized by their members, whatever their subnet', () => {
  const ifaces = {
    bridge100: v4('192.168.64.1'),
    bridge101: v4('10.211.55.2'),
    bridge102: v4('192.168.105.1'),
    bridge103: v4('192.168.3.1'),
    bridge104: v4('192.168.4.1'),
  };
  const members = { bridge100: ['vmenet0'], bridge101: ['vmenet1', 'vmenet2'], bridge102: [], bridge103: ['en7'] };
  const asked = [];
  const res = getNetworkEndpoints(7337, ifaces, 'darwin', (name) => { asked.push(name); return members[name]; });
  assert.deepEqual(res.ordered, ['https://192.168.3.1:7337', 'https://127.0.0.1:7337']);
  assert.deepEqual(asked, ['bridge100', 'bridge101', 'bridge102', 'bridge103']);
});

test('bridge members are read from ifconfig output', () => {
  assert.deepEqual(parseBridgeMembers(`bridge100: flags=8a63<UP,BROADCAST,SMART,RUNNING> mtu 1500
\tinet 192.168.2.1 netmask 0xffffff00 broadcast 192.168.2.255
\tConfiguration:
\t\tid 0:0:0:0:0:0 priority 0 hellotime 0 fwddelay 0
\tmember: ap1 flags=3<LEARNING,DISCOVER>
\t        ifmaxaddr 0 port 15 priority 0 path cost 0
\tmember: en5 flags=3<LEARNING,DISCOVER>
\tstatus: active
`), ['ap1', 'en5']);
  assert.deepEqual(parseBridgeMembers(''), []);
});
