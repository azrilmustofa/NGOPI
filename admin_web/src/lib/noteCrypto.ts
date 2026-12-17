// Dekripsi catatan pesanan (order_item.note) yang dienkripsi aplikasi Android dengan AES-256-GCM.
// Format: "enc:v1:" + Base64(IV 12 byte + ciphertext + tag 16 byte). Kunci = VITE_AES_KEY (sama dengan aes.key Android).
const PREFIX = 'enc:v1:';
let keyPromise: Promise<CryptoKey | null> | null = null;

function base64ToBytes(text: string): Uint8Array<ArrayBuffer> {
  const bin = atob(text);
  const bytes = new Uint8Array(new ArrayBuffer(bin.length));
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return bytes;
}

function getKey(): Promise<CryptoKey | null> {
  if (!keyPromise) {
    const raw = (import.meta.env.VITE_AES_KEY as string | undefined)?.trim();
    keyPromise = raw
      ? crypto.subtle.importKey('raw', base64ToBytes(raw), 'AES-GCM', false, ['decrypt'])
      : Promise.resolve(null);
  }
  return keyPromise;
}

export async function decryptNote(note: string | null | undefined): Promise<string | null | undefined> {
  if (!note || !note.startsWith(PREFIX)) return note;
  try {
    const key = await getKey();
    if (!key) return '(catatan terenkripsi — VITE_AES_KEY belum diatur)';
    const bytes = base64ToBytes(note.slice(PREFIX.length));
    const plain = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: bytes.slice(0, 12) }, key, bytes.slice(12));
    return new TextDecoder().decode(plain);
  } catch (err) {
    console.warn('Gagal mendekripsi catatan', err);
    return '(catatan terenkripsi)';
  }
}
