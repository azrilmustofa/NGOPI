import { createClient } from "npm:@supabase/supabase-js@2";

const admin = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, {
  auth: { persistSession: false },
});
const midtransKey = Deno.env.get("MIDTRANS_SERVER_KEY") ?? "";
const sandbox = midtransKey.startsWith("SB-");
const core = sandbox ? "https://api.sandbox.midtrans.com" : "https://api.midtrans.com";
const snap = sandbox ? "https://app.sandbox.midtrans.com" : "https://app.midtrans.com";

type Attempt = { provider_order_id: string | null; snap_token: string | null; has_redirect: boolean };
type ProviderState = "CLOSED" | "PAID" | "UNCERTAIN";
type ProviderReply = {
  status_code?: string | number;
  transaction_status?: string;
  fraud_status?: string;
  canceled_at?: string;
  error_messages?: string[];
};

const json = (status: number, body: object) => Response.json(body, { status });

async function midtrans(url: string, method: "GET" | "POST", signal: AbortSignal) {
  const response = await fetch(url, {
    method,
    headers: {
      Authorization: "Basic " + btoa(midtransKey + ":"),
      Accept: "application/json",
      "Content-Type": "application/json",
    },
    signal,
    redirect: "error",
  });
  const body = await response.json().catch(() => null) as ProviderReply | null;
  const code = String(body?.status_code ?? response.status);
  return {
    body,
    ok: response.ok && /^2\d\d$/.test(code),
    missing: response.status === 404 || (response.ok && code === "404"),
  };
}

function coreState(result: Awaited<ReturnType<typeof midtrans>>): ProviderState | "PENDING" {
  if (!result.ok) return "UNCERTAIN";
  const state = result.body?.transaction_status;
  if (state === "cancel" || state === "expire") return "CLOSED";
  if (state === "settlement" || state === "refund" || state === "partial_refund" ||
    (state === "capture" && result.body?.fraud_status === "accept")) return "PAID";
  return state === "pending" ? "PENDING" : "UNCERTAIN";
}

async function closeAttempt(attempt: Attempt, signal: AbortSignal): Promise<ProviderState> {
  if (!attempt.provider_order_id) return "UNCERTAIN";
  const url = `${core}/v2/${encodeURIComponent(attempt.provider_order_id)}`;
  let status = await midtrans(`${url}/status`, "GET", signal);

  // Snap can return a usable payment page before Core has a transaction to cancel.
  if (status.missing) {
    if (!attempt.snap_token) return attempt.has_redirect ? "UNCERTAIN" : "CLOSED";
    const revoked = await midtrans(
      `${snap}/snap/v1/transactions/${encodeURIComponent(attempt.snap_token)}/cancel`, "POST", signal,
    );
    status = await midtrans(`${url}/status`, "GET", signal);
    const snapClosed = (revoked.ok && Boolean(revoked.body?.canceled_at)) ||
      revoked.body?.error_messages?.some((message) => message.toLowerCase() === "token already canceled");
    if (status.missing && snapClosed) return "CLOSED";
  }

  const current = coreState(status);
  if (current !== "PENDING") return current;

  const cancelled = coreState(await midtrans(`${url}/cancel`, "POST", signal));
  if (cancelled === "CLOSED" || cancelled === "PAID") return cancelled;
  // Payment may have landed between the first status check and the cancellation.
  const verified = coreState(await midtrans(`${url}/status`, "GET", signal));
  return verified === "PENDING" ? "UNCERTAIN" : verified;
}

Deno.serve(async (req) => {
  if (req.method !== "POST") return json(405, { error: "Gunakan POST" });
  if (!midtransKey) return json(503, { error: "Layanan pembatalan belum tersedia" });

  const token = req.headers.get("Authorization")?.match(/^Bearer\s+(\S+)$/i)?.[1];
  if (!token) return json(401, { error: "Silakan login ulang" });
  const { data: auth, error: authError } = await admin.auth.getUser(token);
  if (authError || !auth.user) return json(401, { error: "Silakan login ulang" });

  const body = await req.json().catch(() => null);
  const orderId = body?.order_id;
  if (typeof orderId !== "string" || !/^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/i.test(orderId)) {
    return json(400, { error: "Data pesanan tidak valid" });
  }

  const claim = await admin.rpc("begin_customer_order_cancel", { p_order_id: orderId, p_owner_uid: auth.user.id });
  if (claim.error || !claim.data) return json(500, { error: "Gagal memeriksa pesanan" });
  if (claim.data.status === "NOT_FOUND") return json(404, { error: "Pesanan tidak ditemukan" });
  if (claim.data.status === "PAID" || claim.data.status === "CANCELLED") return json(200, { status: claim.data.status });
  if (claim.data.status !== "CLAIMED") {
    return json(409, { error: "Pembayaran atau pembatalan sedang diproses. Coba lagi sebentar." });
  }

  const signal = AbortSignal.timeout(18_000);
  const attempts: Attempt[] = claim.data.attempts;
  const results = await Promise.all(attempts.map((attempt) =>
    closeAttempt(attempt, signal).catch((): ProviderState => "UNCERTAIN"),
  ));

  const finalized = await admin.rpc("finish_customer_order_cancel", {
    p_order_id: orderId,
    p_claim_at: claim.data.claim_at,
    p_provider_closed: results.every((status) => status === "CLOSED"),
  });
  if (finalized.error) {
    console.error("finish_customer_order_cancel", finalized.error.code);
    return json(503, { error: "Hasil pembatalan belum dapat disimpan. Coba lagi untuk memeriksa status." });
  }
  if (finalized.data === "CANCELLED") return json(200, { status: "CANCELLED" });
  if (finalized.data === "PAID" || results.includes("PAID")) return json(200, { status: "PAID" });
  return json(409, { error: "Midtrans belum mengonfirmasi pembatalan. Coba lagi atau hubungi kasir." });
});
