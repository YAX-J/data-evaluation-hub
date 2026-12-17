/** HTTP 页面可能缺少 randomUUID，仍使用浏览器密码学随机源生成 UUID v4。 */
export function randomUuid(): string {
  const crypto = globalThis.crypto;
  const native = crypto?.randomUUID?.();
  if (native) {
    return native;
  }
  if (!crypto?.getRandomValues) {
    throw new Error('当前浏览器不支持安全随机数，请使用支持 Web Crypto 的浏览器。');
  }

  const bytes = crypto.getRandomValues(new Uint8Array(16));
  // 第 7 字节的高四位固定为版本 4，第 9 字节的高两位固定为 10。
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('');
  return [
    hex.slice(0, 8),
    hex.slice(8, 12),
    hex.slice(12, 16),
    hex.slice(16, 20),
    hex.slice(20),
  ].join('-');
}
