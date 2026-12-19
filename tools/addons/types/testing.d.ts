// Globals of `dlc.py test`. Tests run in Node, not in DroidDeck: each gets a fresh in-memory `app` whose host
// functions throw until the test assigns them, as in `app.net.request = () => Promise.resolve(...)`.

declare function test(name: string, fn: () => void | Promise<void>): void;

declare const assert: {
  (value: unknown, message?: string): asserts value;
  ok(value: unknown, message?: string): asserts value;
  equal<T>(actual: unknown, expected: T, message?: string): asserts actual is T;
  notEqual(actual: unknown, expected: unknown, message?: string): void;
  deepEqual<T>(actual: unknown, expected: T, message?: string): asserts actual is T;
  notDeepEqual(actual: unknown, expected: unknown, message?: string): void;
  throws(fn: () => unknown, expected?: RegExp | Function | object, message?: string): void;
  rejects(promise: Promise<unknown> | (() => Promise<unknown>), expected?: RegExp | Function | object, message?: string): Promise<void>;
  match(value: string, pattern: RegExp, message?: string): void;
  fail(message?: string): never;
};

/** What the test's `app` saw. */
declare const testing: {
  /** Calls the listeners of a host event or another add-on's event, as DroidDeck would. */
  deliver(name: string, payload?: unknown): void;
  /** Log lines written so far, as "<level> <text>" with the level D, I, W or E. */
  log(): string[];
  /** What `app.net.request` with a `json` shape would give for `value`, so a fixture can stand in for a feed. */
  shape(value: unknown, shape: DroidDeckAddon.JsonShape): DroidDeckAddon.Json;
};
