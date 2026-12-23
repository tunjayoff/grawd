/** What an approval is about: without the agent's own words on the call, and how long it waits for the result. */
export function askedArguments(args) {
  const { toolSummary, WaitMsBeforeAsync, ...asked } = args ?? {};
  return asked;
}
