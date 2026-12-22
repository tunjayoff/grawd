const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** Conversation ids become path segments and CLI arguments, so nothing but a UUID is accepted. */
export function isConversationId(value) {
  return typeof value === 'string' && UUID_RE.test(value);
}
