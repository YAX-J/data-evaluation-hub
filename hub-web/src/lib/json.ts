/** JSON 文本解析与错误中文化：所有表单里的 JSON 输入共用同一套提示。 */

export type JsonObjectResult =
  { ok: true; value: Record<string, unknown> } | { ok: false; error: string };

/**
 * 把 JSON 解析错误翻译成用户能行动的中文，并尽量给出行号。
 *
 * @param text 原始 JSON 文本。
 * @param error 浏览器抛出的解析异常。
 * @returns 带行号与排查建议的中文提示。
 */
function describeError(text: string, error: unknown) {
  const message = error instanceof Error ? error.message : String(error);
  const position = message.match(/position (\d+)/)?.[1];
  const line = position ? text.slice(0, Number(position)).split(/\r?\n/).length : undefined;
  const where = line ? `（第 ${line} 行附近）` : '';
  if (/Unexpected end of JSON input|Unterminated/i.test(message)) {
    return `JSON 语法错误${where}：内容未写完，请检查括号与引号是否闭合。`;
  }
  if (/Unexpected token/i.test(message)) {
    return `JSON 语法错误${where}：请检查逗号、引号与括号是否配对。`;
  }
  return `JSON 语法错误${where}：${message}`;
}

/**
 * 解析 JSON 对象；数组、null 与空文本都按「不是对象」处理并给出中文提示。
 *
 * @param text JSON 文本。
 * @returns 成功时返回对象，失败时返回中文错误。
 */
export function parseJsonObjectSafe(text: string): JsonObjectResult {
  if (!text.trim()) {
    return { ok: false, error: '请输入 JSON 配置对象' };
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch (error) {
    return { ok: false, error: describeError(text, error) };
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    return { ok: false, error: '请输入 JSON 对象（以 { 开头、} 结尾）' };
  }
  return { ok: true, value: parsed as Record<string, unknown> };
}

/**
 * 格式化 JSON 文本，失败时返回原文本与错误，便于就地提示。
 *
 * @param text JSON 文本。
 * @returns 格式化结果或错误。
 */
export function formatJsonText(text: string): { text: string; error?: string } {
  const parsed = parseJsonObjectSafe(text);
  if (!parsed.ok) {
    return { text, error: parsed.error };
  }
  return { text: JSON.stringify(parsed.value, null, 2) };
}
