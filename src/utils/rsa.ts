/**
 * RSA PKCS#1 v1.5 公钥加密（B站密码登录用）
 *
 * WebCrypto 只支持 RSA-OAEP，B站要求 PKCS#1 v1.5，因此用 BigInt 实现。
 * Electron 走主进程 Node crypto，这里仅供安卓 / 浏览器环境使用。
 */

interface Tlv {
  tag: number
  start: number
  end: number
}

// 读取一个 DER TLV（仅支持本场景需要的定长编码）
function readTlv(bytes: Uint8Array, offset: number): Tlv {
  const tag = bytes[offset]
  let len = bytes[offset + 1]
  let start = offset + 2
  if (len & 0x80) {
    const n = len & 0x7f
    len = 0
    for (let i = 0; i < n; i += 1) len = len * 256 + bytes[start + i]
    start += n
  }
  return { tag, start, end: start + len }
}

function bytesToBigInt(bytes: Uint8Array): bigint {
  let hex = ''
  for (const b of bytes) hex += b.toString(16).padStart(2, '0')
  return hex ? BigInt(`0x${hex}`) : BigInt(0)
}

function bigIntToBytes(value: bigint, length: number): Uint8Array {
  const hex = value.toString(16).padStart(length * 2, '0')
  const out = new Uint8Array(length)
  for (let i = 0; i < length; i += 1) out[i] = parseInt(hex.slice(i * 2, i * 2 + 2), 16)
  return out
}

function modPow(base: bigint, exp: bigint, mod: bigint): bigint {
  const zero = BigInt(0)
  const one = BigInt(1)
  const two = BigInt(2)
  let result = one
  let b = base % mod
  let e = exp
  while (e > zero) {
    if (e % two === one) result = (result * b) % mod
    b = (b * b) % mod
    e /= two
  }
  return result
}

// SubjectPublicKeyInfo PEM → 模数 n 与公钥指数 e
function parsePublicKey(pem: string): { n: bigint; e: bigint; size: number } {
  const b64 = pem.replace(/-----[^-]+-----/g, '').replace(/\s+/g, '')
  const der = Uint8Array.from(atob(b64), (c) => c.charCodeAt(0))
  const spki = readTlv(der, 0)
  const algorithm = readTlv(der, spki.start)
  const bitString = readTlv(der, algorithm.end)
  // BIT STRING 首字节为未使用位数（0），其后是 RSAPublicKey SEQUENCE
  const rsaKey = readTlv(der, bitString.start + 1)
  const modulus = readTlv(der, rsaKey.start)
  const exponent = readTlv(der, modulus.end)
  let modBytes = der.slice(modulus.start, modulus.end)
  while (modBytes.length > 1 && modBytes[0] === 0) modBytes = modBytes.slice(1)
  return {
    n: bytesToBigInt(modBytes),
    e: bytesToBigInt(der.slice(exponent.start, exponent.end)),
    size: modBytes.length,
  }
}

export function rsaEncryptPkcs1(pem: string, text: string): string {
  const { n, e, size } = parsePublicKey(pem)
  const message = new TextEncoder().encode(text)
  if (message.length > size - 11) throw new Error('密码过长')

  // EM = 0x00 || 0x02 || PS(非零随机) || 0x00 || M
  const padding = new Uint8Array(size - message.length - 3)
  crypto.getRandomValues(padding)
  for (let i = 0; i < padding.length; i += 1) {
    while (padding[i] === 0) padding[i] = crypto.getRandomValues(new Uint8Array(1))[0]
  }
  const em = new Uint8Array(size)
  em[1] = 0x02
  em.set(padding, 2)
  em.set(message, size - message.length)

  const cipher = bigIntToBytes(modPow(bytesToBigInt(em), e, n), size)
  let binary = ''
  for (const b of cipher) binary += String.fromCharCode(b)
  return btoa(binary)
}
