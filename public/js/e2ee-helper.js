/* End-to-End Encryption (ECDH P-256 + HKDF-SHA256 + AES-256-GCM) matching Android & iOS */
'use strict';

const MAGIC = new Uint8Array([0x46, 0x54, 0x45, 0x31]); // "FTE1"
const HEADER_BYTES = 12;
const DOMAIN_BINARY = 0x01;
const DOMAIN_CONTROL = 0x02;
const HKDF_INFO = new TextEncoder().encode('FILE_TRANSFER_E2EE_V1');

function toBase64(bytes) {
  let bin = '';
  const view = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  for (let i = 0; i < view.length; i += 0x8000) {
    bin += String.fromCharCode(...view.subarray(i, Math.min(i + 0x8000, view.length)));
  }
  return btoa(bin);
}

function fromBase64(b64) {
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

export class PeerE2eeSession {
  constructor(roomCode) {
    this.roomCode = String(roomCode || '');
    this.keyPair = null;
    this.localPubB64 = null;
    this.localNonceB64 = null;
    this.aesKey = null;
    this.sendPrefix = null;
    this.recvPrefix = null;
    this.safetyCode = null;
    this.binarySeq = 1;
    this.controlSeq = 1;
    this.lastBinaryRecvSeq = 0;
    this.lastControlRecvSeq = 0;
    this.initPromise = null;
  }

  static isSupported() {
    return Boolean(globalThis.crypto && globalThis.crypto.subtle);
  }

  static isEncryptedFrame(arrayBuffer) {
    if (!arrayBuffer || arrayBuffer.byteLength <= HEADER_BYTES + 16) return false;
    const v = new Uint8Array(arrayBuffer, 0, 4);
    return v[0] === MAGIC[0] && v[1] === MAGIC[1] && v[2] === MAGIC[2] && v[3] === MAGIC[3];
  }

  get isEstablished() {
    return Boolean(this.aesKey && this.sendPrefix && this.recvPrefix);
  }

  async init() {
    if (this.initPromise) return this.initPromise;
    this.initPromise = (async () => {
      const subtle = globalThis.crypto.subtle;
      this.keyPair = await subtle.generateKey({ name: 'ECDH', namedCurve: 'P-256' }, false, ['deriveBits']);
      const spki = await subtle.exportKey('spki', this.keyPair.publicKey);
      this.localPubB64 = toBase64(new Uint8Array(spki));
      const nonce = new Uint8Array(16);
      globalThis.crypto.getRandomValues(nonce);
      this.localNonceB64 = toBase64(nonce);
      return { pubKey: this.localPubB64, nonce: this.localNonceB64 };
    })();
    return this.initPromise;
  }

  async establishWithPeer(peerPubB64, peerNonceB64) {
    await this.init();
    const subtle = globalThis.crypto.subtle;
    const peerPubBytes = fromBase64(peerPubB64);
    const peerKey = await subtle.importKey(
      'spki',
      peerPubBytes,
      { name: 'ECDH', namedCurve: 'P-256' },
      false,
      []
    );
    const sharedBits = await subtle.deriveBits({ name: 'ECDH', public: peerKey }, this.keyPair.privateKey, 256);

    const localTag = `${this.localNonceB64}:${this.localPubB64}`;
    const peerTag = `${peerNonceB64}:${peerPubB64}`;
    const localIsFirst = localTag <= peerTag;
    const ordered = localIsFirst ? [localTag, peerTag] : [peerTag, localTag];

    const saltHash = await subtle.digest(
      'SHA-256',
      new TextEncoder().encode(`${this.roomCode}|${ordered[0]}|${ordered[1]}`)
    );
    const ikmKey = await subtle.importKey('raw', sharedBits, 'HKDF', false, ['deriveBits']);
    const okmBits = await subtle.deriveBits(
      { name: 'HKDF', hash: 'SHA-256', salt: new Uint8Array(saltHash), info: HKDF_INFO },
      ikmKey,
      48 * 8
    );
    const okm = new Uint8Array(okmBits);

    this.aesKey = await subtle.importKey('raw', okm.slice(0, 32), { name: 'AES-GCM' }, false, ['encrypt', 'decrypt']);
    const firstPrefix = okm.slice(32, 36);
    const secondPrefix = okm.slice(36, 40);
    if (localIsFirst) {
      this.sendPrefix = firstPrefix;
      this.recvPrefix = secondPrefix;
    } else {
      this.sendPrefix = secondPrefix;
      this.recvPrefix = firstPrefix;
    }

    const sasHex = Array.from(okm.slice(40, 44))
      .map((b) => b.toString(16).padStart(2, '0').toUpperCase())
      .join('')
      .slice(0, 6);
    this.safetyCode = `${sasHex.slice(0, 3)}-${sasHex.slice(3, 6)}`;
    return this.safetyCode;
  }

  _buildIv(prefix4, domainByte, seq) {
    const iv = new Uint8Array(12);
    iv.set(prefix4, 0);
    iv[4] = domainByte;
    let v = BigInt(seq);
    for (let i = 11; i >= 5; i--) {
      iv[i] = Number(v & 0xffn);
      v >>= 8n;
    }
    return iv;
  }

  async encryptBinaryChunk(plainUint8, fileId) {
    const seq = this.binarySeq++;
    const iv = this._buildIv(this.sendPrefix, DOMAIN_BINARY, seq);
    const aad = new TextEncoder().encode(`${fileId}:${seq}`);
    const ctBuf = await globalThis.crypto.subtle.encrypt(
      { name: 'AES-GCM', iv, additionalData: aad, tagLength: 128 },
      this.aesKey,
      plainUint8
    );
    const out = new Uint8Array(HEADER_BYTES + ctBuf.byteLength);
    out.set(MAGIC, 0);
    const dv = new DataView(out.buffer);
    dv.setBigUint64(4, BigInt(seq), false);
    out.set(new Uint8Array(ctBuf), HEADER_BYTES);
    return out;
  }

  async decryptBinaryChunk(arrayBuffer, fileId) {
    const dv = new DataView(arrayBuffer);
    const seqBig = dv.getBigUint64(4, false);
    const seq = Number(seqBig);
    if (seq <= this.lastBinaryRecvSeq) {
      throw new Error(`Replayed binary frame sequence ${seq} rejected`);
    }
    const iv = this._buildIv(this.recvPrefix, DOMAIN_BINARY, seq);
    const aad = new TextEncoder().encode(`${fileId}:${seq}`);
    const ctSlice = new Uint8Array(arrayBuffer, HEADER_BYTES);
    const plainBuf = await globalThis.crypto.subtle.decrypt(
      { name: 'AES-GCM', iv, additionalData: aad, tagLength: 128 },
      this.aesKey,
      ctSlice
    );
    this.lastBinaryRecvSeq = seq;
    return plainBuf;
  }

  async encryptControlJson(obj) {
    const seq = this.controlSeq++;
    const iv = this._buildIv(this.sendPrefix, DOMAIN_CONTROL, seq);
    const aad = new TextEncoder().encode(`CTRL:${seq}`);
    const plain = new TextEncoder().encode(JSON.stringify(obj));
    const ctBuf = await globalThis.crypto.subtle.encrypt(
      { name: 'AES-GCM', iv, additionalData: aad, tagLength: 128 },
      this.aesKey,
      plain
    );
    return { seq, ct: toBase64(new Uint8Array(ctBuf)) };
  }

  async decryptControlJson(seq, ctB64) {
    if (seq <= this.lastControlRecvSeq) {
      throw new Error(`Replayed control sequence ${seq} rejected`);
    }
    const iv = this._buildIv(this.recvPrefix, DOMAIN_CONTROL, seq);
    const aad = new TextEncoder().encode(`CTRL:${seq}`);
    const ct = fromBase64(ctB64);
    const plainBuf = await globalThis.crypto.subtle.decrypt(
      { name: 'AES-GCM', iv, additionalData: aad, tagLength: 128 },
      this.aesKey,
      ct
    );
    this.lastControlRecvSeq = seq;
    return JSON.parse(new TextDecoder().decode(plainBuf));
  }
}
