import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { runInNewContext } from 'node:vm';
import ts from 'typescript';

const source = readFileSync(new URL('../../supabase/functions/cancel-customer-order/index.ts', import.meta.url), 'utf8');
const code = ts.transpileModule(source, {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
}).outputText;

function setup(replies, claimStatus = 'CLAIMED') {
  let handler;
  const provider = [];
  const rpcs = [];
  const db = {
    auth: { getUser: async (token) => ({ data: { user: token === 'customer' ? { id: 'owner' } : null } }) },
    async rpc(name, params) {
      rpcs.push({ name, ...params });
      if (name === 'begin_customer_order_cancel') {
        return { data: { status: claimStatus, claim_at: 'test', attempts: [
          { provider_order_id: 'MID-1', snap_token: 'snap-1', has_redirect: true },
        ] } };
      }
      return { data: params.p_provider_closed ? 'CANCELLED' : 'RELEASED' };
    },
  };
  runInNewContext(code, {
    exports: {}, require: () => ({ createClient: () => db }),
    Deno: { env: { get: () => 'SB-test' }, serve: (fn) => { handler = fn; } },
    Response, AbortSignal, btoa, console,
    async fetch(url, options) {
      provider.push(`${options.method} ${url}`);
      const reply = replies.shift();
      if (!reply) throw new Error('No further response');
      return Response.json(reply[0], { status: reply[1] ?? 200 });
    },
  });
  return { provider, rpcs, send: (token = 'customer') => handler(new Request('https://example.test/cancel', {
    method: 'POST', headers: { Authorization: `Bearer ${token}` },
    body: JSON.stringify({ order_id: '00000000-0000-0000-0000-000000000001' }),
  })) };
}

const state = (transaction_status) => [{ status_code: '200', transaction_status }];
const missing = [{ status_code: '404' }, 404];

test('a missing Core transaction is cancelled only after Snap confirms revocation', async () => {
  const endpoint = setup([missing, [{ canceled_at: '2026-12-10T00:00:00Z' }], missing]);
  assert.equal((await (await endpoint.send()).json()).status, 'CANCELLED');
  assert.deepEqual(endpoint.provider, [
    'GET https://api.sandbox.midtrans.com/v2/MID-1/status',
    'POST https://app.sandbox.midtrans.com/snap/v1/transactions/snap-1/cancel',
    'GET https://api.sandbox.midtrans.com/v2/MID-1/status',
  ]);
  assert.equal(endpoint.rpcs.at(-1).p_provider_closed, true);

  const unconfirmed = setup([missing, [{ error_messages: ['token not found'] }, 404], missing]);
  assert.equal((await unconfirmed.send()).status, 409);
  assert.equal(unconfirmed.rpcs.at(-1).p_provider_closed, false);
});

test('pending payment uses Core cancellation and successful payment during cancellation is preserved', async () => {
  const pending = setup([state('pending'), state('cancel')]);
  assert.equal((await (await pending.send()).json()).status, 'CANCELLED');
  assert.match(pending.provider[1], /^POST .*\/v2\/MID-1\/cancel$/);

  const settled = setup([state('pending'), [{ status_code: '412' }, 412], state('settlement')]);
  assert.equal((await (await settled.send()).json()).status, 'PAID');
  assert.equal(settled.rpcs.at(-1).p_provider_closed, false);
});

test('unauthenticated and non-owner requests never contact Midtrans', async () => {
  const endpoint = setup([], 'NOT_FOUND');
  assert.equal((await endpoint.send('invalid')).status, 401);
  assert.equal(endpoint.rpcs.length, 0);
  assert.equal((await endpoint.send()).status, 404);
  assert.equal(endpoint.rpcs[0].p_owner_uid, 'owner');
  assert.equal(endpoint.provider.length, 0);
});
