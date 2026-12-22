/** The plan that a tool call of the agent sets, [] once every step is done; null for any other tool call. */
export function planFromToolCall(toolCall) {
  if (toolCall?.name !== 'update_steps' || !Array.isArray(toolCall.args?.steps)) return null;
  const steps = toolCall.args.steps
    .filter((s) => s && typeof s.title === 'string')
    .map((s) => ({ content: s.title, status: s.status === 'done' ? 'completed' : (s.status || 'pending') }));
  return steps.some((s) => s.status !== 'completed') ? steps : [];
}
